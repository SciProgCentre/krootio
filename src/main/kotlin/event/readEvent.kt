package monkey1.event

import monkey1.models.TStreamerElement
import monkey1.models.TStreamerInfo
import monkey1.parsers.ObjectStream
import monkey1.utils.Cursor
import monkey1.utils.LruCache
import monkey1.utils.branchesByName
import monkey1.utils.putAny
import monkey1.utils.treeContext
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.put
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun isBasicStreamerType(t: Int?): Boolean {
    if (t == null) return false
    val base = if (t in 20..39) t - 20 else t
    return base in 1..19 && base != 7
}

/** TBranchElement index of its streamer element in the owner class; -1 for top-level branches. */
private val BranchView.elementId: Int get() = (members["fID"] as? Number)?.toInt() ?: -1

/** An unsplit object stored whole in a top-level branch (as opposed to a data member of a split object). */
private val BranchView.isWholeObject: Boolean
    get() = objectClassName != null && splitLevel == 0 && elementId < 0

private fun decodeCounts(basket: BasketData, leaf: TLeaf): List<Any> {
    if (leaf.className == "TLeafElement" && !isBasicStreamerType(leaf.fType)) {
        val b = ByteBuffer.wrap(basket.data, 0, basket.dataLength).order(ByteOrder.BIG_ENDIAN)
        return List(basket.dataLength / 4) { b.int }
    }
    return decodeFlat(basket.data.copyOfRange(0, basket.dataLength), leaf)
}

private fun memberTypeName(branch: BranchView, streamers: Map<String, TStreamerInfo>): String? {
    val t = branch.leaf?.takeIf { it.className == "TLeafElement" }?.fType ?: return null
    if (branch.elementId < 0 || isBasicStreamerType(t)) return null
    return when (t) {
        65 -> "TString"
        66 -> "TObject"
        67 -> "TNamed"
        else -> {
            val owner = branch.objectClassName ?: return null
            streamers[owner]?.fElements?.getOrNull(branch.elementId)?.fTypeName?.trimEnd('*')?.trim()
        }
    }
}

private fun countBranchFor(tree: BranchView, subBranch: BranchView, parent: BranchView? = null): BranchView? {
    val countName = subBranch.leaf?.leafCountName
    if (countName != null) {
        val byName = branchesByName(tree)
        byName[countName]?.let { return it }
        byName.values.firstOrNull { b -> b.leaves.any { it.name == countName } }?.let { return it }
    }
    return parent?.takeIf { it.leaf != null }
}

private fun basketIndexFor(branch: BranchView, entry: Long): Int {
    for (i in 0 until branch.totalBaskets) {
        if (entry >= branch.basketEntryStart(i) && entry < branch.basketEntryStop(i)) return i
    }
    return -1
}

/** Error for an entry no written basket covers; says how far the written baskets actually reach. */
private fun noBasketFor(branch: BranchView, entry: Long): Nothing {
    val n = branch.totalBaskets
    val covered = if (n > 0) branch.basketEntryStop(n - 1) else 0L
    error(
        "there are no basket for $entry in ${branch.name}: ${branch.numBaskets} disk basket(s)" +
                (if (branch.embeddedBasket != null) " + embedded" else "") +
                " cover entries [0, $covered) of ${branch.numEntries}"
    )
}

private fun baseScalarSize(fType: Int): Int = when (fType) {
    1, 10, 11, 18 -> 1
    2, 12 -> 2
    3, 5, 6, 9, 13, 15 -> 4
    4, 8, 14, 16, 17 -> 8
    else -> 0
}

internal data class FieldType(val fType: Int, val fArrayLength: Int, val fTypeName: String)

private fun TStreamerElement.asFieldType() = FieldType(fType, fArrayLength, fTypeName)

private val TOBJECT_FIELDS = mapOf(
    "fUniqueID" to FieldType(fType = 13, fArrayLength = 1, fTypeName = "UInt_t"),   // kUInt
    "fBits" to FieldType(fType = 13, fArrayLength = 1, fTypeName = "UInt_t"),
)

