package monkey1.parsers

import monkey1.models.FileHeader
import java.nio.ByteBuffer

fun readHeader(mappedHeader: ByteBuffer): FileHeader {

    if(mappedHeader.int != 0x726F6F74) {
        throw Exception("Not a ROOT file")
    }

    with(mappedHeader) {
        val version = int
        val large = version >= 1_000_000
        val begin = int
        val end = when { large -> long else -> int.toLong()}
        val seekfree = when { large -> long else -> int.toLong()}
        val NBytesfree = int
        val nfree = int
        val NBytesName = int
        val Units = get()
        val Compress = int
        val SeekInfo = when { large -> long else -> int.toLong()}
        val NBytesInfo = int
        val UUID_vers = short
        val UUID = ByteArray(16)
        get(UUID)
        return FileHeader(
            version,
            begin,
            end,
            seekfree,
            NBytesfree,
            nfree,
            NBytesName,
            Units,
            Compress,
            SeekInfo,
            NBytesInfo,
            UUID_vers,
            UUID
        )
    }

}
