package monkey1.events

import monkey1.models.TStreamerElement
import monkey1.models.TStreamerInfo
import monkey1.parsers.ObjectStream
import monkey1.utils.Cursor
import monkey1.utils.IdentityCache
import monkey1.utils.putAny
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.Value
import space.kscience.dataforge.meta.ValueType
import space.kscience.dataforge.meta.boolean
import space.kscience.dataforge.meta.double
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.int
import space.kscience.dataforge.meta.string
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap

private fun valueToAny(v: Value): Any? = when (v.type) {
    ValueType.NULL -> null
    ValueType.STRING -> v.string
    ValueType.NUMBER -> v.double
    ValueType.BOOLEAN -> v.boolean
    ValueType.LIST -> v.list.map { valueToAny(it) }
}

fun metaToAny(m: Meta): Any? {
    val children = m.items.entries.associate { it.key.toString() to it.value }
    if (children.isEmpty()) return m.value?.let { valueToAny(it) }

    val size = (children["size"]?.value?.let { valueToAny(it) } as? Number)?.toInt()
    if (size != null && children.keys.all { it == "size" || it.startsWith("item") }) {
        return (0 until size).map { i -> children["item$i"]?.let { metaToAny(it) } }
    }
    return children.mapValues { (_, v) -> metaToAny(v) }
}

private val branchViewCache = IdentityCache<Meta, BranchView>()

@Suppress("UNCHECKED_CAST")
private fun Meta.toBranchView(): BranchView =
    branchViewCache.getOrPut(this) { BranchView(metaToAny(this) as Map<String, Any?>) }

private val subBranchCache = IdentityCache<Meta, List<Meta>>()

private fun Meta.subBranchMetas(): List<Meta> =
    subBranchCache.getOrPut(this) {
        this["fBranches"]?.items?.entries
            ?.filter { it.key.toString().startsWith("item") }
            ?.map { it.value }
            ?.filter { it.items.isNotEmpty() } ?: emptyList()
    }

private data class BranchStatic(
    val objectClassName: String?,
    val clonesElementClassName: String?,
    val splitLevel: Int,
    val fType: Int?,
    val name: String,
    val leafMap: Map<String, Any?>?,
)

private val branchStaticCache = IdentityCache<Meta, BranchStatic>()

@Suppress("UNCHECKED_CAST")
private fun Meta.static(): BranchStatic = branchStaticCache.getOrPut(this) {
    BranchStatic(
        objectClassName = this["fClassName"]?.string?.takeIf { it.isNotEmpty() }
            ?: this["fClonesName"]?.string?.takeIf { it.isNotEmpty() },
        clonesElementClassName = this["fClonesName"]?.string?.takeIf { it.isNotEmpty() }
            ?: this["fClassName"]?.string?.takeIf { it.isNotEmpty() },
        splitLevel = this["fSplitLevel"]?.int ?: 0,
        fType = this["fType"]?.int,
        name = this["fName"]?.string ?: "?",
        leafMap = this["fLeaves"]["item0"]?.let { metaToAny(it) as? Map<String, Any?> },
    )
}

private fun Meta.objectClassName(): String? = static().objectClassName
private fun Meta.clonesElementClassName(): String? = static().clonesElementClassName
private fun Meta.splitLevelInt(): Int = static().splitLevel
private fun Meta.branchFType(): Int? = static().fType
private fun Meta.nameOrUnknown(): String = static().name
private fun Meta.leafMap(): Map<String, Any?>? = static().leafMap

private fun countBranchMetaFor(tree: Meta, subBranch: Meta): Meta? {
    val refPath = subBranch["fLeaves"]["item0"]["fLeafCount"]["_ref"]?.let { it.string } ?: return null
    val ownerSegments = refPath.removePrefix("value.").split(".").dropLast(2)
    if (ownerSegments.isEmpty()) return null
    var node = tree
    for (seg in ownerSegments) node = node[seg] ?: return null
    return node
}

private val countBranchCache = IdentityCache<Meta, IdentityHashMap<Meta, Meta?>>()

/** То же самое, что [countBranchMetaFor], но результат разрешается один раз на пару (дерево, ветка). */
private fun countBranchMetaForCached(tree: Meta, subBranch: Meta): Meta? {
    val perTree = countBranchCache.getOrPut(tree) { IdentityHashMap() }
    if (perTree.containsKey(subBranch)) return perTree[subBranch]
    val result = countBranchMetaFor(tree, subBranch)
    perTree[subBranch] = result
    return result
}