private fun findField(
    streamers: Map<String, TStreamerInfo>,
    className: String,
    name: String,
    visited: MutableSet<String> = mutableSetOf(),
): TStreamerElement? {
    if (!visited.add(className)) return null
    val info = streamers[className] ?: return null
    info.fElements.firstOrNull { it.elementClass != "TStreamerBase" && it.fName == name }?.let { return it }
    for (base in info.fElements) {
        if (base.elementClass != "TStreamerBase") continue
        findField(streamers, base.fName, name, visited)?.let { return it }
    }
    return null
}

private fun resolveFieldType(
    streamers: Map<String, TStreamerInfo>,
    ownerClass: String,
    segments: List<String>,
): FieldType {
    var currentClass = ownerClass
    for ((idx, raw) in segments.withIndex()) {
        val name = raw.substringBefore("[")
        val element = findField(streamers, currentClass, name)
        if (element == null) {
            if (idx == segments.lastIndex) TOBJECT_FIELDS[name]?.let { return it }
            val info = streamers[currentClass]
            if (info == null) {
                error("no streamer info for class \"$currentClass\" (streamers map has ${streamers.size} classes, e.g. ${streamers.keys.take(5)}) while resolving ${segments.joinToString(".")} in $ownerClass")
            }
            val own = info.fElements.filter { it.elementClass != "TStreamerBase" }.joinToString { it.fName }
            val bases = info.fElements.filter { it.elementClass == "TStreamerBase" }.joinToString { it.fName }
            error("class \"$currentClass\" and its base classes ($bases) have no field \"$name\" (own fields: $own) while resolving ${segments.joinToString(".")} in $ownerClass")
        }
        if (idx == segments.lastIndex) return element.asFieldType()
        currentClass = element.fTypeName.trimEnd('*').trim()
    }
    error("empty field path for $ownerClass")
}

class ReadCaches internal constructor() {

    /** "Owner#field.path" -> resolved type. Small: bounded by the number of distinct split fields. */
    internal val fieldTypes = HashMap<String, FieldType>()

    /** Branch -> (recursive flag -> branches by name). */
    internal val branchNames = java.util.IdentityHashMap<BranchView, MutableMap<Boolean, Map<String, BranchView>>>()

    /** Counter branch -> last few baskets' prefix sums of element counts. */
    internal val countPrefix = java.util.IdentityHashMap<BranchView, LruCache<Int, LongArray>>()

    /** Container branch -> last few baskets' decoded entries. The big one, hence the LRU. */
    internal val containerBaskets = java.util.IdentityHashMap<BranchView, LruCache<Int, List<List<Any?>>>>()

    /** Number of decoded baskets currently held for [branch] (for tests and diagnostics). */
    fun cachedContainerBaskets(branch: BranchView): Int = containerBaskets[branch]?.size ?: 0

    fun clear() {
        fieldTypes.clear()
        branchNames.clear()
        countPrefix.clear()
        containerBaskets.clear()
    }

    companion object {
        /** Sequential reading only ever needs the current basket and, at a boundary, the previous one. */
        const val CONTAINER_BASKETS_PER_BRANCH = 2
        const val COUNT_PREFIX_BASKETS_PER_BRANCH = 4
    }
}

private fun resolveFieldTypeCached(
    caches: ReadCaches?,
    streamers: Map<String, TStreamerInfo>,
    ownerClass: String,
    segments: List<String>,
): FieldType {
    if (caches == null) return resolveFieldType(streamers, ownerClass, segments)
    val key = "$ownerClass#${segments.joinToString(".")}"
    return caches.fieldTypes.getOrPut(key) { resolveFieldType(streamers, ownerClass, segments) }
}

private fun elementScalarSize(el: FieldType): Int {
    val isFixedArray = el.fType in 20..39
    val base = if (isFixedArray) el.fType - 20 else el.fType
    val baseSize = baseScalarSize(base)
    if (baseSize == 0) return 0
    return baseSize * (if (isFixedArray) el.fArrayLength.coerceAtLeast(1) else 1)
}

