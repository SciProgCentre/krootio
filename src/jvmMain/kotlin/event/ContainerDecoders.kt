package space.kscience.krootio.event

import space.kscience.krootio.models.BasicType
import space.kscience.krootio.models.TStreamerInfo
import space.kscience.krootio.parsers.ObjectStream
import space.kscience.krootio.utils.Cursor

private val Cursor.remaining: Int get() = data.size - pointer

private fun elementTypeName(fTypeName: String): String {
    val open = fTypeName.indexOf('<')
    val close = fTypeName.lastIndexOf('>')
    if (open < 0 || close < open) return ""
    return fTypeName.substring(open + 1, close).trim().removeSuffix("*").trim()
}

private fun readPrimitiveByCppName(c: Cursor, typeName: String): Any =
    (BasicType.ofCppName(typeName) ?: error("unresolved primitive type '$typeName' in container")).read(c)

private fun readTArrayField(c: Cursor, arrayClassName: String): List<Any> {
    val n = c.i32()
    require(n in 0..c.remaining) {
        "$arrayClassName: length $n with buffer left ${c.remaining}"
    }
    return when (arrayClassName) {
        "TArrayC" -> List(n) { c.i8() }
        "TArrayS" -> List(n) { c.i16() }
        "TArrayI" -> List(n) { c.i32() }
        "TArrayL", "TArrayL64" -> List(n) { c.i64() }
        "TArrayF" -> List(n) { c.f32() }
        "TArrayD" -> List(n) { c.f64() }
        else -> error("unresolved class $arrayClassName")
    }
}

private fun readStlVectorField(c: Cursor, fTypeName: String): List<Any> {
    val elemType = elementTypeName(fTypeName)
    require(elemType.isNotEmpty()) { "unable to get type of element '$fTypeName'" }

    val startP = c.pointer
    val bcnt = c.i32().toLong() and 0xFFFFFFFFL
    val hasByteCount = (bcnt and 0x40000000L) != 0L && bcnt != 0xFFFFFFFFL
    if (hasByteCount) c.i16() else c.pointer = startP   // version, если была обёртка — иначе не было и её

    val n = c.i32()
    require(n in 0..c.remaining) {
        "vector<$elemType>: length $n but buffer left ${c.remaining} — " +
                "probably incorrect format expected"
    }
    return List(n) { readPrimitiveByCppName(c, elemType) }
}

private var readObjectFieldCallCounter = 0L

private fun readObjectField(
    c: Cursor,
    className: String,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): Any? {
    val callIndex = readObjectFieldCallCounter++
    val pointerBefore = c.pointer
    val header = if (c.pointer + 4 <= c.data.size) {
        val b = c.data
        val p = c.pointer
        ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or
                ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
    } else -1

    val local = ObjectStream(c.data, tagOffset, streamers)
    local.cursor.pointer = c.pointer

    val result = try {
        local.readEntryObject(className)
    } catch (e: Exception) {
        System.err.println("[readObjectField] FAIL callIndex=$callIndex pointerBefore=$pointerBefore cursorAt=${local.cursor.pointer} : $e")
        throw e
    }

    c.pointer = local.cursor.pointer

    return result
}

fun decodeContainerField(
    c: Cursor,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): Any? {
    val bare = fTypeName.trimEnd('*').trim()
    return when {
        bare.startsWith("TArray") && bare.length <= 9 -> readTArrayField(c, bare)
        bare == "TClonesArray" -> readObjectField(c, "TClonesArray", streamers, tagOffset)
        bare.startsWith("vector<") || bare.startsWith("std::vector<") -> {
            val elem = elementTypeName(bare)
            if (BasicType.ofCppName(elem) != null) {
                readStlVectorField(c, bare)
            } else {
                readObjectField(c, bare, streamers, tagOffset)
            }
        }
        bare == "map" || bare.startsWith("map<") || bare.startsWith("std::map<") ->
            error("map in split-collection is not maintained")
        else ->
            readObjectField(c, bare, streamers, tagOffset)
    }
}

private val STL_PREFIXES = listOf(
    "vector<", "std::vector<", "list<", "std::list<", "deque<", "std::deque<",
    "set<", "std::set<", "multiset<", "std::multiset<",
)

fun isStlInClones(fTypeName: String): Boolean {
    val bare = fTypeName.trimEnd('*').trim()
    return STL_PREFIXES.any { bare.startsWith(it) }
}

/** Reads the STL member of all [n] clones of one entry as a single block (see ObjectStream.readSTLInClones). */
fun decodeStlBlockInClones(
    c: Cursor,
    fTypeName: String,
    n: Int,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): List<Any?> {
    val local = ObjectStream(c.data, tagOffset, streamers)
    local.cursor.pointer = c.pointer
    val result = try {
        local.readSTLInClones(fTypeName.trimEnd('*').trim(), n)
    } catch (e: Exception) {
        System.err.println("[decodeStlBlockInClones] FAIL $fTypeName n=$n pointerBefore=${c.pointer} cursorAt=${local.cursor.pointer} : $e")
        throw e
    }
    c.pointer = local.cursor.pointer
    return result
}
