package monkey1.events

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

class AsDtype(
    val dtype: Dtype,
    val itemsPerEntry: Int = 1,
) : Interpretation {

    override val cacheKey: String get() = "AsDtype($dtype,$itemsPerEntry)"

    override fun basketArray(basket: BasketData): Column =
        readFlat(basket.data, 0, basket.dataLength, dtype)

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

class AsJagged(
    val content: Dtype,
    val headerBytes: Int = 0,
) : Interpretation {

    override val cacheKey: String get() = "AsJagged($content,$headerBytes)"

    override fun basketArray(basket: BasketData): Column {
        val offsets = basket.entryOffsets
            ?: error("корзина без fEntryOffset, а интерпретация ожидает переменную длину")

        val size = content.byteSize
        val entries = offsets.size - 1

        val out = IntArray(entries + 1)
        var total = 0
        for (i in 0 until entries) {
            val from = offsets[i] + headerBytes
            val to = offsets[i + 1]
            require(to >= from && to <= basket.dataLength) {
                "некорректное смещение записи $i: $from..$to при длине ${basket.dataLength}"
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

fun interpretationOf(leaf: Map<String, Any?>, entryOffsetLen: Int): Interpretation {
    val leafClass = leaf["@class"] as? String ?: error("у листа нет класса")
    val fLen = (leaf["fLen"] as? Number)?.toInt() ?: 1
    val unsigned = leaf["fIsUnsigned"] == true

    val dtype = when (leafClass) {
        "TLeafO" -> Dtype.BOOL
        "TLeafB" -> if (unsigned) Dtype.UINT8 else Dtype.INT8
        "TLeafS" -> if (unsigned) Dtype.UINT16 else Dtype.INT16
        "TLeafI" -> if (unsigned) Dtype.UINT32 else Dtype.INT32
        "TLeafL" -> Dtype.INT64
        "TLeafF" -> Dtype.FLOAT32
        "TLeafD" -> Dtype.FLOAT64
        else -> error("лист $leafClass не поддержан")
    }

    return if (entryOffsetLen > 0) AsJagged(dtype) else AsDtype(dtype, fLen)
}
