package monkey1.event

import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class Dtype(val byteSize: Int) {
    BOOL(1),
    INT8(1), UINT8(1),
    INT16(2), UINT16(2),
    INT32(4), UINT32(4),
    INT64(8),
    FLOAT32(4), FLOAT64(8),
}

sealed interface Interpretation {
    val cacheKey: String
    fun basketArray(basket: BasketData): Column
}

private class AsDtype(
    val dtype: Dtype,
    val itemsPerEntry: Int = 1,
) : Interpretation {

    override val cacheKey: String get() = "AsDtype($dtype,$itemsPerEntry)"

    override fun basketArray(basket: BasketData): Column {
        val perEntry = itemsPerEntry.coerceAtLeast(1)
        // Only whole entries: a truncated tail must not produce a partial entry.
        val entries = basket.dataLength / (dtype.byteSize * perEntry)
        val flat = readFlat(basket.data, 0, entries * perEntry * dtype.byteSize, dtype)
        if (perEntry == 1) return flat
        // Fixed-size array leaf (e.g. "fPos[3]/F"): one entry = perEntry values. Regular offsets
        // make entry indexing and slicing work per entry, not per element.
        return Column.Jagged(IntArray(entries + 1) { it * perEntry }, flat)
    }

    companion object {
        fun readFlat(src: ByteArray, offset: Int, length: Int, dtype: Dtype): Column {
            val b = ByteBuffer.wrap(src, offset, length).order(ByteOrder.BIG_ENDIAN)
            val n = length / dtype.byteSize
            return when (dtype) {
                Dtype.BOOL -> Column.Bools(BooleanArray(n) { b.get().toInt() != 0 })
                Dtype.INT8 -> Column.Bytes(ByteArray(n) { b.get() })
                Dtype.UINT8 -> Column.Bytes(ByteArray(n) { b.get() }, unsigned = true)
                Dtype.INT16 -> Column.Shorts(ShortArray(n) { b.short })
                Dtype.UINT16 -> Column.Shorts(ShortArray(n) { b.short }, unsigned = true)
                Dtype.INT32 -> Column.Ints(IntArray(n) { b.int })
                Dtype.UINT32 -> Column.Ints(IntArray(n) { b.int }, unsigned = true)
                Dtype.INT64 -> Column.Longs(LongArray(n) { b.long })
                Dtype.FLOAT32 -> Column.Floats(FloatArray(n) { b.float })
                Dtype.FLOAT64 -> Column.Doubles(DoubleArray(n) { b.double })
            }
        }
    }
}

private class AsJagged(
    val content: Dtype,
    val headerBytes: Int = 0,
) : Interpretation {

    override val cacheKey: String get() = "AsJagged($content,$headerBytes)"

    override fun basketArray(basket: BasketData): Column {
        val offsets = basket.entryOffsets
            ?: error("basket without fEntryOffset, but interpretation expect dynamic length")

        val size = content.byteSize
        val entries = offsets.size - 1

        val out = IntArray(entries + 1)
        var total = 0
        for (i in 0 until entries) {
            val from = offsets[i] + headerBytes
            val to = offsets[i + 1]
            require(to >= from && to <= basket.dataLength) {
                "incorrect offset of $i: $from..$to with length ${basket.dataLength}"
            }
            out[i] = total
            total += (to - from) / size
        }
        out[entries] = total

        val flat = ByteArray(total * size)
        var w = 0
        for (i in 0 until entries) {
            val from = offsets[i] + headerBytes
            val len = offsets[i + 1] - from
            System.arraycopy(basket.data, from, flat, w, len)
            w += len
        }

        return Column.Jagged(out, AsDtype.readFlat(flat, 0, flat.size, content))
    }
}

fun interpretationOf(leaf: TLeaf, entryOffsetLen: Int): Interpretation {
    val dtype = when (leaf.className) {
        "TLeafO" -> Dtype.BOOL
        "TLeafB" -> if (leaf.unsigned) Dtype.UINT8 else Dtype.INT8
        "TLeafS" -> if (leaf.unsigned) Dtype.UINT16 else Dtype.INT16
        "TLeafI" -> if (leaf.unsigned) Dtype.UINT32 else Dtype.INT32
        "TLeafL" -> Dtype.INT64
        "TLeafF" -> Dtype.FLOAT32
        "TLeafD" -> Dtype.FLOAT64
        // Data member of a split object: the type comes from the streamer type code.
        "TLeafElement" -> {
            val t = leaf.fType ?: error("the leaf ${leaf.name} (TLeafElement) has no fType")
            when (if (t in 20..39) t - 20 else t) {
                1, 10 -> Dtype.INT8
                11 -> Dtype.UINT8
                18 -> Dtype.BOOL
                2 -> Dtype.INT16
                12 -> Dtype.UINT16
                3, 6 -> Dtype.INT32
                13, 15 -> Dtype.UINT32
                4, 14, 16, 17 -> Dtype.INT64
                5, 9 -> Dtype.FLOAT32        // Double32_t without range is stored as float
                8 -> Dtype.FLOAT64
                else -> error("the leaf ${leaf.name} (TLeafElement, fType=$t) is not a basic type")
            }
        }
        else -> error("the leaf ${leaf.className} unresolved")
    }

    return if (entryOffsetLen > 0) AsJagged(dtype) else AsDtype(dtype, leaf.fLen)
}
