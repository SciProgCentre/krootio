package monkey1.events

import monkey1.models.TStreamerInfo
import monkey1.parsers.ObjectStream

/**
 * Декодеры контейнеров для полей ВНУТРИ элемента сплитованной коллекции
 * (например fStsHits внутри трека StsVector) — тех самых, что раньше
 * давали "составной или неподдержанный тип fType=62/61".
 *
 * Отличие от ObjectStream.readTArray/readTClonesArray/readSTL: там расчёт
 * идёт на полный протокол ROOT — карту ссылок на классы (classMap),
 * byteCount на верхнем объекте, tagOffset от начала TKey-записи. Здесь
 * этого протокола частично нет: поле лежит как срез внутри плоского
 * потока корзины, и не для каждого типа контейнера в принципе пишется
 * версия/байт-счётчик.
 *
 * Три категории по степени уверенности в формате:
 *
 *  ПРОВЕРЕНО переиспользованием готового кода:
 *   - TClonesArray и произвольные объекты — читаются тем же ObjectStream,
 *     что и весь остальной парсер. У TClonesArray, как и у обычного
 *     WriteObjectAny-объекта, есть собственный byteCount+version, поэтому
 *     самокоррекция ObjectStream сама найдёт конец записи — ровно тот же
 *     приём, что уже работает в readObjectEntry для целых объектов.
 *     Риск ошибки здесь не выше, чем у остального парсера.
 *
 *  ОБОСНОВАННОЕ ПРЕДПОЛОЖЕНИЕ, с самопроверкой:
 *   - TArray* (TArrayI, TArrayD, ...): по коду в самом ObjectStream у них
 *     НЕТ обёртки версии — это подтверждённый факт (readTArray читает
 *     Int-count сразу, без version()). Предполагаем, что то же верно
 *     и для них как для поля объекта, самоограничивающегося через
 *     собственный count.
 *   - vector<примитив>: предполагаем, что запись идёт по тому же
 *     протоколу, что и на уровне обычного объекта (version+count) —
 *     не проверено байтами именно в ЭТОМ контексте, но это тот же самый
 *     механизм сериализации STL, что и везде в ROOT.
 *
 *  ЧЕСТНО НЕ ПОДДЕРЖАНО:
 *   - голый C-массив (Int_t*, Int_t[N]) без отдельного поля-счётчика —
 *     самоограничивающегося признака в потоке нет вообще, длину неоткуда
 *     взять без знания соседних полей того же объекта; вместо угадывания
 *     длины — явная ошибка.
 *   - map/multimap, вложенные контейнеры (vector<vector<X>>) — не
 *     встречены ни разу на реальных файлах на момент написания.
 */

class ContainerCursor(val d: ByteArray) {
    var p = 0

    fun i8(): Byte = d[p++]
    fun u8(): Int = d[p++].toInt() and 0xFF

    fun i16(): Short {
        val v = ((d[p].toInt() and 0xFF) shl 8) or (d[p + 1].toInt() and 0xFF)
        p += 2
        return v.toShort()
    }

    fun i32(): Int {
        var v = 0
        repeat(4) { v = (v shl 8) or (d[p++].toInt() and 0xFF) }
        return v
    }

    fun i64(): Long {
        var v = 0L
        repeat(8) { v = (v shl 8) or (d[p++].toLong() and 0xFF) }
        return v
    }

    fun f32(): Float = Float.fromBits(i32())
    fun f64(): Double = Double.fromBits(i64())

    fun tString(): String {
        var n = u8()
        if (n == 255) n = i32()
        if (n == 0) return ""
        val s = String(d, p, n, Charsets.ISO_8859_1)
        p += n
        return s
    }

    val remaining: Int get() = d.size - p
}

/** Имя базового типа контейнера из строки вида "vector<Int_t>" / "vector<Float_t>". */
private fun elementTypeName(fTypeName: String): String {
    val open = fTypeName.indexOf('<')
    val close = fTypeName.lastIndexOf('>')
    if (open < 0 || close < open) return ""
    return fTypeName.substring(open + 1, close).trim().removeSuffix("*").trim()
}