private fun decodeFlatByElement(data: ByteArray, el: FieldType): List<Any> {
    val isFixedArray = el.fType in 20..39
    val fType = if (isFixedArray) el.fType - 20 else el.fType
    val scalarSize = baseScalarSize(fType)
    require(scalarSize > 0) { "unresolved fType=${el.fType}" }
    val unsigned = fType in setOf(11, 12, 13, 14, 17)
    val b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
    val count = data.size / scalarSize
    return List(count) {
        when (fType) {
            1, 11 -> if (unsigned) b.get().toInt() and 0xFF else b.get().toInt()
            18 -> b.get().toInt() != 0
            2, 12 -> if (unsigned) b.short.toInt() and 0xFFFF else b.short.toInt()
            3, 6, 13 -> if (unsigned) b.int.toLong() and 0xFFFFFFFFL else b.int
            15 -> b.int.toLong() and 0xFFFFFFFFL
            4, 16, 17 -> b.long
            5 -> b.float
            9 -> b.float.toDouble()
            8 -> b.double
            else -> error("unreachable: fType=$fType")
        }
    }
}

private fun leafElementSize(leaf: TLeaf): Int {
    if (leaf.className == "TLeafElement") {
        if (leaf.fLenType > 0) return leaf.fLenType
        val fType = leaf.fType ?: return 0
        val isFixedArray = fType in 20..39
        val base = if (isFixedArray) fType - 20 else fType
        val baseSize = baseScalarSize(base)
        if (baseSize == 0) return 0
        return baseSize * (if (isFixedArray) leaf.fLen else 1)
    }
    return when (leaf.className) {
        "TLeafB", "TLeafO" -> 1
        "TLeafS" -> 2
        "TLeafI", "TLeafF" -> 4
        "TLeafL", "TLeafD" -> 8
        else -> 0
    }
}

private fun decodeFlat(data: ByteArray, leaf: TLeaf): List<Any> {
    val cls = leaf.className
    val unsigned = leaf.unsigned
    val size = leafElementSize(leaf)
    require(size > 0) { "couldn't define the leaf size: $leaf" }

    if (cls == "TLeafElement") {
        val fTypeRaw = leaf.fType ?: error(" TLeafElement doesn't have fType: $leaf")
        val isFixedArray = fTypeRaw in 20..39
        val fType = if (isFixedArray) fTypeRaw - 20 else fTypeRaw
        val scalarSize = baseScalarSize(fType)
        if (scalarSize == 0) error("unresolved fType=$fTypeRaw for ${leaf.name}")
        val b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val count = data.size / scalarSize
        return List(count) {
            when (fType) {
                1, 11 -> if (unsigned) b.get().toInt() and 0xFF else b.get().toInt()
                18 -> b.get().toInt() != 0
                2, 12 -> if (unsigned) b.short.toInt() and 0xFFFF else b.short.toInt()
                3, 6, 13 -> if (unsigned) b.int.toLong() and 0xFFFFFFFFL else b.int
                15 -> b.int.toLong() and 0xFFFFFFFFL
                4, 16, 17 -> b.long
                5 -> b.float
                9 -> b.float.toDouble()
                8 -> b.double
                else -> error("unreachable: fType=$fType")
            }
        }
    }

    val b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
    val count = data.size / size
    return List(count) {
        when (cls) {
            "TLeafO" -> b.get().toInt() != 0
            "TLeafB" -> if (unsigned) b.get().toInt() and 0xFF else b.get().toInt()
            "TLeafS" -> if (unsigned) b.short.toInt() and 0xFFFF else b.short.toInt()
            "TLeafI" -> if (unsigned) b.int.toLong() and 0xFFFFFFFFL else b.int
            "TLeafL" -> b.long
            "TLeafF" -> b.float
            "TLeafD" -> b.double
            else -> error("unresolved leaf type $cls")
        }
    }
}

