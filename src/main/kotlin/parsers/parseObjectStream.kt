package monkey1.parsers

/**
 * Parses ROOT objects from a byte buffer according to their class's
 * TStreamerInfo, or by a built-in rule for classes ROOT serializes
 * (TString, TObject, TArray*, TList, TObjArray, TClonesArray, TRef).
 * readClass is the only function meant to be called from outside this class.
 */

import monkey1.models.TStreamerInfo
import monkey1.models.TStreamerElement

/** ROOT data type layout constants for TBuffer binary serialization */
private object DataTypes {

    // Primitive data types (IDs 0-19)
    const val kBase = 0; const val kChar = 1; const val kShort = 2; const val kInt = 3; const val kLong = 4
    const val kFloat = 5; const val kCounter = 6; const val kCharStar = 7; const val kDouble = 8
    const val kDouble32 = 9; const val kLegacyChar = 10; const val kUChar = 11; const val kUShort = 12
    const val kUInt = 13; const val kULong = 14; const val kBits = 15; const val kLong64 = 16
    const val kULong64 = 17; const val kBool = 18; const val kFloat16 = 19

    // Complex C++ objects and pointers (61-71)
    const val kObject = 61; const val kAny = 62; const val kObjectp = 63; const val kObjectP = 64;
    const val kTString = 65; const val kTObject = 66; const val kTNamed = 67; const val kAnyp = 68
    const val kAnyP = 69; const val kAnyPnoVT = 70; const val kSTLp = 71

    // Standard с++ collection types and custom streamers (300-501)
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
private object ESTLTypes {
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
    private val objMap = HashMap<Long, Any?>() // Saving object name by their ID to avoid re-reading

    /** === Primitives reading === */

    private fun u8(): Int = rawData[pointer++].toInt() and 0xFF
    private fun i8(): Byte = rawData[pointer++]

    private fun i16(): Short {
        val v = ((rawData[pointer].toInt() and 0xFF shl 8) or
                (rawData[pointer + 1].toInt() and 0xFF))
        pointer += 2
        return v.toShort()
    }

    private fun u16(): Int = i16().toInt() and 0xFFFF

    private fun i32(): Int {
        var v = 0
        repeat(4) { v = (v shl 8) or (rawData[pointer++].toInt() and 0xFF) }
        return v
    }

    private fun u32L(): Long = i32().toLong() and 0xFFFFFFFF

    private fun i64(): Long {
        var v = 0L
        repeat(8) { v = (v shl 8) or (rawData[pointer++].toLong() and 0xFF) }
        return v
    }

    private fun f32(): Float = Float.fromBits(i32())
    private fun f64(): Double = Double.fromBits(i64())

    /** getting next 4 bytes without shifting the pointer */
    private fun peekU32(): Long {
        if (pointer + 4 > rawData.size) return 0L
        var v = 0
        for (i in 0 until 4) v = (v shl 8) or (rawData[pointer + i].toInt() and 0xFF)
        return v.toLong() and 0xFFFFFFFF
    }

    private fun readTString(): String {
        var length = u8()
        if (length == 255) length = i32()
        if (length == 0) return ""
        val s = String(rawData, pointer, length, Charsets.ISO_8859_1)
        return s
    }

    private fun readCString(): String {
        val start = pointer
        while (pointer < rawData.size && rawData[pointer] != 0.toByte()) pointer++
        val s = String(rawData, start, (pointer - start), Charsets.ISO_8859_1)
        pointer++
        return s
    }

    /** === Headers processing === */

