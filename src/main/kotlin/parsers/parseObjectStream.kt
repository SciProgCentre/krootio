package monkey1.parsers

import monkey1.models.TStreamerInfo
import monkey1.models.TStreamerElement
import javax.xml.stream.events.Characters

/** ROOT data type layout constants for TBuffer binary serialization */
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

/** Indicates if a block contains a byte count header (for skipping layout blocks) */
private const val kByteCountMask = 0x40000000L

/** Indicates that a new class definition layout follows in the stream */
private const val kNewClassTag = 0xFFFFFFFFL

/** Indicates whether the read tag is a class layout description or an object reference link */
private const val kClassMask = 0x80000000L

/** Indicates the offset added to the stream position when indexing objects in the reference map */
private const val kMapOffset = 2

/** Indicates that the object has already been serialized and should be read via its reference index */
private const val kIsReferenced = 0x10

/** Indicates that the TObject instance was allocated on the heap during runtime. */
private const val kIsOnHeap = 0x01000000L

/** Indicates that the collection members are serialized element-by-element (column-wise layout) */
private const val kStreamedMemberWise = 0x4000


/** Standard collection container's types used to identify structural layout */
private object ESTLType {
    const val kVector = 1; const val kList = 2; const val kDequeue = 3; const val kMap = 4
    const val kMultiMap = 5; const val kSet = 6; const val kMultiSet = 7; const val kString = 365
}

/** ROOT specialized primitive array wrapper classes */
private val TARRAY_CLASSES = setOf(
    "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD"
)

private class ObjectVersion(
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

    private val classMap = HashMap<Long, String>() // Saving class name by their ID to avoid re-reading
    private val objMap =  HashMap<Long, Any?>() // Saving object name by their ID to avoid re-reading

    /** === Primitives reading === */

    fun u8(): Int = rawData[pointer++].toInt() and 0xFF
    fun i8(): Byte = rawData[pointer++]

    fun i16(): Short {
        val v = ((rawData[pointer].toInt() and 0xFF shl 8) or
                (rawData[pointer + 1].toInt() and 0xFF))
        pointer += 2
        return v.toShort()
    }

    fun u16(): Int = i16().toInt() and 0xFFFF

    fun i32(): Int {
        var v = 0
        repeat(4) { v = (v shl 8) or (rawData[pointer++].toInt() and 0xFF) }
        return v
    }

    private fun u32L(): Long = i32().toLong() and 0xFFFFFFFF

    fun i64(): Long {
        var v = 0L
        repeat(8) { v = (v shl 8) or (rawData[pointer++].toLong() and 0xFF) }
        return v
    }

    fun f32(): Float = Float.fromBits(i32())
    fun f64(): Double = Double.fromBits(i64())

    /** getting next 4 bytes without shifting the pointer */
    private fun peekU32(): Long {
        if(pointer + 4 > rawData.size) return 0L
        var v = 0
        for (i in 0 until 4) v = (v shl 8) or (rawData[pointer + i].toInt() and 0xFF)
        return v.toLong() and 0xFFFFFFFF
    }

    fun readTString(): String {
        var length = u8()
        if (length == 255) length = i32()
        if(length == 0) return ""
        val s = String(rawData, pointer, length, Characters.ISO_8859_1)
        return s
    }

    fun readCString(): String {
        val start = pointer
        while (pointer < rawData.size && rawData[pointer] != 0.toByte()) pointer++
        val s = String(rawData, start, (pointer - start), Charsets.ISO_8859_1)
        pointer++
        return s
    }

    /** === Headers processing === */

    /** Parses a ROOT object header from the binary stream
     * to extract its version, byte count, flags, and checksum */
    private fun version(allowChecksum: Boolean = false): ObjectVersion {
        val start = pointer
        val header32 = u32L()
        val rawVersion: Int
        val byteCount: Int
        if((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
            byteCount = (header32 and kByteCountMask.inv()).toInt()
            rawVersion = u16()
        } else {
            pointer = start
            byteCount = 0
            rawVersion = u16()
        }

        val memberWise = (rawVersion and kStreamedMemberWise) != 0
        val versionNumber = (rawVersion and kStreamedMemberWise.inv()).toShort()

        var checksum: Long? = null
        if (allowChecksum && versionNumber <= 0 && byteCount > 0 && pointer + 4 <= rawData.size) {
            checksum = u32L()
        }

        return ObjectVersion(versionNumber, byteCount, start, memberWise, checksum)
    }

    /** Positions the stream pointer at the end of the specified object */
    private fun seekEnd(version: ObjectVersion) {
        if(version.hasCount) pointer = version.end
    }

    /** Attempts to skip the current object if its data layout is unrecognized
     * or not required for processing. */
    private fun skipObject(): Boolean {
        val start = pointer
        val header32 = u32L()
        if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
            pointer = start + (header32 and kByteCountMask.inv()).toInt() + 4
            return true
        }
        pointer = start
        return false
    }

    /** === Classes with custom streamers === */

    /** Deserializes TObject metadata from the binary stream into the attributes map */
    fun readTObject(out: MutableMap<String, Any?>) {
        out["@objVersion"] = i16().toInt() // Reads the class version of TObject
        out["fUniqueID"] = i32().toLong() and 0xFFFFFFFF
        // Reads the system flags and explicitly sets the bit indicating the object is allocated on the heap
        val flags = (i32().toLong() and 0xFFFFFFFF) or kIsOnHeap
        out["fBits"] = flags
        // If the kIsReferenced bit is active, reads an additional 2-byte process ID (fPID) from the stream
        if ((flags.toInt() and kIsReferenced) != 0) out["fPID"] = u16()
    }

    fun readTArray(className: String): Any {
        val size = i32()
        return when(className) {
            "TArrayC" -> ByteArray(size) { i8() }
            "TArrayS" -> ShortArray(size) { i16() }
            "TArrayI" -> IntArray(size) { i32() }
            "TArrayL", "TArrayL64" -> LongArray(size) { i64() }
            "TArrayF" -> FloatArray(size) { f32() }
            "TArrayD" -> DoubleArray(size) { f64() }
            else -> error("Unknown class: $className")
        }
    }

    fun readTList(): List<Any?> {
        val version = version()
        val out = ArrayList<Any?>()
        try {
            readTObject(LinkedHashMap())
            readTString()
            val size = i32()
            repeat(size) {
                out.add(readObjectAny())
                if(version.version > 3) {
                    val nchars = u8()
                    if (nchars > 0) pointer += nchars
                }
            }
        } catch (e: Exception) {

        } finally {
            seekEnd(version)
        }
        return out
    }

    fun readTObjArray(): List<Any?> {

    }

}
