package space.kscience.krootio.models

import space.kscience.krootio.event.Dtype
import space.kscience.krootio.utils.Cursor

enum class BasicType(
    val code: Int,
    val fixedSize: Int,
    val dtype: Dtype?,
    val cppNames: Set<String>,
) {
    CHAR(1, 1, Dtype.INT8, setOf("char", "Char_t", "signed char", "int8_t", "Int8_t")),
    SHORT(2, 2, Dtype.INT16, setOf("short", "Short_t", "int16_t", "Short16_t", "Int16_t")),
    INT(3, 4, Dtype.INT32, setOf("int", "Int_t", "int32_t", "Int32_t")),
    LONG(4, 8, Dtype.INT64, setOf("long", "Long_t")),
    FLOAT(5, 4, Dtype.FLOAT32, setOf("float", "Float_t")),
    COUNTER(6, 4, Dtype.INT32, emptySet()),
    DOUBLE(8, 8, Dtype.FLOAT64, setOf("double", "Double_t")),
    DOUBLE32(9, -1, null, setOf("Double32_t")),
    LEGACY_CHAR(10, 1, Dtype.INT8, emptySet()),
    UCHAR(11, 1, Dtype.UINT8, setOf("unsigned char", "UChar_t", "Byte_t", "uint8_t", "UInt8_t")),
    USHORT(12, 2, Dtype.UINT16, setOf("unsigned short", "UShort_t", "uint16_t", "UShort16_t", "UInt16_t")),
    UINT(13, 4, Dtype.UINT32, setOf("unsigned int", "unsigned", "UInt_t", "uint32_t", "UInt32_t")),
    ULONG(14, 8, Dtype.INT64, setOf("unsigned long", "ULong_t")),
    BITS(15, 4, Dtype.UINT32, emptySet()),
    LONG64(16, 8, Dtype.INT64, setOf("long long", "Long64_t", "int64_t", "Int64_t")),
    ULONG64(17, 8, Dtype.INT64, setOf("unsigned long long", "ULong64_t", "uint64_t", "UInt64_t")),
    BOOL(18, 1, Dtype.BOOL, setOf("bool", "Bool_t")),
    FLOAT16(19, -1, null, setOf("Float16_t"));

    val isPackedReal: Boolean get() = fixedSize < 0

    /** Bytes per value. [packing] matters only for [DOUBLE32] and [FLOAT16]. */
    fun size(packing: RealPacking = defaultPacking()): Int = if (fixedSize > 0) fixedSize else packing.size

    /** Packing used when the element has no range in its title. */
    fun defaultPacking(): RealPacking = RealPacking.of(this, null)

    /** Decodes one value at [pos] of [b] (big-endian). */
    fun decode(b: ByteArray, pos: Int, packing: RealPacking = defaultPacking()): Any = when (this) {
        CHAR, LEGACY_CHAR -> b[pos]
        UCHAR -> b[pos].toInt() and 0xFF
        BOOL -> b[pos].toInt() != 0
        SHORT -> be16(b, pos).toShort()
        USHORT -> be16(b, pos)
        INT, COUNTER -> be32(b, pos)
        UINT, BITS -> be32(b, pos).toLong() and 0xFFFFFFFFL
        LONG, ULONG, LONG64, ULONG64 -> be64(b, pos)
        FLOAT -> Float.fromBits(be32(b, pos))
        DOUBLE -> Double.fromBits(be64(b, pos))
        DOUBLE32 -> packing.decode(b, pos)
        FLOAT16 -> packing.decode(b, pos).toFloat()
    }

    /** Decodes [count] consecutive values starting at [pos]. */
    fun decodeAll(b: ByteArray, pos: Int, count: Int, packing: RealPacking = defaultPacking()): List<Any> {
        val s = size(packing)
        require(count >= 0 && pos + count.toLong() * s <= b.size) { "$this: $count value(s) at $pos exceed ${b.size} byte(s)" }
        return List(count) { decode(b, pos + it * s, packing) }
    }

    /** Reads one value from [c] and advances it. */
    fun read(c: Cursor, packing: RealPacking = defaultPacking()): Any {
        val s = size(packing)
        require(c.pointer + s <= c.data.size) { "$this: $s byte(s) at ${c.pointer} exceed ${c.data.size}" }
        return decode(c.data, c.pointer, packing).also { c.pointer += s }
    }

    companion object {
        private val byCode: Array<BasicType?> = arrayOfNulls<BasicType>(20).also { a -> entries.forEach { a[it.code] = it } }
        private val byName: Map<String, BasicType> = entries.flatMap { t -> t.cppNames.map { it to t } }.toMap()

        const val OFFSET_L = 20   // fixed-size array  "T fX[N]"
        const val OFFSET_P = 40   // variable array    "T* fX; //[fN]"

        /** A plain basic code 1..19. */
        fun ofCode(code: Int): BasicType? = byCode.getOrNull(code)

        /**
         * Basic type of a streamer element / TLeafElement type code, also for arrays of it
         * (code + 20, and code + 40 when [allowVariableArray]).
         */
        fun ofStreamerType(fType: Int?, allowVariableArray: Boolean = true): BasicType? = when (fType) {
            null -> null
            in 1..19 -> ofCode(fType)
            in 21..39 -> ofCode(fType - OFFSET_L)
            in 41..59 -> if (allowVariableArray) ofCode(fType - OFFSET_P) else null
            else -> null
        }

        fun isFixedArray(fType: Int): Boolean = fType in 21..39
        fun isVariableArray(fType: Int): Boolean = fType in 41..59

        /** C++ / ROOT typedef name ("Int_t", "unsigned int", "std::uint32_t", "Double32_t"...). */
        fun ofCppName(name: String): BasicType? =
            byName[name.trim().removeSuffix("*").trim().removePrefix("std::")]

        /** Basic type stored by a TLeaf class (TLeafElement is resolved by its fType instead). */
        fun ofLeafClass(className: String, unsigned: Boolean): BasicType? = when (className) {
            "TLeafO" -> BOOL
            "TLeafB" -> if (unsigned) UCHAR else CHAR
            "TLeafS" -> if (unsigned) USHORT else SHORT
            "TLeafI" -> if (unsigned) UINT else INT
            "TLeafL" -> if (unsigned) ULONG64 else LONG64
            "TLeafF" -> FLOAT
            "TLeafD" -> DOUBLE
            "TLeafF16" -> FLOAT16
            "TLeafD32" -> DOUBLE32
            else -> null
        }

        private fun be16(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
        internal fun be32(b: ByteArray, p: Int) =
            ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or
                    ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
        private fun be64(b: ByteArray, p: Int) = (be32(b, p).toLong() shl 32) or (be32(b, p + 4).toLong() and 0xFFFFFFFFL)
    }
}

/**
 * On-disk form of a Double32_t / Float16_t value, as TBufferFile::ReadDouble32 / ReadFloat16 decide it
 * from the range in the element title ("//[xmin,xmax,nbits]").
 */
sealed class RealPacking(val size: Int) {

    abstract fun decode(b: ByteArray, pos: Int): Double

    /** Plain 4-byte float (Double32_t without range). */
    data object Float32 : RealPacking(4) {
        override fun decode(b: ByteArray, pos: Int) = Float.fromBits(BasicType.be32(b, pos)).toDouble()
    }

    /** UInt_t scaled into [xmin, xmax]: value = xmin + raw / factor (TBufferFile::ReadWithFactor). */
    data class Ranged(val xmin: Double, val factor: Double) : RealPacking(4) {
        override fun decode(b: ByteArray, pos: Int) =
            (BasicType.be32(b, pos).toLong() and 0xFFFFFFFFL).toDouble() / factor + xmin
    }

    /** 1-byte exponent + 2-byte mantissa with [nbits] bits kept (TBufferFile::ReadWithNbits). */
    data class Truncated(val nbits: Int) : RealPacking(3) {
        override fun decode(b: ByteArray, pos: Int): Double {
            val exp = b[pos].toInt() and 0xFF
            val man = ((b[pos + 1].toInt() and 0xFF) shl 8) or (b[pos + 2].toInt() and 0xFF)
            var bits = exp shl 23
            bits = bits or ((man and ((1 shl (nbits + 1)) - 1)) shl (23 - nbits))
            var f = Float.fromBits(bits)
            if ((man and (1 shl (nbits + 1))) != 0) f = -f
            return f.toDouble()
        }
    }

    companion object {
        /** Packing of [type] for an element whose title is [title]; non-real types get [Float32] (unused). */
        fun of(type: BasicType, title: String?): RealPacking {
            if (!type.isPackedReal) return Float32
            val r = parseRange(title)
            if (r.factor != 0.0) return Ranged(r.xmin, r.factor)
            val nbits = r.xmin.toInt()
            return when (type) {
                BasicType.DOUBLE32 -> if (nbits == 0) Float32 else Truncated(nbits)
                else -> Truncated(if (nbits == 0) 12 else nbits)
            }
        }

        internal data class Range(val xmin: Double, val xmax: Double, val factor: Double)

        /** Port of TStreamerElement::GetRange. */
        internal fun parseRange(comments: String?): Range {
            val none = Range(0.0, 0.0, 0.0)
            if (comments == null) return none
            var left = comments.indexOf('[').takeIf { it >= 0 } ?: return none
            var right = comments.indexOf(']', left).takeIf { it >= 0 } ?: return none
            var comma = comments.indexOf(',', left)
            if (comma < 0 || comma > right) {
                // the first bracket may be a dimension ("[fN]"); look at the next one
                left = comments.indexOf('[', right).takeIf { it >= 0 } ?: return none
                right = comments.indexOf(']', left).takeIf { it >= 0 } ?: return none
                comma = comments.indexOf(',', left)
                if (comma < 0 || comma > right) return none
            }
            var nbits = 32
            val comma2 = comments.indexOf(',', comma + 1).takeIf { it in 0 until right }
            if (comma2 != null) {
                nbits = comments.substring(comma2 + 1, right).trim().takeWhile { it.isDigit() || it == '-' }.toIntOrNull() ?: 32
                if (nbits < 2 || nbits > 32) nbits = 32
                right = comma2
            }
            var xmin = parseBound(comments.substring(left + 1, comma))
            val xmax = parseBound(comments.substring(comma + 1, right))
            var factor = 0.0
            if (xmin >= xmax && nbits < 15) xmin = nbits + 0.1
            if (xmin < xmax) {
                val bigint = if (nbits < 32) (1L shl nbits).toDouble() else 0xFFFFFFFFL.toDouble()
                factor = bigint / (xmax - xmin)
            }
            return Range(xmin, xmax, factor)
        }

        private fun parseBound(raw: String): Double {
            val s = raw.lowercase().replace(" ", "")
            if (!s.contains("pi")) return s.toDoubleOrNull() ?: leadingNumber(s)
            var v = when {
                s.contains("2pi") || s.contains("2*pi") || s.contains("twopi") -> 2 * Math.PI
                s.contains("pi/2") -> Math.PI / 2
                s.contains("pi/4") -> Math.PI / 4
                else -> Math.PI
            }
            if (s.contains("-")) v = -v
            return v
        }

        /** sscanf("%lg") semantics: the longest numeric prefix, 0 if none. */
        private fun leadingNumber(s: String): Double {
            val m = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").find(s) ?: return 0.0
            return m.value.toDoubleOrNull() ?: 0.0
        }
    }
}
