package monkey1.events

import monkey1.models.TKey
import monkey1.parsers.readTKey
import monkey1.utils.putAny
import monkey1.utils.unzipRoot
import space.kscience.dataforge.meta.Meta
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
    buf.short                     // TBasket version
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

data class TLeaf(
    val className: String,
    val name: String,
    val fType: Int?,
    val fLen: Int,
    val fLenType: Int,
    val unsigned: Boolean,
    val leafCountName: String?,
)

@Suppress("UNCHECKED_CAST")
private fun leafFrom(node: Map<String, Any?>): TLeaf {
    val leafCount = node["fLeafCount"] as? Map<String, Any?>
    return TLeaf(
        className = node["@class"] as? String ?: error("у листа нет @class: $node"),
        name = node["fName"] as? String ?: "?",
        fType = (node["fType"] as? Number)?.toInt(),
        fLen = (node["fLen"] as? Number)?.toInt() ?: 1,
        fLenType = (node["fLenType"] as? Number)?.toInt() ?: 0,
        unsigned = node["fIsUnsigned"] == true,
        leafCountName = leafCount?.get("fName") as? String,
    )
}

class BranchView(val members: Map<String, Any?>) {

    val name: String get() = members["fName"] as? String ?: "?"

    private fun longs(key: String): LongArray = when (val v = members[key]) {
        is List<*> -> LongArray(v.size) { (v[it] as Number).toLong() }
        else -> LongArray(0)
    }

    val basketSeek: LongArray by lazy { longs("fBasketSeek") }
    val basketBytes: LongArray by lazy { longs("fBasketBytes") }

    val entryOffsets: LongArray by lazy { longs("fBasketEntry") }

    val numBaskets: Int get() = (members["fWriteBasket"] as? Number)?.toInt() ?: 0
    val numEntries: Long get() = (members["fEntries"] as? Number)?.toLong() ?: 0L
    val entryOffsetLen: Int get() = (members["fEntryOffsetLen"] as? Number)?.toInt() ?: 0

    val splitLevel: Int get() = (members["fSplitLevel"] as? Number)?.toInt() ?: 0

    val branchFType: Int? get() = (members["fType"] as? Number)?.toInt()

    val objectClassName: String? get() =
        (members["fClassName"] as? String)?.takeIf { it.isNotEmpty() }
            ?: (members["fClonesName"] as? String)?.takeIf { it.isNotEmpty() }

    val clonesElementClassName: String? get() =
        (members["fClonesName"] as? String)?.takeIf { it.isNotEmpty() }
            ?: (members["fClassName"] as? String)?.takeIf { it.isNotEmpty() }

    @Suppress("UNCHECKED_CAST")
    val leaves: List<TLeaf> by lazy {
        (members["fLeaves"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.map { leafFrom(it) } ?: emptyList()
    }

    val leaf: TLeaf? get() = leaves.firstOrNull()

    @Suppress("UNCHECKED_CAST")
    val subBranches: List<BranchView> by lazy {
        (members["fBranches"] as? List<*>)
            ?.filterIsInstance<Map<String, Any?>>()
            ?.filter { it.isNotEmpty() }
            ?.map { BranchView(it) } ?: emptyList()
    }

    val interpretation: Interpretation by lazy {
        require(leaves.size == 1) {
            "ветка $name содержит ${leaves.size} листьев — не поддержано"
        }
        interpretationOf(leaves[0], entryOffsetLen)
    }

    fun basketEntryStart(i: Int): Long = entryOffsets.getOrElse(i) { 0L }
    fun basketEntryStop(i: Int): Long = entryOffsets.getOrElse(i + 1) { numEntries }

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

    val firstBasketEntry = branch.basketEntryStart(range.first)
    val from = (start - firstBasketEntry).toInt()
    val to = from + (stop - start).toInt()
    return combined.slice(from.coerceIn(0, combined.size), to.coerceIn(0, combined.size))
}

fun BranchView.toMeta(): Meta = Meta {
    members.forEach { (key, value) -> putAny(key, value) }
}