private fun basketIndexFor(branch: BranchView, entry: Long): Int {
    for (i in 0 until branch.numBaskets) {
        if (entry >= branch.basketEntryStart(i) && entry < branch.basketEntryStop(i)) return i
    }
    return -1
}

private fun baseScalarSize(fType: Int): Int = when (fType) {
    1, 10, 11, 18 -> 1
    2, 12 -> 2
    3, 5, 6, 9, 13, 15 -> 4
    4, 8, 14, 16, 17 -> 8
    else -> 0
}

private data class FieldType(val fType: Int, val fArrayLength: Int, val fTypeName: String)

private fun TStreamerElement.asFieldType() = FieldType(fType, fArrayLength, fTypeName)

private val TOBJECT_FIELDS = mapOf(
    "fUniqueID" to FieldType(fType = 13, fArrayLength = 1, fTypeName = "UInt_t"),   // kUInt
    "fBits" to FieldType(fType = 13, fArrayLength = 1, fTypeName = "UInt_t"),
)

private fun resolveFieldType(
    streamers: Map<String, TStreamerInfo>,
    ownerClass: String,
    segments: List<String>,
): FieldType? {
    var currentClass = ownerClass
    for ((idx, raw) in segments.withIndex()) {
        val name = raw.substringBefore("[")
        val element = streamers[currentClass]?.fElements?.firstOrNull { it.fName == name }
        if (element == null) {
            if (idx == segments.lastIndex) TOBJECT_FIELDS[name]?.let { return it }
            return null
        }
        if (idx == segments.lastIndex) return element.asFieldType()
        currentClass = element.fTypeName.trimEnd('*').trim()
    }
    return null
}

private val resolvedFieldTypeCache = IdentityCache<Map<String, TStreamerInfo>, MutableMap<String, FieldType?>>()

private fun resolveFieldTypeCached(
    streamers: Map<String, TStreamerInfo>,
    ownerClass: String,
    segments: List<String>,
): FieldType? {
    val key = "$ownerClass#${segments.joinToString(".")}"
    val perTree = resolvedFieldTypeCache.getOrPut(streamers) { mutableMapOf() }
    if (perTree.containsKey(key)) return perTree[key]
    val resolved = resolveFieldType(streamers, ownerClass, segments)
    perTree[key] = resolved
    return resolved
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
    require(scalarSize > 0) { "неподдержанный fType=${el.fType}" }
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
            else -> error("недостижимо: fType=$fType")
        }
    }
}

private fun leafElementSize(leaf: Map<String, Any?>): Int {
    val cls = leaf["@class"] as? String ?: return 0
    val fLenType = (leaf["fLenType"] as? Number)?.toInt() ?: 0
    if (cls == "TLeafElement") {
        if (fLenType > 0) return fLenType
        val fType = (leaf["fType"] as? Number)?.toInt() ?: return 0
        val isFixedArray = fType in 20..39
        val base = if (isFixedArray) fType - 20 else fType
        val baseSize = baseScalarSize(base)
        if (baseSize == 0) return 0
        val fLen = (leaf["fLen"] as? Number)?.toInt() ?: 1
        return baseSize * (if (isFixedArray) fLen else 1)
    }
    return when (cls) {
        "TLeafB", "TLeafO" -> 1
        "TLeafS" -> 2
        "TLeafI", "TLeafF" -> 4
        "TLeafL", "TLeafD" -> 8
        else -> 0
    }
}

