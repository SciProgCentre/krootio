package monkey1.models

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
)