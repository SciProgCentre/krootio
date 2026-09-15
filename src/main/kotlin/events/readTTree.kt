package monkey1.events

import monkey1.models.TKey
import monkey1.parsers.readTKey
import monkey1.utils.unzipRoot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService

interface ByteSource {
    fun read(offset: Long, length: Int): ByteArray
}

class BasketData(
    val numEntries: Int,
    val data: ByteArray,
    val dataLength: Int,
    val entryOffsets: IntArray?,
    val keylen: Int,
)

private class BasketHeader(
    val key: TKey,
    val fNevBufSize: Int,
    val fNevBuf: Int,
    val fLast: Int,
    val headerEnd: Int,
) {
    val keylen: Int get() = key.keylen.toInt() and 0xFFFF
    val dataBytes: Int get() = fLast - keylen
    val fixedLength: Boolean get() = fNevBufSize * fNevBuf + keylen == fLast
}

private fun readBasketHeader(record: ByteArray): BasketHeader {
    val buf = ByteBuffer.wrap(record).order(ByteOrder.BIG_ENDIAN)
    val key = readTKey(buf)
    buf.short                     // версия TBasket
    buf.int                       // fBufferSize
    val fNevBufSize = buf.int
    val fNevBuf = buf.int
    val fLast = buf.int
    buf.get()                     // flag
    return BasketHeader(key, fNevBufSize, fNevBuf, fLast, buf.position())
}

fun readBasket(record: ByteArray): BasketData {
    val h = readBasketHeader(record)
    val keylen = h.keylen

    check(h.headerEnd == keylen) {
        "поля корзины закончились на ${h.headerEnd}, а fKeylen = $keylen — " +
                "раскладка TBasket отличается от ожидаемой"
    }

    val payload = record.copyOfRange(keylen, record.size)
    val plain = if (payload.size == h.key.objlen) payload else unzipRoot(payload, h.key.objlen)

    if (h.fixedLength) {
        return BasketData(h.fNevBuf, plain, minOf(h.dataBytes, plain.size), null, keylen)
    }

    val tail = ByteBuffer.wrap(plain, h.dataBytes, plain.size - h.dataBytes)
        .order(ByteOrder.BIG_ENDIAN)
    val n = tail.int
    require(n >= h.fNevBuf) { "массив смещений короче числа записей: $n < ${h.fNevBuf}" }

    val offsets = IntArray(h.fNevBuf + 1)
    for (i in 0 until h.fNevBuf) offsets[i] = tail.int - keylen
    offsets[h.fNevBuf] = h.dataBytes

    return BasketData(h.fNevBuf, plain, h.dataBytes, offsets, keylen)
}

class BranchView(val members: Map<String, Any?>) {

    val name: String get() = members["fName"] as? String ?: ""

    private fun longs(key: String): LongArray = when (val v = members[key]) {
        is List<*> -> LongArray(v.size) { (v[it] as Number).toLong() }
        else -> LongArray(0)
    }

    val basketSeek: LongArray by lazy { longs("fBasketSeek") }
    val basketBytes: LongArray by lazy { longs("fBasketBytes") }

    /** fBasketEntry: границы записей, длина = numBaskets + 1. */
    val entryOffsets: LongArray by lazy { longs("fBasketEntry") }

    val numBaskets: Int get() = (members["fWriteBasket"] as? Number)?.toInt() ?: 0
    val numEntries: Long get() = (members["fEntries"] as? Number)?.toLong() ?: 0L
    val entryOffsetLen: Int get() = (members["fEntryOffsetLen"] as? Number)?.toInt() ?: 0

    @Suppress("UNCHECKED_CAST")
    val leaves: List<Map<String, Any?>>
        get() = (members["fLeaves"] as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    val subBranches: List<BranchView>
        get() = (members["fBranches"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { BranchView(it) } ?: emptyList()

    val interpretation: Interpretation by lazy {
        require(leaves.size == 1) {
            "ветка $name содержит ${leaves.size} листьев — не поддержано"
        }
        interpretationOf(leaves[0], entryOffsetLen)
    }

    fun basketEntryStart(i: Int): Long = entryOffsets.getOrElse(i) { 0L }
    fun basketEntryStop(i: Int): Long = entryOffsets.getOrElse(i + 1) { numEntries }

    /** Номера корзин, покрывающих диапазон записей. */
    fun basketsForRange(entryStart: Long, entryStop: Long): IntRange {
        var first = 0
        var last = -1
        for (i in 0 until numBaskets) {
            val from = basketEntryStart(i)
            val to = basketEntryStop(i)
            if (to <= entryStart) { first = i + 1; continue }
            if (from >= entryStop) break
            last = i
        }
        return if (last < first) IntRange.EMPTY else first..last
    }
}

/**
 * Чтение диапазона записей ветки.
 *
 * Читаются только те корзины, что попадают в диапазон; лишнее по краям
 * отрезается, потому что границы корзин с запрошенным диапазоном
 * не совпадают.
 *
 * @param entryStart первая запись; отрицательное значение считается с конца
 * @param entryStop  первая исключённая запись; null означает до конца
 * @param executor   если задан, корзины распаковываются параллельно
 */
fun readBranchColumn(
    branch: BranchView,
    source: ByteSource,
    entryStart: Long = 0,
    entryStop: Long? = null,
    executor: ExecutorService? = null,
): Column {

    val total = branch.numEntries
    val start = if (entryStart < 0) maxOf(0L, total + entryStart) else minOf(entryStart, total)
    val stop = when {
        entryStop == null -> total
        entryStop < 0 -> maxOf(0L, total + entryStop)
        else -> minOf(entryStop, total)
    }
    if (stop <= start) return Column.concat(emptyList())

    val range = branch.basketsForRange(start, stop)
    if (range.isEmpty()) return Column.concat(emptyList())

    val interp = branch.interpretation

    // чтение с диска последовательное, распаковка — параллельная
    val records = range.mapNotNull { i ->
        val seek = branch.basketSeek.getOrNull(i) ?: return@mapNotNull null
        val nbytes = branch.basketBytes.getOrNull(i)?.toInt() ?: return@mapNotNull null
        if (seek <= 0L || nbytes <= 0) null else i to source.read(seek, nbytes)
    }

    val columns: List<Column> = if (executor == null) {
        records.map { (_, rec) -> interp.basketArray(readBasket(rec)) }
    } else {
        val tasks = records.map { (_, rec) ->
            Callable { interp.basketArray(readBasket(rec)) }
        }
        executor.invokeAll(tasks).map { it.get() }
    }

    val combined = Column.concat(columns)

    // обрезка до точных границ
    val firstBasketEntry = branch.basketEntryStart(range.first)
    val from = (start - firstBasketEntry).toInt()
    val to = from + (stop - start).toInt()
    return combined.slice(from.coerceIn(0, combined.size), to.coerceIn(0, combined.size))
}
