package space.kscience.krootio.utils

/** Contains the current read position in a byte buffer and decodes primitive values from it.
 * We need that class to not dublicate primitive value calculation functions
 * which uses in parseObjectStream.kt and parseStreamerInfo.
 * */
class Cursor(
    val data: ByteArray,
    var pointer: Int = 0
) {

    private fun requireBytes(n: Int) {
        if (pointer < 0 || pointer + n > data.size) {
            throw IndexOutOfBoundsException(
                "Cursor: need $n byte(s) at pointer=$pointer, but data.size=${data.size} (would need up to ${pointer + n})"
            )
        }
    }

    fun u8(): Int { requireBytes(1); return data[pointer++].toInt() and 0xFF }

    fun i8(): Byte { requireBytes(1); return data[pointer++] }

    fun i16(): Short {
        requireBytes(2)
        val v = ((data[pointer].toInt() and 0xFF) shl 8) or
                (data[pointer + 1].toInt() and 0xFF)
        pointer += 2
        return v.toShort()
    }

    fun u16(): Int = i16().toInt() and 0xFFFF

    fun i32(): Int {
        requireBytes(4)
        var v = 0
        repeat(4) { v = (v shl 8) or (data[pointer++].toInt() and 0xFF) }
        return v
    }

    fun u32(): UInt = i32().toUInt()

    fun u32L(): Long = i32().toLong() and 0xFFFFFFFFL

    fun i64(): Long {
        requireBytes(8)
        var v = 0L
        repeat(8) { v = (v shl 8) or (data[pointer++].toLong() and 0xFF) }
        return v
    }

    fun f32(): Float = Float.fromBits(i32())

    fun f64(): Double = Double.fromBits(i64())

    fun skip(n: Int) {
        pointer += n
    }

    /**
     * Checks a count read from the stream before allocating [n] items of at least [minItemBytes] bytes each:
     * a garbage count must fail here, not in the allocation.
     */
    fun checkCount(n: Int, minItemBytes: Int = 1, what: String = "count"): Int {
        val remaining = data.size - pointer
        if (n < 0 || n.toLong() * minItemBytes > remaining) {
            throw IndexOutOfBoundsException(
                "Cursor: $what $n (x$minItemBytes byte(s)) exceeds remaining $remaining byte(s) at pointer=$pointer"
            )
        }
        return n
    }

    fun peekU32(): Long {
        if (pointer + 4 > data.size) return 0L
        var v = 0
        for (i in 0 until 4) v = (v shl 8) or (data[pointer + i].toInt() and 0xFF)
        return v.toLong() and 0xFFFFFFFF
    }

    fun readTString(): String {
        var length = u8()
        if (length == 255) length = i32()
        if (length == 0) return ""
        requireBytes(length)
        val s = String(data, pointer, length, Charsets.ISO_8859_1)
        pointer += length
        return s
    }

    fun readCString(): String {
        val start = pointer
        while (pointer < data.size && data[pointer] != 0.toByte()) pointer++
        val s = String(data, start, pointer - start, Charsets.ISO_8859_1)
        // Skip the terminator only if it is actually there; an unterminated string ends at the buffer end.
        if (pointer < data.size) pointer++
        return s
    }
}
