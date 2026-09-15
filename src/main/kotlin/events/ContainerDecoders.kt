package monkey1.events

import monkey1.models.TStreamerInfo
import monkey1.parsers.ObjectStream
import monkey1.utils.Cursor

private val Cursor.remaining: Int get() = data.size - pointer

private fun elementTypeName(fTypeName: String): String {
    val open = fTypeName.indexOf('<')
    val close = fTypeName.lastIndexOf('>')
    if (open < 0 || close < open) return ""
    return fTypeName.substring(open + 1, close).trim().removeSuffix("*").trim()
}

private fun readPrimitiveByCppName(c: Cursor, typeName: String): Any = when (typeName) {
    "Bool_t", "bool" -> c.u8() != 0
    "Char_t", "char" -> c.i8()
    "UChar_t", "unsigned char" -> c.u8()
    "Short_t", "short" -> c.i16()
    "UShort_t", "unsigned short" -> c.u16()
    "Int_t", "int" -> c.i32()
    "UInt_t", "unsigned int" -> c.u32L()
    "Long_t", "Long64_t", "long", "long long" -> c.i64()
    "ULong_t", "ULong64_t", "unsigned long", "unsigned long long" -> c.i64()
    "Float_t", "float" -> c.f32()
    "Double_t", "double", "Double32_t" -> c.f64()
    else -> error("неизвестный примитивный тип '$typeName' внутри контейнера")
}

private fun readTArrayField(c: Cursor, arrayClassName: String): List<Any> {
    val n = c.i32()
    require(n in 0..c.remaining) {
        "$arrayClassName: длина $n при остатке буфера ${c.remaining} — поток разошёлся"
    }
    return when (arrayClassName) {
        "TArrayC" -> List(n) { c.i8() }
        "TArrayS" -> List(n) { c.i16() }
        "TArrayI" -> List(n) { c.i32() }
        "TArrayL", "TArrayL64" -> List(n) { c.i64() }
        "TArrayF" -> List(n) { c.f32() }
        "TArrayD" -> List(n) { c.f64() }
        else -> error("неизвестный класс массива $arrayClassName")
    }
}

private fun readStlVectorField(c: Cursor, fTypeName: String): List<Any> {
    val elemType = elementTypeName(fTypeName)
    require(elemType.isNotEmpty()) { "не удалось выделить тип элемента из '$fTypeName'" }

    val startP = c.pointer
    val bcnt = c.i32().toLong() and 0xFFFFFFFFL
    val hasByteCount = (bcnt and 0x40000000L) != 0L && bcnt != 0xFFFFFFFFL
    if (hasByteCount) c.i16() else c.pointer = startP   // version, если была обёртка — иначе не было и её

    val n = c.i32()
    require(n in 0..c.remaining) {
        "vector<$elemType>: длина $n при остатке буфера ${c.remaining} — " +
                "предположение о формате (version+count), возможно, неверно для этого файла"
    }
    return List(n) { readPrimitiveByCppName(c, elemType) }
}

private fun readObjectField(
    c: Cursor,
    className: String,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): Any? {
    val local = ObjectStream(c.data.copyOfRange(c.pointer, c.data.size), tagOffset + c.pointer, streamers)
    val result = local.readClass(className)
    c.pointer += local.cursor.pointer
    return result
}

fun decodeContainerField(
    c: Cursor,
    fTypeName: String,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): Any? {
    val bare = fTypeName.trimEnd('*').trim()
    val primitiveNames = setOf(
        "Bool_t", "bool", "Char_t", "char", "UChar_t", "unsigned char",
        "Short_t", "short", "UShort_t", "unsigned short", "Int_t", "int",
        "UInt_t", "unsigned int", "Long_t", "Long64_t", "long", "long long",
        "ULong_t", "ULong64_t", "unsigned long", "unsigned long long",
        "Float_t", "float", "Double_t", "double", "Double32_t",
    )
    return when {
        bare.startsWith("TArray") && bare.length <= 9 -> readTArrayField(c, bare)
        bare == "TClonesArray" -> readObjectField(c, "TClonesArray", streamers, tagOffset)
        bare.startsWith("vector<") || bare.startsWith("std::vector<") -> {
            val elem = elementTypeName(bare)
            if (elem in primitiveNames) {
                readStlVectorField(c, bare)
            } else {
                readObjectField(c, bare, streamers, tagOffset)
            }
        }
        bare == "map" || bare.startsWith("map<") || bare.startsWith("std::map<") ->
            error("map внутри split-коллекции не поддержан (не встречен ни разу на реальных файлах)")
        else ->
            readObjectField(c, bare, streamers, tagOffset)
    }
}
