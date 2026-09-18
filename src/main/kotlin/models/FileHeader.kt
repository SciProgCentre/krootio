package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class FileHeader (
    val version: Int,
    val begin: Int,
    val end: Long,
    val seekFree: Long,
    val NBytesfree: Int,
    val nfree: Int,
    val NBytesName: Int,
    val Units: Byte,
    val Compress: Int,
    val SeekInfo: Long,
    val NBytesInfo: Int,
    val UUID_vers: Short,
    val UUID: ByteArray
)  : MetaRepr {
    override fun toMeta(): Meta {
        return Meta {
            "version" put version
            "begin" put begin
            "end" put end
            "seekFree" put seekFree
            "NBytesfree" put NBytesfree
            "nfree" put nfree
            "NBytesName" put NBytesName
            "units" put Units
            "compress" put Compress
            "seekInfo" put SeekInfo
            "NBytesInfo" put NBytesInfo
            "UUID_vers" put UUID_vers
            "UUID" put UUID.joinToString("") { "%02x".format(it) }
        }
    }
}