private fun readObjectEntry(
    branch: BranchView,
    className: String,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
): Any? {
    val basketIndex = basketIndexFor(branch, entry)
    if (basketIndex < 0) return null
    val basket = branch.loadBasket(basketIndex, read) ?: return null
    val local = (entry - branch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) return null

    val offsets = basket.entryOffsets
    val from: Int
    val to: Int
    val usedOffsets: Boolean
    if (offsets != null) {
        if (local + 1 >= offsets.size) return null
        from = offsets[local]
        to = offsets[local + 1]
        usedOffsets = true
    } else {
        if (basket.numEntries <= 0) return null
        val size = basket.dataLength / basket.numEntries
        from = local * size
        to = from + size
        usedOffsets = false
    }

    if (from < 0 || to > basket.data.size || to <= from) return null

    val stream = ObjectStream(basket.data, basket.keylen, streamers)
    stream.cursor.pointer = from
    val result = stream.readEntryObject(className)
    if (stream.cursor.pointer != to) {
        System.err.println(
            "[readObjectEntry] WARNING entry=$entry consumed=${stream.cursor.pointer - from} expected=${to - from}"
        )
    }
    return result
}

private fun countPrefixSums(
    countBranch: BranchView,
    countBasketIndex: Int,
    countBasket: BasketData,
    countLeaf: TLeaf,
): LongArray {
    fun compute(): LongArray {
        val counts = decodeCounts(countBasket, countLeaf)
        val prefix = LongArray(counts.size + 1)
        for (i in counts.indices) prefix[i + 1] = prefix[i] + (counts[i] as Number).toLong()
        return prefix
    }
    val caches = countBranch.context?.caches ?: return compute()
    return caches.countPrefix
        .getOrPut(countBranch) { LruCache(ReadCaches.COUNT_PREFIX_BASKETS_PER_BRANCH) }
        .getOrPut(countBasketIndex, ::compute)
}

private fun readCountedValues(
    dataBranch: BranchView,
    countBranch: BranchView?,
    entry: Long,
    element: FieldType,
    read: (Long, Int) -> ByteArray,
): List<Any> {
    val basketIndex = basketIndexFor(dataBranch, entry)
    if (basketIndex < 0) noBasketFor(dataBranch, entry)
    val basket = dataBranch.loadBasket(basketIndex, read) ?: error("cannot load basket $basketIndex of ${dataBranch.name}")
    val local = (entry - dataBranch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) error("local=$local < 0")

    val fromByte: Int
    val toByte: Int
    val offsets = basket.entryOffsets
    if (offsets != null) {
        if (local + 1 >= offsets.size) error("offsets array is shorter than needed")
        fromByte = offsets[local]
        toByte = offsets[local + 1]
    } else {
        val cb = countBranch ?: error("basket has no entryOffset and no counter branch to determine bounds")
        val countBasketIndex = basketIndexFor(cb, entry)
        if (countBasketIndex < 0) error("no counter branch basket for entry $entry")
        check(cb.basketEntryStart(countBasketIndex) == dataBranch.basketEntryStart(basketIndex)) {
            "counter branch and data branch are split into baskets differently"
        }
        val countBasket = cb.loadBasket(countBasketIndex, read) ?: error("cannot load basket $countBasketIndex of counter ${cb.name}")
        val countLeaf = cb.leaf ?: error("counter branch has no leaf")

        val prefix = countPrefixSums(cb, countBasketIndex, countBasket, countLeaf)
        if (local >= prefix.size - 1) error("local=$local >= counts.size=${prefix.size - 1}")

        val size = elementScalarSize(element)
        val offsetElems = prefix[local]
        val countElems = prefix[local + 1] - prefix[local]
        fromByte = (offsetElems * size).toInt()
        toByte = fromByte + (countElems * size).toInt()
    }

    if (toByte <= fromByte) return emptyList()
    if (toByte > basket.data.size) error("toByte=$toByte overhead basket border")
    return decodeFlatByElement(basket.data.copyOfRange(fromByte, toByte), element)
}