private fun decodeFlat(data: ByteArray, leaf: Map<String, Any?>): List<Any> {
    val cls = leaf["@class"] as? String ?: error("у листа нет @class: $leaf")
    val unsigned = leaf["fIsUnsigned"] == true
    val size = leafElementSize(leaf)
    require(size > 0) { "не удалось определить размер элемента листа: $leaf" }

    if (cls == "TLeafElement") {
        val fTypeRaw = (leaf["fType"] as? Number)?.toInt() ?: error("у TLeafElement нет fType: $leaf")
        val isFixedArray = fTypeRaw in 20..39
        val fType = if (isFixedArray) fTypeRaw - 20 else fTypeRaw
        val scalarSize = baseScalarSize(fType)
        if (scalarSize == 0) error("неподдержанный fType=$fTypeRaw для ${leaf["fName"]}")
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
                else -> error("недостижимо: fType=$fType")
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
            else -> error("неизвестный тип листа $cls")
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
    val seek = branch.basketSeek.getOrNull(basketIndex) ?: return null
    val nbytes = branch.basketBytes.getOrNull(basketIndex)?.toInt() ?: return null
    if (seek <= 0L || nbytes <= 0) return null

    val basket = readBasket(read(seek, nbytes))
    val local = (entry - branch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) return null

    val offsets = basket.entryOffsets
    val from: Int
    val to: Int
    if (offsets != null) {
        if (local + 1 >= offsets.size) return null
        from = offsets[local]
        to = offsets[local + 1]
    } else {
        if (basket.numEntries <= 0) return null
        val size = basket.dataLength / basket.numEntries
        from = local * size
        to = from + size
    }
    if (from < 0 || to > basket.data.size || to <= from) return null

    val bytes = basket.data.copyOfRange(from, to)
    return ObjectStream(bytes, from + basket.keylen, streamers).readClass(className)
}

private val countPrefixCache = IdentityCache<BranchView, MutableMap<Int, LongArray>>()

private fun countPrefixSums(
    countBranch: BranchView,
    countBasketIndex: Int,
    countBasket: BasketData,
    countLeaf: Map<String, Any?>,
): LongArray =
    countPrefixCache.getOrPut(countBranch) { mutableMapOf() }.getOrPut(countBasketIndex) {
        val counts = decodeFlat(countBasket.data.copyOfRange(0, countBasket.dataLength), countLeaf)
        val prefix = LongArray(counts.size + 1)
        for (i in counts.indices) prefix[i + 1] = prefix[i] + (counts[i] as Number).toLong()
        prefix
    }

private fun readCountedValues(
    dataBranch: BranchView,
    countBranch: BranchView?,
    entry: Long,
    element: FieldType,
    read: (Long, Int) -> ByteArray,
): List<Any> {
    val basketIndex = basketIndexFor(dataBranch, entry)
    if (basketIndex < 0) error("нет корзины для записи $entry")
    val seek = dataBranch.basketSeek.getOrNull(basketIndex) ?: error("нет fBasketSeek[$basketIndex]")
    val nbytes = dataBranch.basketBytes.getOrNull(basketIndex)?.toInt() ?: error("нет fBasketBytes[$basketIndex]")
    val basket = readBasket(read(seek, nbytes))
    val local = (entry - dataBranch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) error("local=$local < 0")

    val fromByte: Int
    val toByte: Int
    val offsets = basket.entryOffsets
    if (offsets != null) {
        if (local + 1 >= offsets.size) error("offsets короче, чем нужно")
        fromByte = offsets[local]
        toByte = offsets[local + 1]
    } else {
        val cb = countBranch ?: error("у корзины нет entryOffset и нет ветки-счётчика — не определить границы")
        val countBasketIndex = basketIndexFor(cb, entry)
        if (countBasketIndex < 0) error("нет корзины ветки-счётчика для записи $entry")
        check(cb.basketEntryStart(countBasketIndex) == dataBranch.basketEntryStart(basketIndex)) {
            "ветка-счётчик и ветка данных по-разному разбиты на корзины"
        }
        val countSeek = cb.basketSeek.getOrNull(countBasketIndex) ?: error("нет fBasketSeek у счётчика")
        val countNbytes = cb.basketBytes.getOrNull(countBasketIndex)?.toInt() ?: error("нет fBasketBytes у счётчика")
        val countBasket = readBasket(read(countSeek, countNbytes))
        val countLeaf = cb.leaves.firstOrNull() ?: error("у счётчика нет листьев")

        val prefix = countPrefixSums(cb, countBasketIndex, countBasket, countLeaf)
        if (local >= prefix.size - 1) error("local=$local >= counts.size=${prefix.size - 1}")

        val size = elementScalarSize(element)
        val offsetElems = prefix[local]
        val countElems = prefix[local + 1] - prefix[local]
        fromByte = (offsetElems * size).toInt()
        toByte = fromByte + (countElems * size).toInt()
    }

    if (toByte <= fromByte) return emptyList()
    if (toByte > basket.data.size) error("toByte=$toByte выходит за пределы корзины")
    return decodeFlatByElement(basket.data.copyOfRange(fromByte, toByte), element)
}

private val containerBasketCache = IdentityCache<BranchView, MutableMap<Int, List<List<Any?>>>>()

private fun decodedContainerBasketEntries(
    dataBranch: BranchView,
    basketIndex: Int,
    basket: BasketData,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    counts: List<Any>,
): List<List<Any?>> =
    containerBasketCache.getOrPut(dataBranch) { mutableMapOf() }.getOrPut(basketIndex) {
        val cursor = Cursor(basket.data)
        val tagOffset = basket.keylen
        counts.map { c ->
            val n = (c as Number).toLong().toInt()
            List(n) { decodeContainerField(cursor, fTypeName, streamers, tagOffset) }
        }
    }

private fun readCountedContainerValues(
    dataBranch: BranchView,
    countBranch: BranchView?,
    entry: Long,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
): List<Any?> {
    val basketIndex = basketIndexFor(dataBranch, entry)
    if (basketIndex < 0) error("нет корзины для записи $entry")
    val seek = dataBranch.basketSeek.getOrNull(basketIndex) ?: error("нет fBasketSeek[$basketIndex]")
    val nbytes = dataBranch.basketBytes.getOrNull(basketIndex)?.toInt() ?: error("нет fBasketBytes[$basketIndex]")
    val basket = readBasket(read(seek, nbytes))
    val local = (entry - dataBranch.basketEntryStart(basketIndex)).toInt()
    if (local < 0) error("local=$local < 0")

    val offsets = basket.entryOffsets
    if (offsets != null) {
        if (local + 1 >= offsets.size) error("offsets короче, чем нужно")
        val cursor = Cursor(basket.data)
        val tagOffset = basket.keylen
        cursor.pointer = offsets[local]
        val toByte = offsets[local + 1]
        val results = ArrayList<Any?>()
        while (cursor.pointer < toByte) results.add(decodeContainerField(cursor, fTypeName, streamers, tagOffset))
        check(cursor.pointer == toByte) { "курсор на ${cursor.pointer}, а конец записи $toByte" }
        return results
    }

    val cb = countBranch ?: error("у корзины нет entryOffset и нет ветки-счётчика — не определить границы")
    val countBasketIndex = basketIndexFor(cb, entry)
    if (countBasketIndex < 0) error("нет корзины ветки-счётчика для записи $entry")
    check(cb.basketEntryStart(countBasketIndex) == dataBranch.basketEntryStart(basketIndex)) {
        "ветка-счётчик и ветка данных по-разному разбиты на корзины"
    }
    val countSeek = cb.basketSeek.getOrNull(countBasketIndex) ?: error("нет fBasketSeek у счётчика")
    val countNbytes = cb.basketBytes.getOrNull(countBasketIndex)?.toInt() ?: error("нет fBasketBytes у счётчика")
    val countBasket = readBasket(read(countSeek, countNbytes))
    val countLeaf = cb.leaves.firstOrNull() ?: error("у счётчика нет листьев")
    val counts = decodeFlat(countBasket.data.copyOfRange(0, countBasket.dataLength), countLeaf)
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
    tree: Meta,
    branch: Meta,
    subs: List<Meta>,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): Any {
    val out = LinkedHashMap<String, Any?>()
    branch.objectClassName()?.let { out["_typename"] = it }
    val prefix = branch.nameOrUnknown() + "."
    for (sub in subs) {
        val path = relativePath(sub.nameOrUnknown(), prefix)
        if (path.isEmpty()) continue
        try {
            place(out, path, readEntry(tree, sub, entry, streamers, read, problems))
        } catch (e: Exception) {
            problems += "${sub.nameOrUnknown()}: ${e.message}"
            place(out, path, null)
        }
    }
    return out
}

private fun assembleSplitCollection(
    tree: Meta,
    branch: Meta,
    subs: List<Meta>,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): List<Any?> {
    val objects = ArrayList<LinkedHashMap<String, Any?>>()
    fun ensure(n: Int) {
        while (objects.size < n) {
            val m = LinkedHashMap<String, Any?>()
            branch.clonesElementClassName()?.let { m["_typename"] = it }
            objects.add(m)
        }
    }

    val prefix = branch.nameOrUnknown() + "."
    for (sub in subs) {
        val path = relativePath(sub.nameOrUnknown(), prefix)
        if (path.isEmpty()) continue
        try {
            if (sub.subBranchMetas().isNotEmpty()) {
                problems += "${sub.nameOrUnknown()}: вложенный сплит внутри split-коллекции не поддержан"
                continue
            }
            val countMeta = countBranchMetaForCached(tree, sub)
            val subView = sub.toBranchView()
            val countView = countMeta?.toBranchView()

            val ownerClass = branch.clonesElementClassName()
                ?: error("нет objectClass у ${branch.nameOrUnknown()}")
            val element = resolveFieldTypeCached(streamers, ownerClass, path)
                ?: error("нет поля ${path.joinToString(".")} в $ownerClass (по цепочке вложенных классов)")

            val baseType = if (element.fType in 20..39) element.fType - 20 else element.fType
            val isContainer = baseScalarSize(baseType) == 0

            if (isContainer) {
                val values = readCountedContainerValues(subView, countView, entry, element.fTypeName, streamers, read)
                ensure(values.size)
                values.forEachIndexed { i, v -> place(objects[i], path, v) }
            } else {
                val values = readCountedValues(subView, countView, entry, element, read)
                val fLen = element.fArrayLength.coerceAtLeast(1)
                if (fLen > 1) {
                    val n = values.size / fLen
                    ensure(n)
                    for (i in 0 until n) place(objects[i], path, values.subList(i * fLen, (i + 1) * fLen).toList())
                } else {
                    ensure(values.size)
                    values.forEachIndexed { i, v -> place(objects[i], path, v) }
                }
            }
        } catch (e: Exception) {
            problems += "${sub.nameOrUnknown()}: ${e.message}"
        }
    }
    return objects
}

private fun readEntry(
    tree: Meta,
    branch: Meta,
    entry: Long,
    streamers: Map<String, TStreamerInfo>,
    read: (Long, Int) -> ByteArray,
    problems: MutableList<String>,
): Any? {
    val subs = branch.subBranchMetas()
    if (subs.isNotEmpty()) {
        val fType = branch.branchFType()
        val isCollection = fType == 3 || fType == 4   // kClonesNode / kSTLNode
        return if (isCollection) assembleSplitCollection(tree, branch, subs, entry, streamers, read, problems)
        else assembleSplit(tree, branch, subs, entry, streamers, read, problems)
    }

    val cls = branch.objectClassName()
    if (cls != null && branch.splitLevelInt() == 0) {
        return readObjectEntry(branch.toBranchView(), cls, entry, streamers, read)
    }

    if (branch.leafMap() != null) {
        val column = readBranchColumn(branch.toBranchView(), object : ByteSource {
            override fun read(offset: Long, length: Int) = read(offset, length)
        }, entry, entry + 1)
        return if (column.size == 0) null else if (column.size == 1) column[0] else (0 until column.size).map { column[it] }
    }

    problems += "${branch.nameOrUnknown()}: неподдержанная структура ветки"
    return null
}

private fun Meta.isSimpleLeafBranch(): Boolean =
    subBranchMetas().isEmpty() &&
            !(objectClassName() != null && splitLevelInt() == 0) &&
            leafMap() != null

/**
 * @param entry null -> все события ветки, иначе одно конкретное
 */
fun readBranchData(
    tree: Meta,
    branch: Meta,
    entry: Long? = null,
): Meta {
    val ctx = monkey1.utils.treeContext(tree)
    val streamers = ctx.streamers
    val read = ctx.read

    val bview = branch.toBranchView()
    val totalEntries = bview.numEntries
    val problems = mutableListOf<String>()

    val value: Any? = when {
        entry != null -> {
            require(entry in 0 until totalEntries) { "запись $entry вне диапазона 0..${totalEntries - 1}" }
            try {
                readEntry(tree, branch, entry, streamers, read, problems)
            } catch (e: Exception) {
                problems += "${branch.nameOrUnknown()}: ${e.message}"
                null
            }
        }

        branch.isSimpleLeafBranch() -> try {
            val column = readBranchColumn(bview, object : ByteSource {
                override fun read(offset: Long, length: Int) = read(offset, length)
            }, 0, totalEntries)
            (0 until column.size).map { column[it] }
        } catch (e: Exception) {
            problems += "${branch.nameOrUnknown()}: ${e.message}"
            (0 until totalEntries).map { null }
        }

        else -> (0 until totalEntries).map { e ->
            try {
                readEntry(tree, branch, e, streamers, read, problems)
            } catch (ex: Exception) {
                problems += "entry $e: ${ex.message}"
                null
            }
        }
    }

    return Meta {
        "branch" put branch.nameOrUnknown()
        entry?.let { "entry" put it }
        if (problems.isNotEmpty()) putAny("problems", problems)
        putAny("value", value)
    }
}
