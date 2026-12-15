package space.kscience.krootio.tests.utils

import space.kscience.krootio.parsers.ObjectStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

internal class RootBytes {
    private val bos = ByteArrayOutputStream()
    private val out = DataOutputStream(bos)

    fun u8(v: Int) = apply { out.writeByte(v) }
    fun u16(v: Int) = apply { out.writeShort(v) }
    fun i32(v: Int) = apply { out.writeInt(v) }
    fun i32(v: Long) = apply { out.writeInt(v.toInt()) }
    fun i64(v: Long) = apply { out.writeLong(v) }
    fun f32(v: Float) = apply { out.writeFloat(v) }
    fun f64(v: Double) = apply { out.writeDouble(v) }
    fun raw(b: ByteArray) = apply { out.write(b) }

    fun tstring(s: String) = apply {
        val b = s.toByteArray(Charsets.ISO_8859_1)
        if (b.size < 255) u8(b.size) else { u8(255); i32(b.size) }
        raw(b)
    }

    fun cstring(s: String) = apply { raw(s.toByteArray(Charsets.ISO_8859_1)); u8(0) }

    fun tobject(uid: Int = 0, bits: Int = 0, pid: Int = 0) = apply {
        u16(1); i32(uid); i32(bits)
        if (bits and 0x10 != 0) u16(pid)
    }

    fun withByteCount(block: RootBytes.() -> Unit) = apply {
        val inner = RootBytes().apply(block).bytes()
        i32(0x40000000 or inner.size)
        raw(inner)
    }

    fun bytes(): ByteArray { out.flush(); return bos.toByteArray() }
}

internal fun rootBytes(block: RootBytes.() -> Unit) = RootBytes().apply(block).bytes()

internal fun stream(data: ByteArray, tagOffset: Int = 0) = ObjectStream(data, tagOffset, emptyMap())

@Suppress("UNCHECKED_CAST")
internal fun Any?.asMap() = this as Map<String, Any?>