private fun decodedContainerBasketEntries(
    dataBranch: BranchView,
    basketIndex: Int,
    basket: BasketData,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    counts: List<Any>,
): List<List<Any?>> {
    fun decode(): List<List<Any?>> {
        val cursor = Cursor(basket.data)
        val tagOffset = basket.keylen
        return counts.map { c ->
            val n = (c as Number).toLong().toInt()
            if (isStlInClones(fTypeName)) decodeStlBlockInClones(cursor, fTypeName, n, streamers, tagOffset)
            else List(n) { decodeContainerField(cursor, fTypeName, streamers, tagOffset) }
        }
    }
    val caches = dataBranch.context?.caches ?: return decode()
    return caches.containerBaskets
        .getOrPut(dataBranch) { LruCache(ReadCaches.CONTAINER_BASKETS_PER_BRANCH) }
        .getOrPut(basketIndex, ::decode)
}

private fun cloneCount(cb: BranchView, entry: Long, read: (Long, Int) -> ByteArray): Int {
    val countBasketIndex = basketIndexFor(cb, entry)
    if (countBasketIndex < 0) error("no counter branch basket for entry $entry")
    val countBasket = cb.loadBasket(countBasketIndex, read) ?: error("cannot load basket $countBasketIndex of counter ${cb.name}")
    val countLeaf = cb.leaf ?: error("counter branch has no leaf")
    val prefix = countPrefixSums(cb, countBasketIndex, countBasket, countLeaf)
    val local = (entry - cb.basketEntryStart(countBasketIndex)).toInt()
    if (local !in 0 until prefix.size - 1) error("local=$local out of counter range ${prefix.size - 1}")
    return (prefix[local + 1] - prefix[local]).toInt()
}

private fun readCountedContainerValues(
    dataBranch: BranchView,
    countBranch: BranchView?,
    entry: Long,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    knownCount: Int? = null,
): List<Any?> {
    val basketIndex = basketIndexFor(dataBranch, entry)
    if (basketIndex < 0) noBasketFor(dataBranch, entry)
    val basket = dataBranch.loadBasket(basketIndex, read) ?: error("cannot load basket $basketIndex of ${dataBranch.name}")
    val local = (entry - dataBranch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) error("local=$local < 0")

    val offsets = basket.entryOffsets
    if (offsets != null) {
        if (local + 1 >= offsets.size) error("offsets array is shorter than needed")
        val cursor = Cursor(basket.data)
        val tagOffset = basket.keylen
        cursor.pointer = offsets[local]
        val toByte = offsets[local + 1]
        if (isStlInClones(fTypeName)) {
            // One header for all clones of the entry: the number of clones must come from the counter branch.
            val n = when {
                countBranch != null -> cloneCount(countBranch, entry, read)
                knownCount != null -> knownCount
                else -> error("$fTypeName in clones: no counter branch and no known clone count")
            }
            val block = decodeStlBlockInClones(cursor, fTypeName, n, streamers, tagOffset)
            check(cursor.pointer == toByte) { "cursor at ${cursor.pointer}, but the entry ends at $toByte" }
            return block
        }
        val results = ArrayList<Any?>()
        while (cursor.pointer < toByte) results.add(decodeContainerField(cursor, fTypeName, streamers, tagOffset))
        check(cursor.pointer == toByte) { "cursor at ${cursor.pointer}, but the entry ends at $toByte" }
        return results
    }

    val cb = countBranch ?: error("basket has no entryOffset and no counter branch to determine bounds")
    val countBasketIndex = basketIndexFor(cb, entry)
    if (countBasketIndex < 0) error("no counter branch basket for entry $entry")
    check(cb.basketEntryStart(countBasketIndex) == dataBranch.basketEntryStart(basketIndex)) {
        "counter branch and data branch are split into baskets differently"
    }
    val countBasket = cb.loadBasket(countBasketIndex, read) ?: error("cannot load basket $countBasketIndex of counter ${cb.name}")
    val countLeaf = cb.leaf ?: error("counter branch has no leaf")
    val counts = decodeCounts(countBasket, countLeaf)
    if (local >= counts.size) error("local=$local >= counts.size=${counts.size}")

    val perEntry = decodedContainerBasketEntries(dataBranch, basketIndex, basket, fTypeName, streamers, counts)
    return perEntry.getOrElse(local) { emptyList() }
}

