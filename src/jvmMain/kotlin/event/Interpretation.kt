package space.kscience.krootio.event

import space.kscience.krootio.models.BasicType
import space.kscience.krootio.models.RealPacking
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

/**
 * TLeafC ("char*" / "Str/C"): every entry is 1 byte of length (255 means an Int32 length follows)
 * and then the bytes themselves. Entry boundaries come from fEntryOffset.
 */
private object AsStrings : Interpretation {

    override val cacheKey: String get() = "AsStrings"

    override fun basketArray(basket: BasketData): Column {
        val offsets = basket.entryOffsets
            ?: error("TLeafC basket without fEntryOffset")
        val entries = offsets.size - 1
        val b = basket.data
        return Column.Strings(Array(entries) { i ->
            var p = offsets[i]
            val end = offsets[i + 1]
            require(p in 0..end && end <= basket.dataLength) { "incorrect offset of $i: $p..$end" }
            if (p == end) return@Array ""
            var n = b[p++].toInt() and 0xFF
            if (n == 255) {
                n = ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or
                        ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
                p += 4
            }
            require(n >= 0 && p + n <= end) { "TLeafC entry $i: length $n does not fit $p..$end" }
            String(b, p, n, Charsets.ISO_8859_1)
        })
    }
}

/** Basic type stored in [this] leaf, or null (TLeafC, TLeafElement of an object/container...). */
internal fun TLeaf.basicType(): BasicType? =
    if (className == "TLeafElement") BasicType.ofStreamerType(fType) else BasicType.ofLeafClass(className, unsigned)

/**
 * Double32_t / Float16_t leaves: the byte size depends on the packing, values are decoded one by one.
 * [itemsPerEntry] > 1 is a fixed-size array; [jagged] means entry boundaries come from fEntryOffset.
 */
private class AsPackedReal(
    val type: BasicType,
    val packing: RealPacking,
    val itemsPerEntry: Int,
    val jagged: Boolean,
    val headerBytes: Int,
) : Interpretation {

    override val cacheKey: String get() = "AsPackedReal($type,$packing,$itemsPerEntry,$jagged,$headerBytes)"

    private fun column(b: ByteArray, from: Int, count: Int): Column = when (type) {
        BasicType.FLOAT16 -> Column.Floats(FloatArray(count) { type.decode(b, from + it * type.size(packing), packing) as Float })
        else -> Column.Doubles(DoubleArray(count) { type.decode(b, from + it * type.size(packing), packing) as Double })
    }

    override fun basketArray(basket: BasketData): Column {
        val size = type.size(packing)
        if (!jagged) {
            val perEntry = itemsPerEntry.coerceAtLeast(1)
            val entries = basket.dataLength / (size * perEntry)
            val flat = column(basket.data, 0, entries * perEntry)
            return if (perEntry == 1) flat else Column.Jagged(IntArray(entries + 1) { it * perEntry }, flat)
        }
        val offsets = basket.entryOffsets ?: error("basket without fEntryOffset, but interpretation expect dynamic length")
        val entries = offsets.size - 1
        val out = IntArray(entries + 1)
        val values = ArrayList<Any>()
        for (i in 0 until entries) {
            val from = offsets[i] + headerBytes
            val to = offsets[i + 1]
            require(to >= from && to <= basket.dataLength) { "incorrect offset of $i: $from..$to with length ${basket.dataLength}" }
            out[i] = values.size
            values.addAll(type.decodeAll(basket.data, from, (to - from) / size, packing))
        }
        out[entries] = values.size
        val content = when (type) {
            BasicType.FLOAT16 -> Column.Floats(FloatArray(values.size) { values[it] as Float })
            else -> Column.Doubles(DoubleArray(values.size) { values[it] as Double })
        }
        return Column.Jagged(out, content)
    }
}

/**
 * @param elementTitle title of the streamer element behind a TLeafElement; carries the
 *   "[xmin,xmax,nbits]" range of Double32_t / Float16_t members. TLeafD32/TLeafF16 use the leaf title.
 */
fun interpretationOf(leaf: TLeaf, entryOffsetLen: Int, elementTitle: String? = null): Interpretation {
    if (leaf.className == "TLeafC") return AsStrings

    val type = leaf.basicType() ?: when (leaf.className) {
        "TLeafElement" -> error("the leaf ${leaf.name} (TLeafElement, fType=${leaf.fType}) is not a basic type")
        else -> error("the leaf ${leaf.className} unresolved")
    }
    // kOffsetP member ("T* fX; //[fN]"): each entry is a 1-byte "not null" flag, then N values.
    val offsetP = leaf.className == "TLeafElement" && BasicType.isVariableArray(leaf.fType ?: 0)
    val headerBytes = if (offsetP) 1 else 0
    val jagged = offsetP || entryOffsetLen > 0

    if (type.isPackedReal) {
        val title = if (leaf.className == "TLeafElement") elementTitle else leaf.title
        return AsPackedReal(type, RealPacking.of(type, title), leaf.fLen, jagged, headerBytes)
    }
    val dtype = type.dtype ?: error("no column type for $type")
    return if (jagged) AsJagged(dtype, headerBytes) else AsDtype(dtype, leaf.fLen)
}
