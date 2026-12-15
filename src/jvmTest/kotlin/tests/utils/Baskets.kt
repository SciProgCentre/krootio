package space.kscience.krootio.tests.utils

import space.kscience.krootio.event.BranchView
import space.kscience.krootio.event.ByteSource
import java.io.ByteArrayOutputStream

internal fun basketRecord(data: ByteArray, nevBuf: Int, offsets: IntArray? = null): ByteArray {
    val nevBufSize = if (offsets == null) data.size / maxOf(nevBuf, 1) else 1000
    fun header(keylen: Int, objlen: Int) = rootBytes {
        i32(keylen + objlen); u16(4); i32(objlen); i32(0); u16(keylen); u16(1); i32(0); i32(0)
        tstring("TBasket"); tstring("b"); tstring("t")
        u16(3); i32(32000); i32(nevBufSize); i32(nevBuf); i32(keylen + data.size); u8(0)
    }
    val kl = header(0, 0).size
    val plain = if (offsets == null) data else data + rootBytes {
        i32(offsets.size + 1); offsets.forEach { i32(it + kl) }; i32(0)
    }
    return header(kl, plain.size) + plain
}

internal class FakeFile(records: List<ByteArray>) : ByteSource {
    private val bytes: ByteArray
    val locations: List<Pair<Long, Int>>
    val reads = mutableListOf<Long>()

    init {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(100))
        locations = records.map { r -> (out.size().toLong() to r.size).also { out.write(r) } }
        bytes = out.toByteArray()
    }

    @Synchronized
    override fun read(offset: Long, length: Int): ByteArray {
        reads += offset
        return bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
    }
}

internal fun branchOf(
    file: FakeFile, leafClass: String, entryBounds: List<Long>,
    entryOffsetLen: Int = 0, fLen: Int = 1, unsigned: Boolean = false,
) = BranchView(
    mapOf(
        "fName" to "b",
        "fBasketSeek" to file.locations.map { it.first },
        "fBasketBytes" to file.locations.map { it.second },
        "fBasketEntry" to entryBounds,
        "fWriteBasket" to file.locations.size,
        "fEntries" to entryBounds.last(),
        "fEntryOffsetLen" to entryOffsetLen,
        "fLeaves" to listOf(mapOf("@class" to leafClass, "fName" to "b", "fLen" to fLen, "fIsUnsigned" to unsigned)),
    )
)

internal fun embeddedBasketBytes(data: ByteArray, nevBuf: Int, offsets: IntArray? = null): ByteArray {
    fun key(keylen: Int) = rootBytes {
        i32(0); u16(4); i32(0); i32(0); u16(keylen); u16(1); i32(0); i32(0)
        tstring("TBasket"); tstring("b"); tstring("t")
    }
    val keylen = key(0).size + 2 + 4 + 4 + 4 + 4 + 1
    val last = keylen + data.size
    return rootBytes {
        raw(key(keylen))
        u16(3); i32(32000); i32(if (offsets == null) data.size / maxOf(nevBuf, 1) else 1000); i32(nevBuf); i32(last)
        u8(if (offsets == null) 12 else 11)          // +10: буфер есть; %10 == 2: смещений нет
        if (offsets != null) {
            i32(offsets.size); offsets.forEach { i32(it + keylen) }
        }
        raw(ByteArray(keylen)); raw(data)
    }
}

internal fun embeddedBasketMap(data: ByteArray, nevBuf: Int, offsets: IntArray? = null) =
    stream(embeddedBasketBytes(data, nevBuf, offsets)).readClass("TBasket").asMap()