private fun place(root: LinkedHashMap<String, Any?>, path: List<String>, value: Any?) {
    var node = root
    for (i in 0 until path.size - 1) {
        @Suppress("UNCHECKED_CAST")
        node = node.getOrPut(path[i]) { LinkedHashMap<String, Any?>() } as LinkedHashMap<String, Any?>
    }
    node[path.last()] = value
}

private fun relativePath(name: String, parentPrefix: String): List<String> =
    name.removePrefix(parentPrefix).ifEmpty { name }.split('.').filter { it.isNotEmpty() }

private fun assembleSplit(
    tree: BranchView,
    branch: BranchView,
    subs: List<BranchView>,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): Any {
    val out = LinkedHashMap<String, Any?>()
    branch.objectClassName?.let { out["_typename"] = it }
    val prefix = if (branch.name.endsWith(".")) branch.name else branch.name + "."
    for (sub in subs) {
        val path = relativePath(sub.name, prefix)
        if (path.isEmpty()) continue
        try {
            place(out, path, readEntry(tree, sub, entry, streamers, read, problems))
        } catch (e: Exception) {
            problems += "${sub.name}: ${e.message}"
            place(out, path, null)
        }
    }
    return out
}

private fun assembleSplitCollection(
    tree: BranchView,
    branch: BranchView,
    subs: List<BranchView>,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): List<Any?> {
    val objects = ArrayList<LinkedHashMap<String, Any?>>()
    fun ensure(n: Int) {
        while (objects.size < n) {
            val m = LinkedHashMap<String, Any?>()
            branch.clonesElementClassName?.let { m["_typename"] = it }
            objects.add(m)
        }
    }

    // Number of clones in this entry, once any sub-branch has told us (it may legitimately be 0).
    var knownClones: Int? = null

    val prefix = if (branch.name.endsWith(".")) branch.name else branch.name + "."
    for (sub in subs) {
        val path = relativePath(sub.name, prefix)
        if (path.isEmpty()) continue
        try {
            if (sub.subBranches.isNotEmpty()) {
                problems += "${sub.name}: nested split inside a split collection is not supported"
                continue
            }
            val countView = countBranchFor(tree, sub, branch)

            val ownerClass = branch.clonesElementClassName
                ?: error("no objectClass for ${branch.name}")
            val element = resolveFieldTypeCached(tree.context?.caches, streamers, ownerClass, path)

            val baseType = if (element.fType in 20..39) element.fType - 20 else element.fType
            val isContainer = baseScalarSize(baseType) == 0

            if (isContainer) {
                val values = try {
                    readCountedContainerValues(
                        sub, countView, entry, element.fTypeName, streamers, read,
                        knownCount = knownClones ?: objects.size.takeIf { it > 0 },
                    )
                } catch (e: Exception) {
                    System.err.println("[assembleSplitCollection] FAIL ${sub.name} type=${element.fTypeName} countView=${countView?.name} : $e")
                    throw e
                }
                if (!isStlInClones(element.fTypeName)) knownClones = knownClones ?: values.size
                ensure(values.size)
                values.forEachIndexed { i, v -> place(objects[i], path, v) }
            } else {
                val values = readCountedValues(sub, countView, entry, element, read)
                val fLen = element.fArrayLength.coerceAtLeast(1)
                if (fLen > 1) {
                    val n = values.size / fLen
                    knownClones = knownClones ?: n
                    ensure(n)
                    for (i in 0 until n) place(objects[i], path, values.subList(i * fLen, (i + 1) * fLen).toList())
                } else {
                    knownClones = knownClones ?: values.size
                    ensure(values.size)
                    values.forEachIndexed { i, v -> place(objects[i], path, v) }
                }
            }
        } catch (e: Exception) {
            problems += "${sub.name}: ${e.message}"
        }
    }
    return objects
}