/** Сопоставление имени примитивного C++-типа с чтением одного значения. */
private fun readPrimitiveByCppName(c: ContainerCursor, typeName: String): Any = when (typeName) {
    "Bool_t", "bool" -> c.u8() != 0
    "Char_t", "char" -> c.i8()
    "UChar_t", "unsigned char" -> c.u8()
    "Short_t", "short" -> c.i16()
    "UShort_t", "unsigned short" -> c.i16().toInt() and 0xFFFF
    "Int_t", "int" -> c.i32()
    "UInt_t", "unsigned int" -> c.i32().toLong() and 0xFFFFFFFFL
    "Long_t", "Long64_t", "long", "long long" -> c.i64()
    "ULong_t", "ULong64_t", "unsigned long", "unsigned long long" -> c.i64()
    "Float_t", "float" -> c.f32()
    "Double_t", "double", "Double32_t" -> c.f64()
    else -> error("неизвестный примитивный тип '$typeName' внутри контейнера")
}

/**
 * TArray* как поле объекта: у него, как и на верхнем уровне ObjectStream,
 * нет обёртки версии — Int-count, затем сами элементы. Проверено кодом
 * readTArray в ObjectStream.kt: тот же класс там читается без version().
 */
private fun readTArrayField(c: ContainerCursor, arrayClassName: String): List<Any> {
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

/**
 * vector<примитив> как поле объекта. ПРЕДПОЛОЖЕНИЕ: та же обвязка
 * version+count, что и у STL-контейнеров на уровне обычного объекта
 * (см. ObjectStream.readSTL) — байтами именно в контексте
 * split-коллекции не проверено. Самопроверка: если count после чтения
 * не укладывается в остаток буфера, бросаем понятную ошибку, а не
 * читаем мусор дальше.
 */
private fun readStlVectorField(c: ContainerCursor, fTypeName: String): List<Any> {
    val elemType = elementTypeName(fTypeName)
    require(elemType.isNotEmpty()) { "не удалось выделить тип элемента из '$fTypeName'" }

    // version+byteCount, как везде в ROOT для объектных полей
    val startP = c.p
    val bcnt = c.i32().toLong() and 0xFFFFFFFFL
    val hasByteCount = (bcnt and 0x40000000L) != 0L && bcnt != 0xFFFFFFFFL
    if (hasByteCount) c.i16() else c.p = startP   // version, если была обёртка — иначе не было и её

    val n = c.i32()
    require(n in 0..c.remaining) {
        "vector<$elemType>: длина $n при остатке буфера ${c.remaining} — " +
                "предположение о формате (version+count), возможно, неверно для этого файла"
    }
    return List(n) { readPrimitiveByCppName(c, elemType) }
}

/**
 * TClonesArray / произвольный объектный класс как поле — переиспользует
 * ObjectStream целиком. У TClonesArray, как и у обычного объекта,
 * записанного через WriteObjectAny, есть собственный byteCount+version,
 * поэтому самокоррекция ObjectStream сама остановится на конце записи —
 * тот же механизм, что уже проверен в readObjectEntry.
 *
 * @param tagOffset позиция начала СРЕЗА относительно начала записи корзины
 *        (включая fKeylen) — нужен для карты ссылок на классы, если внутри
 *        объекта такие ссылки встретятся.
 */
private fun readObjectField(
    c: ContainerCursor,
    className: String,
    streamers: Map<String, TStreamerInfo>,
    tagOffset: Int,
): Any? {
    val local = ObjectStream(c.d.copyOfRange(c.p, c.d.size), tagOffset + c.p, streamers)
    val result = local.readClass(className)
    c.p += local.cursor.pointer
    return result
}

/**
 * Диспетчер по fTypeName. Возвращает декодированное значение и
 * ПРОДВИГАЕТ курсор ровно на столько байт, сколько занял этот контейнер —
 * это то, что делает возможным читать N таких контейнеров подряд без
 * внешней таблицы смещений: каждый самоограничивается через свой
 * собственный признак конца (count, byteCount, ...).
 */
fun decodeContainerField(
    c: ContainerCursor,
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
                // vector<объект> — тот же принцип, что TClonesArray
                readObjectField(c, bare, streamers, tagOffset)
            }
        }
        bare == "map" || bare.startsWith("map<") || bare.startsWith("std::map<") ->
            error("map внутри split-коллекции не поддержан (не встречен ни разу на реальных файлах)")
        else ->
            // произвольный кастомный класс — тот же путь, что TClonesArray
            readObjectField(c, bare, streamers, tagOffset)
    }
}
