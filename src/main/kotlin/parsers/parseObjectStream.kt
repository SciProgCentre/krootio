package monkey1.parsers

import monkey1.models.TStreamerInfo
import monkey1.models.TStreamerElement

// ROOT data type layout constants for TBuffer binary serialization
private object ElementDataType {

    // Primitive data types (IDs 0-19)
    const val kBase = 0; const val kChar = 1; const val kShort = 2; const val kInt = 3; const val kLong = 4
    const val kFloat = 5; const val kCounter = 6; const val kSharStar = 7; const val kDouble = 8
    const val kDouble32 = 9; const val kLegacyChar = 10; const val kUChar = 11; const val kUShort = 12
    const val kUInt = 13; const val kULong = 14; const val kBits = 15; const val kLong64 = 16
    const val kULong64 = 17; const val kBool = 18; const val kFloat16 = 19

    // Complex C++ objects and pointers (61-71)
    const val kObject = 61; const val kAny = 62; const val kObjectp = 63; const val kObjectP = 64;
    const val kString = 65; const val kTObject = 66; const val kTNamed = 67; const val kAnyp = 68
    const val kAnyP = 69; const val kAnyPnoVT = 70; const val kSTLp = 71

    // Standard collection types (STL) and custom streamers (300-501)
    const val kSTL = 300; const val kSTLstring = 365; const val kStreamer = 500; const val kStreamerLoop = 501

    const val kOffsetL = 20 // Offset for fixed-size arrays (type + 20)
    const val kOffsetP = 40 // Offset for dynamic arrays/pointers (type + 40)

}

private object TBufferMasks {

    // Indicates if a block contains a byte count header (for skipping layout blocks)
    private const val kByteCountMask = 0x40000000L

    // Indicates that a new class definition layout follows in the stream
    private const val kNewClassTag = 0xFFFFFFFFL

    // Indicates whether the read tag is a class layout description or an object reference link
    private const val kClassMask = 0x80000000L

    // Indicates the offset added to the stream position when indexing objects in the reference map
    private const val kMapOffset = 2

    // Indicates that the object has already been serialized and should be read via its reference index
    private const val kIsReferenced = 0x10

    // Indicates that the TObject instance was allocated on the heap during runtime.
    private const val kIsOnHeap = 0x01000000L

    // Indicates that the collection members are serialized element-by-element (column-wise layout)
    private const val kStreamedMemberWise = 0x4000
}

// Standard collection container types used to identify structural layout
private object ESTLType {
    const val kVector = 1; const val kList = 2; const val kDequeue = 3; const val kMap = 4
    const val kMultiMap = 5; const val kSet = 6; const val kMultiSet = 7; const val kString = 365
}

// ROOT framework specialized primitive array wrapper classes
private val TARRAY_CLASSES = setOf(
    "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD"
)

// Binary header metadata preceding a serialized object instance in a stream.
private class ObjectHeader(
    val version: Short,
    val byteCount: Int,
    val start: Int,
    val memberWise: Boolean = false,
    val checksum: Long? = null,
) {
    val hasCount: Boolean get() = byteCount > 0
    val end: Int get() = start + byteCount + 4
    val isForeign: Boolean get() = checksum != null
}

class ObjectStream(
    private val rawData: ByteArray,
    private val tagOffset: Int,
    private val streamers: Map<String, TStreamerInfo>
) {

    var pointer = 0

    // Saving class/object names by their ID to avoid re-reading
    private val classMap = HashMap<Long, String>()
    private val objMap =  HashMap<Long, Any?>()

    fun u8(): Int = rawData[pointer++].toInt() and 0xFF
    fun i8(): Byte = rawData[pointer++]

    fun i16(): Short {
        val v = ((rawData[pointer++].toInt() and 0xFF shl 8) or
                (rawData[pointer + 1].toInt() and 0xFF))
        pointer += 2
        return v.toShort()
    }

    fun u16(): Int = i16().toInt() and 0xFFFF and 0xFFFF

    fun i32(): Int {
        var v = 0
        repeat(4) { v = (v shl 8) or (rawData[pointer++].toInt() and 0xFF) }
        return v
    }

}