private fun readEntry(
    tree: BranchView,
    branch: BranchView,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): Any? {
    val subs = branch.subBranches
    if (subs.isNotEmpty()) {
        val fType = branch.branchFType
        val isCollection = fType == 3 || fType == 4   // kClonesNode / kSTLNode
        return if (isCollection) assembleSplitCollection(tree, branch, subs, entry, streamers, read, problems)
        else assembleSplit(tree, branch, subs, entry, streamers, read, problems)
    }

    // Data member of a split object that is not a plain number (TString fName, an embedded object...).
    // Such branches carry fClassName of the OWNER class, so they must not be read as the owner object.
    memberTypeName(branch, streamers)?.let { typeName ->
        return readObjectEntry(branch, typeName, entry, streamers, read)
    }

    val cls = branch.objectClassName
    if (cls != null && branch.isWholeObject) {
        return readObjectEntry(branch, cls, entry, streamers, read)
    }

    if (branch.leaf != null) {
        val column = readBranchColumn(branch, object : ByteSource {
            override fun read(offset: Long, length: Int) = read(offset, length)
        }, entry, entry + 1)
        return if (column.size == 0) null else if (column.size == 1) column[0] else (0 until column.size).map { column[it] }
    }

    problems += "${branch.name}: unsupported branch structure"
    return null
}

private fun BranchView.isSimpleLeafBranch(): Boolean {
    if (subBranches.isNotEmpty() || isWholeObject) return false
    val l = leaf ?: return false
    return l.className != "TLeafElement" || isBasicStreamerType(l.fType)
}

private fun resolveRange(totalEntries: Long, entryStart: Long, entryStop: Long?): Pair<Long, Long> {
    val start = if (entryStart < 0) (totalEntries + entryStart).coerceIn(0, totalEntries) else entryStart.coerceIn(0, totalEntries)
    val stopRaw = entryStop ?: totalEntries
    val stop = (if (stopRaw < 0) totalEntries + stopRaw else stopRaw).coerceIn(start, totalEntries)
    return start to stop
}

/**
 * Reads a ROOT [branch]'s data and returns it as a [Meta] tree.
 *
 * @param tree the tree [branch] belongs to (see `KRootFile.getTree`)
 * @param branch the branch to read (see `getBranch`/`branchesByName`)
 * @param entry index of a single entry to read; if given, [entryStart]/[entryStop] are ignored
 *   and the result is that one entry's value (not wrapped in a list)
 * @param entryStart first entry of the range to read (inclusive) when [entry] is `null`;
 *   negative counts from the end. Default 0
 * @param entryStop entry to stop before (exclusive) when [entry] is `null`; negative counts
 *   from the end. Default `null` = through the last entry
 * @return a [Meta] node with `"branch"` (its name), `"entry"` (if [entry] was given) or
 *   `"entryStart"`/`"entryStop"` (if a range was requested), `"value"` (the decoded data —
 *   a single entry, or a list for the requested range), and `"problems"` (decode errors, if
 *   any — individual failures don't abort the read)
 * @throws IllegalArgumentException if [entry] is out of range
 */
fun readBranchData(
    tree: BranchView,
    branch: BranchView,
    entry: Long? = null,
    entryStart: Long = 0,
    entryStop: Long? = null,
): Meta {
    val ctx = treeContext(tree)
    val streamers = ctx.streamers
    val read = ctx.read

    val totalEntries = branch.numEntries
    val problems = mutableListOf<String>()
    val rangeRequested = entryStart != 0L || entryStop != null
    val (start, stop) = resolveRange(totalEntries, entryStart, entryStop)

    val value: Any? = when {
        entry != null -> {
            require(entry in 0 until totalEntries) { "entry $entry is out of range 0..${totalEntries - 1}" }
            try {
                readEntry(tree, branch, entry, streamers, read, problems)
            } catch (e: Exception) {
                problems += "${branch.name}: ${e.message}"
                null
            }
        }

        branch.isSimpleLeafBranch() -> try {
            val column = readBranchColumn(branch, object : ByteSource {
                override fun read(offset: Long, length: Int) = read(offset, length)
            }, start, stop)
            (0 until column.size).map { column[it] }
        } catch (e: Exception) {
            problems += "${branch.name}: ${e.message}"
            (start until stop).map { null }
        }

        else -> (start until stop).map { e ->
            try {
                readEntry(tree, branch, e, streamers, read, problems)
            } catch (ex: Exception) {
                problems += "entry $e: ${ex.message}"
                null
            }
        }
    }

    return Meta {
        "branch" put branch.name
        when {
            entry != null -> "entry" put entry
            rangeRequested -> {
                "entryStart" put start
                "entryStop" put stop
            }
        }
        if (problems.isNotEmpty()) putAny("problems", problems)
        putAny("value", value)
    }
}