    /** Parses a ROOT object header from the stream
     * to extract its version, byte count, flags, and checksum */
    private fun version(allowChecksum: Boolean = false): ObjectVersion {
        val start = pointer
        val header32 = u32L()
        val rawVersion: Int
        val byteCount: Int
        if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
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
        if (version.hasCount) pointer = version.end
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

    /** Deserializes TObject metadata from the stream into the attributes map */
    private fun readTObject(out: MutableMap<String, Any?>) {
        out["@objVersion"] = i16().toInt() // Reads the class version of TObject
        out["fUniqueID"] = i32().toLong() and 0xFFFFFFFF
        // Reads the system flags and explicitly sets the bit indicating the object is allocated on the heap
        val flags = (i32().toLong() and 0xFFFFFFFF) or kIsOnHeap
        out["fBits"] = flags
        // If the kIsReferenced bit is active, reads an additional 2-byte process ID (fPID) from the stream
        if ((flags.toInt() and kIsReferenced) != 0) out["fPID"] = u16()
    }

    private fun readTArray(className: String): Any {
        val size = i32()
        return when (className) {
            "TArrayC" -> ByteArray(size) { i8() }
            "TArrayS" -> ShortArray(size) { i16() }
            "TArrayI" -> IntArray(size) { i32() }
            "TArrayL", "TArrayL64" -> LongArray(size) { i64() }
            "TArrayF" -> FloatArray(size) { f32() }
            "TArrayD" -> DoubleArray(size) { f64() }
            else -> error("Unknown class: $className")
        }
    }

    private fun readTList(): List<Any?> {
        val version = version()
        val out = ArrayList<Any?>()
        try {
            readTObject(LinkedHashMap())
            readTString()
            val size = i32()
            repeat(size) {
                out.add(readObjectAny())
                if (version.version > 3) {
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

    private fun readTObjArray(): List<Any?> {
        val version = version()
        val out = ArrayList<Any?>()
        try {
            if (version.version > 2) readTObject(LinkedHashMap())
            if (version.version > 1) readTString()
            val size = i32()
            repeat(size) { out.add(readObjectAny()) }
        } catch (e: Exception) {

        } finally {
            seekEnd(version)
        }
        return out
    }

    private fun readTClonesArray(): Map<String, Any?> {
        val version = version()
        val out = LinkedHashMap<String, Any?>()
        out["@class"] = "TClonesArray"
        try {
            if (version.version > 2) readTObject(out)
            if (version.version > 1) out["fName"] = readTString()

            var classVersion = readTString()
            val semicolonIndex = classVersion.lastIndexOf(';')
            if (semicolonIndex > 0) {
                out["elementVersion"] = classVersion.substring(semicolonIndex + 1).toIntOrNull() ?: 0
                classVersion = classVersion.substring(0, semicolonIndex)
            }
            out["@elementClass"] = classVersion

            var size = i32()
            // Unpacks the true element count by reversing the negative sign used by ROOT as a structural flag
            if (size < 0) size = -size
            out["fLowerBound"] = i32()

            if (version.memberWise) {
                out["@memberwise"] = true
                out["items"] = emptyList<Any?>()
            } else {
                out["items"] = List(size) { readClass(classVersion) }
            }
        } catch (e: Exception) {
            out["@error"] = e.message ?: e.toString()
        } finally {
            seekEnd(version)
        }
        return out
    }

    private fun readTRef(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["@class"] = "TRef"
        readTObject(out)
        return out
    }

    private fun readTBasket(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["@class"] = "TBasket"

        // header
        out["fNbytes"] = i32()
        val keyVersion = i16().toInt() and 0xFFFF
        out["fObjlen"] = i32()
        out["fDatime"] = i32()
        out["fKeylen"] = i16().toInt() and 0xFFFF
        out["fCycle"] = i16().toInt() and 0xFFFF
        val large = keyVersion > 1000
        out["fSeekKey"] = if (large) i64() else i32().toLong()
        out["fSeekPdir"] = if (large) i64() else i32().toLong()

        /** Reads a short Pascal-style string native to TKey headers */
        fun keyString(): String {
            val size = u8()
            if (size == 0) return ""
            val s = String(rawData, pointer, size, Charsets.ISO_8859_1)
            pointer += size
            return s
        }

        out["fClassName"] = keyString()
        out["fName"] = keyString()
        out["fTitle"] = keyString()

        // tbasket fields
        out["@basketVersion"] = i16().toInt()
        out["fBufferSize"] = i32()
        out["fNevBufSize"] = i32() // Number of Events Buffer Size
        out["fNewBuf"] = i32() // Number of Events Buffer
        out["fLast"] = i32()
        out["fHeaderOnly"] = u8()

        out["@partial"] = true

        return out

    }

    /** === С++ Standard Template Library Deserialization === */

    /** Extracts element type from "std::vector<type>" */
    private fun stlElementType(typeName: String): String {
        val open = typeName.indexOf('<')
        val close = typeName.lastIndexOf('>')
        if (open < 0 || close < open) return ""
        val inner = typeName.substring(open + 1, close).trim()
        return inner.substringBefore(',').trim().removeSuffix("*").trim()
    }

    private fun readStdString(): String {
        val version = version()
        val s = readTString()
        seekEnd(version)
        return s
    }

    private fun readStlStringElement(): String {
        val peek = peekU32()
        return if ((peek and kByteCountMask) != 0L && peek != kNewClassTag) {
            val version = version()
            val str = readTString()
            seekEnd(version)
            str
        } else {
            readTString()
        }
    }

    /** Deserializes a standard C++ STL container from the stream
     * by dynamically matching its element metadata to a supported reading strategy */
    private fun readSTL(element: TStreamerElement): Any? {

        val version = version()
        val out = ArrayList<Any?>()

        try {

            if (element.fType == DataTypes.kSTLstring || element.fSTLtype == ESTLTypes.kString) {
                return readStdString()
            }

            /** TODO */
            if (version.memberWise) {
                seekEnd(version)
                return mapOf("@memberwise" to true, "@stl" to element.fSTLtype)
            }

            /** TODO */
            if (element.fSTLtype == ESTLTypes.kMap || element.fSTLtype == ESTLTypes.kMultiMap) {
                seekEnd(version)
                return mapOf("@unsupportedSTL" to "map", "@typeName" to element.fTypeName)
            }

            val ctype = element.fCtype
            val elementClass = stlElementType(element.fTypeName)

            val size = i32()

            when (ctype) {
                // Primitive data types
                in DataTypes.kChar..DataTypes.kFloat16 ->
                    repeat(size) { out.add(readBasic(ctype)) }

                // Containers of strings
                DataTypes.kSTLstring ->
                    repeat(size) { out.add(readStlStringElement()) }

                // Containers of embedded objects or raw pointers
                DataTypes.kObject, DataTypes.kAny, DataTypes.kObjectp, DataTypes.kAnyp ->
                    repeat(size) { out.add(readClass(elementClass)) }

                // Containers of polymorphic objects or virtual pointers
                DataTypes.kObjectP, DataTypes.kAnyP ->
                    repeat(size) { out.add(readObjectAny()) }

                else -> {
                    return mapOf("@unsupportedSTL" to ctype, "@typeName" to element.fTypeName)
                }
            }
        } catch (e: Exception) {
            return mapOf("@error" to (e.message ?: e.toString()))
        } finally {
            seekEnd(version)
        }
        return out
    }

    /** === Pointers === */

    /** Deserializes a ROOT object or shared pointer */
    private fun readObjectAny(): Any? {
        val localStart = pointer
        val beg = pointer.toLong() + tagOffset

        // Header field, which keep byte counts OR special tags
        // Called "bcnt" in the ROOT framework. As some other variables, we renamed it for better understanding
        val tagHeader = u32L()
        val afterTagsHeader = pointer.toLong() + tagOffset

        val tag: Long
        val byteCount: Int

        if ((tagHeader and kByteCountMask) == 0L || tagHeader == kNewClassTag) {
            tag = tagHeader
            byteCount = 0
        } else {
            byteCount = (tagHeader and kByteCountMask.inv()).toInt()
            tag = u32L()
        }

        // If the kClassMask bit is SET, the tag describes a class schema/type name.
        // If CLEAR (0), the tag represents an object instance pointer or marker.
        if ((tag and kClassMask) == 0L) {

            // Tag = 0 represents a serialized 'nullptr'.
            if (tag == 0L) return null

            // Tag = 1 represents a cyclic self-reference.
            // It means that object contains a pointer back to itself or its parent container.
            // Fetching from 'selfStack' prevents infinite loops during deserialization.
            if (tag == 1L) return selfStack.lastOrNull()

            // If tag > 1, it represents a unique runtime object identification number (Cache ID).
            // It means that the data for this object was already fully read earlier in the stream.
            // Instead of re-reading, we return the existing instance from memory.
            return objMap[tag]
        }

        val className: String? = if (tag == kNewClassTag) {
            val className = readCString()
            // Register this class name in the metadata cache map under its absolute stream memory offset key
            classMap.putIfAbsent(
                if (byteCount > 0) afterTagsHeader + kMapOffset else beg + kMapOffset, className
            )
            className
        } else {
            // kNewClassTag = 0 means the class has already been parsed before
            classMap[tag and kClassMask.inv()]
        }

        val coreRootClasses = setOf(
            "TString", "string", "std::string", "TList", "THashList",
            "TObjArray", "TClonesArray", "TBasket", "TRef", "TObject", "TObjString"
        ) + TARRAY_CLASSES

        val preRegistrable = className != null && className !in coreRootClasses

        val obj: Any? = try {
            when {
                className == null -> null
                // Processing for custom user-defined classes
                preRegistrable -> {
                    val out = LinkedHashMap<String, Any?>()

                    // Put this empty map into the global cache (objMap) using the current stream position key.
                    // This resolves cyclic references: if a nested field points back to this object,
                    // the inner reader will pull this reference from the cache instead of infinite looping.
                    objMap[beg + kMapOffset] = out

                    readByStreamer(className, out)
                }
                // For standard built-in ROOT classes
                else -> readClass(className)
            }
        } catch (e: Exception) {
            null
        }

        // If there are remaining bytes after reading all objects
        if (byteCount > 0) pointer =
            localStart + byteCount + Int.SIZE_BYTES // Int.SIZE_BYTES because 32 byteCountHeader

        objMap[beg + kMapOffset] = obj
        return obj

    }

    /**
     * Parses a single object of class [className], starting at the current
     * position in the byte array that was passed to the ObjectStream constructor.
     *
     * @param className the ROOT class name as it's written in the
     *        file, e.g. "TH1F", "TTree", "TObjArray".
     * @return depending on the class:
     *         - Map<String, Any?> - for ordinary objects: key is the field name,
     *           value is the field itself;
     *         - String — for TString and string wrappers like TObjString;
     *         - List<*> — for TList, TObjArray, TClonesArray;
     *         - FloatArray/DoubleArray/IntArray etc. — for TArray* classes;
     *         - null — if the stream held a null pointer.
     */
    fun readClass(className: String): Any? {
        return when (className) {
            "TString" -> readTString()
            "string", "std::string" -> readStdString()
            in TARRAY_CLASSES -> readTArray(className)
            "TList", "THashList" -> readTList()
            "TObjArray" -> readTObjArray()
            "TClonesArray" -> readTClonesArray()
            "TBasket" -> readTBasket()
            "TRef" -> readTRef()
            "TObject" -> LinkedHashMap<String, Any?>().also { readTObject(it) }
            "TObjString" -> readByStreamer(className)["fString"] as? String ?: ""
            else -> readByStreamer(className)
        }
    }

    private fun readByStreamer(
        className: String,
        out: MutableMap<String, Any?> = LinkedHashMap()
    ): MutableMap<String, Any?> {

        val info = streamers[className]

        if (info == null) {
            out["@unresolved"] = className
            skipObject()
            return out
        }

        val version = version(allowChecksum = true)

        selfStack.addLast(out)
        out["@class"] = className
        out["@version"] = version.version.toInt()

        if (version.memberWise) {
            out["@memberWise"] = true
        }

        if (version.isForeign) out["@checksum"] = version.checksum

        val savedDeclaredEnd = currentDeclaredEnd
        currentDeclaredEnd = if (version.hasCount) version.end else Int.MAX_VALUE

        try {
            for (element in info.fElements) readElement(element, out)
        } catch (e: Exception) {
            out["@error"] = e.message ?: e.toString()
        } finally {
            currentDeclaredEnd = savedDeclaredEnd
        }

        seekEnd(version)
        selfStack.removeLastOrNull()
        return out

    }

    private val selfStack = ArrayDeque<MutableMap<String, Any?>>()

    private var currentDeclaredEnd: Int = Int.MAX_VALUE

    /**
     * Decodes a specific class member element from the stream.
     * Maps the serialized data to the target output map based on its
     * streaming type code (fType) or structural class metadata (elementClass).
     */
    private fun readElement(
        element: TStreamerElement,
        out: MutableMap<String, Any?>
    ) {
        val elementType = element.fType

        when {
            // Evaluates and reads inherited fields belonging to parent base classes.
            element.elementClass == "TStreamerBase" -> readBase(element, out)

            // Reads scalar values for fundamental primitive data types.
            elementType in DataTypes.kChar..DataTypes.kFloat16
                -> out[element.fName] = readBasic(elementType)

            // Handles fixed-size arrays of primitive values by stripping the memory layout offset.
            elementType in (DataTypes.kOffsetL + DataTypes.kChar)..(DataTypes.kOffsetL + DataTypes.kFloat16)
                -> {
                val base = elementType - DataTypes.kOffsetL
                out[element.fName] = List(element.fArrayLength) { readBasic(base) }
            }

            // Processes variable-length arrays driven by a separate length counter attribute.
            elementType in (DataTypes.kOffsetP + DataTypes.kChar)..(DataTypes.kOffsetP + DataTypes.kFloat16) -> {
                val base = elementType - DataTypes.kOffsetP
                val flag = u8()
                val size = if (flag == 0) 0 else (out[element.fCountName] as? Number)?.toInt() ?: 0
                out[element.fName] = readCountedArray(base, size)
            }

            // Deserializes standard optimized framework-native string types.
            elementType == DataTypes.kTString -> out[element.fName] = readTString()

            // Extracts generic core object layout tracking properties.
            elementType == DataTypes.kTObject -> {
                val m = LinkedHashMap<String, Any?>()
                readTObject(m)
                out[element.fName] = m
            }

            // Processes specialized descriptive classes containing identifying metadata.
            elementType == DataTypes.kTNamed -> out[element.fName] = readByStreamer("TNamed")

            // Routes C++ standard template library containers to the multi-strategy deserializer.
            elementType == DataTypes.kSTLstring || elementType == DataTypes.kSTL || elementType == DataTypes.kSTLp ||
                    element.elementClass == "TStreamerSTL" || element.elementClass == "TStreamerSTLstring" ->
                out[element.fName] = readSTL(element)

            // Directs inline structures or clean non-virtual local object pointers to schema parser.
            elementType == DataTypes.kObject || elementType == DataTypes.kAny ||
                    elementType == DataTypes.kObjectp || elementType == DataTypes.kAnyp ->
                out[element.fName] = readClass(element.fTypeName.trimEnd('*'))

            // Delegates polymorphic references and shared cross-pointers to the tag routing system.
            elementType == DataTypes.kObjectP || elementType == DataTypes.kAnyP || elementType == DataTypes.kAnyPnoVT ->
                out[element.fName] = readObjectAny()

            // Recovery fallback that attempts to bypass unmapped or custom extension schemas.
            else -> {
                if (!skipObject()) {
                    error("поле ${element.fName} типа $elementType (${element.fTypeName}) без байт-счётчика")
                }
                out[element.fName] = "@skipped:$elementType"
            }
        }
    }

    /**
     * Deserializes properties inherited from a base parent class structure.
     */
    private fun readBase(el: TStreamerElement, out: MutableMap<String, Any?>) {
        when {
            // Processes the core identity and bitmask flags inherited from the ROOT TObject class.
            el.fName == "TObject" -> readTObject(out)

            // Decodes inherited native optimized framework string structures.
            el.fName == "TString" -> out["fString"] = readTString()

            // Routes standard flat primitive memory array layouts based on class prefix naming.
            el.fName.startsWith("TArray") -> out["fArray"] = readTArray(el.fName)

            // Handles structural complex parent class layout deserialization and fallback alignment.
            else -> {
                val info = streamers[el.fName]

                // Checks for specific legacy metadata layouts (Version 0 descriptors) that require lookahead alignment.
                if (info != null && info.fClassVersion == 0 && el.fName != "THashList") {
                    if (pointer + 4 <= rawData.size) {
                        // Performs a non-advancing 32-bit big-endian lookahead (peek) from the raw byte buffer.
                        val peek = ((rawData[pointer].toInt() and 0xFF).toLong() shl 24) or
                                ((rawData[pointer + 1].toInt() and 0xFF).toLong() shl 16) or
                                ((rawData[pointer + 2].toInt() and 0xFF).toLong() shl 8) or
                                (rawData[pointer + 3].toInt() and 0xFF).toLong()

                        // If the lookahead header matches a sized frame block, consume the version descriptor bytes.
                        if ((peek and kByteCountMask) != 0L && peek != kNewClassTag) {
                            version()
                        }
                    }
                    return
                }

                // Recursively parses the parent class data fields using its specific schematic layout.
                val sub = readByStreamer(el.fName)

                // Flattens the hierarchy by stripping metadata fields and merging properties into the primary map.
                sub.remove("@class")
                sub.remove("@version")
                out.putAll(sub)
            }
        }
    }

    /**
    * Reads a variable-length array of primitive values from the stream.
    */
    private fun readCountedArray(base: Int, size: Int): List<Any> {
        if (size <= 0) return emptyList()

        // Evaluates a legacy platform compatibility edge case for 64-bit integer tracking variables.
        if ((base == DataTypes.kLong64 || base == DataTypes.kULong64) && currentDeclaredEnd != Int.MAX_VALUE) {
            val need8 = size.toLong() * 8
            val need4 = size.toLong() * 4

            // If reading full 8-byte blocks exceeds the allocated structure boundary, but 4-byte fields
            // fit precisely, fall back to reading the data stream as 32-bit integers upcast to Long.
            if (pointer + need8 > currentDeclaredEnd && pointer + need4 <= currentDeclaredEnd) {
                return List(size) { i32().toLong() }
            }
        }

        // Sequentially extracts the array items
        return List(size) { readBasic(base) }
    }

    /**
     * Decodes a single scalar primitive value from the binary stream based on its type code.
     */
    private fun readBasic(t: Int): Any = when (t) {
        DataTypes.kChar, DataTypes.kLegacyChar -> i8()
        DataTypes.kShort -> i16()
        DataTypes.kInt, DataTypes.kCounter -> i32()
        DataTypes.kLong, DataTypes.kLong64, DataTypes.kULong, DataTypes.kULong64 -> i64()
        DataTypes.kFloat -> f32()
        DataTypes.kDouble -> f64()
        DataTypes.kDouble32 -> f32().toDouble()
        DataTypes.kCharStar -> {
            val size = i32()
            if (size <= 0) "" else String(rawData, pointer, size, Charsets.ISO_8859_1)
                .also { pointer += size }
        }
        DataTypes.kUChar -> u8()
        DataTypes.kUShort -> u16()
        DataTypes.kUInt, DataTypes.kBits -> i32().toLong() and 0xFFFFFFFFL
        DataTypes.kBool -> u8() != 0
        DataTypes.kFloat16 -> Float.fromBits(u16() shl 16)
        else -> error("неизвестный базовый тип $t")
    }

}