/**
 * Reads several branches of the same [tree] together, aligned by entry — one pass over the
 * requested range instead of one independent [readBranchData] call per branch.
 *
 * @param tree the tree [branches] belong to (see `KRootFile.getTree`)
 * @param branches the branches to read (see `getBranch`/`branchesByName`); must all belong to [tree]
 * @param entry index of a single entry to read; if given, [entryStart]/[entryStop] are ignored
 *   and the result is one record for that entry (not wrapped in a list)
 * @param entryStart first entry of the range to read (inclusive) when [entry] is `null`;
 *   negative counts from the end. Default 0
 * @param entryStop entry to stop before (exclusive) when [entry] is `null`; negative counts
 *   from the end. Default `null` = through the last entry
 * @return a [Meta] node with `"branches"` (their names), `"entry"` (if [entry] was given) or
 *   `"entryStart"`/`"entryStop"` (otherwise), `"value"` (a record — a map from branch name to
 *   its value at that entry — or a list of records, one per entry in the range), and
 *   `"problems"` (decode errors, if any — individual failures don't abort the read)
 * @throws IllegalArgumentException if [entry] is out of range, or [branches] is empty
 */
fun readBranchesData(
    tree: BranchView,
    branches: List<BranchView>,
    entry: Long? = null,
    entryStart: Long = 0,
    entryStop: Long? = null,
): Meta {
    require(branches.isNotEmpty()) { "branches must not be empty" }
    val ctx = treeContext(tree)
    val streamers = ctx.streamers
    val read = ctx.read
    val source = object : ByteSource {
        override fun read(offset: Long, length: Int) = read(offset, length)
    }

    val totalEntries = tree.numEntries
    val problems = mutableListOf<String>()
    if (entry != null) require(entry in 0 until totalEntries) { "entry $entry is out of range 0..${totalEntries - 1}" }
    val (start, stop) = if (entry != null) entry to (entry + 1) else resolveRange(totalEntries, entryStart, entryStop)

    fun valueGetterFor(branch: BranchView): (Long) -> Any? {
        if (branch.isSimpleLeafBranch()) {
            val column = try {
                readBranchColumn(branch, source, start, stop)
            } catch (e: Exception) {
                problems += "${branch.name}: ${e.message}"
                null
            }
            return { e -> column?.let { col -> val i = (e - start).toInt(); if (i in 0 until col.size) col[i] else null } }
        }
        return { e ->
            try {
                readEntry(tree, branch, e, streamers, read, problems)
            } catch (ex: Exception) {
                problems += "${branch.name} entry $e: ${ex.message}"
                null
            }
        }
    }

    val getters = branches.map { it.name to valueGetterFor(it) }

    fun recordAt(e: Long): LinkedHashMap<String, Any?> {
        val record = LinkedHashMap<String, Any?>()
        for ((name, getter) in getters) record[name] = getter(e)
        return record
    }

    val value: Any? = if (entry != null) recordAt(entry) else (start until stop).map { recordAt(it) }

    return Meta {
        putAny("branches", branches.map { it.name })
        if (entry != null) {
            "entry" put entry
        } else {
            "entryStart" put start
            "entryStop" put stop
        }
        if (problems.isNotEmpty()) putAny("problems", problems)
        putAny("value", value)
    }
}
