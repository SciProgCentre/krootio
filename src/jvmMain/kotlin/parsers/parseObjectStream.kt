package space.kscience.krootio.parsers

/**
 * Parses ROOT objects from a byte buffer according to their class's
 * TStreamerInfo, or by a built-in rule for classes ROOT serializes
 * (TString, TObject, TArray*, TList, TObjArray, TClonesArray, TRef).
 * readClass is the only function meant to be called from outside this class.
 */

import space.kscience.krootio.models.BasicType
import space.kscience.krootio.models.RealPacking
import space.kscience.krootio.models.TStreamerInfo
import space.kscience.krootio.models.TStreamerElement
import space.kscience.krootio.utils.Cursor

/** ROOT data type layout constants for TBuffer binary serialization */
private object DataTypes {

    // Primitive data types (IDs 0-19)
    const val kChar = 1; const val kShort = 2; const val kInt = 3; const val kLong = 4
    const val kFloat = 5; const val kCounter = 6; const val kCharStar = 7; const val kDouble = 8
    const val kDouble32 = 9; const val kLegacyChar = 10; const val kUChar = 11; const val kUShort = 12
    const val kUInt = 13; const val kULong = 14; const val kBits = 15; const val kLong64 = 16
    const val kULong64 = 17; const val kBool = 18; const val kFloat16 = 19

    // Complex C++ objects and pointers (61-71)
    const val kObject = 61; const val kAny = 62; const val kObjectp = 63; const val kObjectP = 64;
    const val kTString = 65; const val kTObject = 66; const val kTNamed = 67; const val kAnyp = 68
    const val kAnyP = 69; const val kAnyPnoVT = 70; const val kSTLp = 71

    // Standard C++ types and custom streamers (300-501)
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

private val STL_OBJECT_PREFIXES = listOf(
    "vector<", "list<", "deque<", "set<", "multiset<", "map<", "multimap<", "unordered_set<", "unordered_map<",
)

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
    private val data: ByteArray,
    private val tagOffset: Int,
    private val streamers: Map<String, TStreamerInfo>
) {

    var cursor = Cursor(data)

    private val classMap = HashMap<Long, String>() // Saving class name by their ID to avoid re-reading
    private val objMap = HashMap<Long, Any?>() // Saving object name by their ID to avoid re-reading

    /** Parses a ROOT object header from the stream
     * to extract its version, byte count, flags, and checksum */
    private fun version(allowChecksum: Boolean = false): ObjectVersion {
        val start = cursor.pointer
        val header32 = cursor.u32L()
        val rawVersion: Int
        val byteCount: Int
        if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
            byteCount = (header32 and kByteCountMask.inv()).toInt()
            rawVersion = cursor.u16()
        } else {
            cursor.pointer = start
            byteCount = 0
            rawVersion = cursor.u16()
        }

        val memberWise = (rawVersion and kStreamedMemberWise) != 0
        val versionNumber = (rawVersion and kStreamedMemberWise.inv()).toShort()

        var checksum: Long? = null
        if (allowChecksum && versionNumber <= 0 && byteCount > 0 && cursor.pointer + 4 <= data.size) {
            checksum = cursor.u32L()
        }

        return ObjectVersion(versionNumber, byteCount, start, memberWise, checksum)
    }

    /** Positions the stream pointer at the end of the specified object */
    private fun seekEnd(version: ObjectVersion) {
        if (version.hasCount) cursor.pointer = version.end
    }

    /** Attempts to skip the current object if its data layout is unrecognized
     * or not required for processing. */
    private fun skipObject(): Boolean {
        val start = cursor.pointer
        val header32 = cursor.u32L()
        if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
            cursor.pointer = start + (header32 and kByteCountMask.inv()).toInt() + 4
            return true
        }
        cursor.pointer = start
        return false
    }

    /** === Classes with custom streamers === */

    /** Deserializes TObject metadata from the stream into the attributes map */
    private fun readTObject(out: MutableMap<String, Any?>) {
        out["@objVersion"] = cursor.i16().toInt() // Reads the class version of TObject
        out["fUniqueID"] = cursor.i32().toLong() and 0xFFFFFFFF
        // Reads the system flags and explicitly sets the bit indicating the object is allocated on the heap
        val flags = (cursor.i32().toLong() and 0xFFFFFFFF) or kIsOnHeap
        out["fBits"] = flags
        // If the kIsReferenced bit is active, reads an additional 2-byte process ID (fPID) from the stream
        if ((flags.toInt() and kIsReferenced) != 0) out["fPID"] = cursor.u16()
    }

    private fun readTArray(className: String): Any {
        val size = cursor.i32()
        fun n(bytes: Int) = cursor.checkCount(size, bytes, "$className size")
        return when (className) {
            "TArrayC" -> ByteArray(n(1)) { cursor.i8() }
            "TArrayS" -> ShortArray(n(2)) { cursor.i16() }
            "TArrayI" -> IntArray(n(4)) { cursor.i32() }
            "TArrayL", "TArrayL64" -> LongArray(n(8)) { cursor.i64() }
            "TArrayF" -> FloatArray(n(4)) { cursor.f32() }
            "TArrayD" -> DoubleArray(n(8)) { cursor.f64() }
            else -> error("Unknown class: $className")
        }
    }

    private fun readTList(): List<Any?> {
        val version = version()
        val out = ArrayList<Any?>()
        try {
            readTObject(LinkedHashMap())
            cursor.readTString()
            val size = cursor.i32()
            repeat(size) {
                out.add(readObjectAny())
                if (version.version > 3) {
                    val nchars = cursor.u8()
                    if (nchars > 0) cursor.pointer += nchars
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
            if (version.version > 1) cursor.readTString()
            var size = cursor.i32()
            if (size < 0) size = -size
            // TObjArray::Streamer writes fLowerBound right after the element count. Without reading it
            // the 4 zero bytes were taken for a null first element and the last element was lost.
            cursor.i32()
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
            if (version.version > 1) out["fName"] = cursor.readTString()

            var classVersion = cursor.readTString()
            val semicolonIndex = classVersion.lastIndexOf(';')
            if (semicolonIndex > 0) {
                out["elementVersion"] = classVersion.substring(semicolonIndex + 1).toIntOrNull() ?: 0
                classVersion = classVersion.substring(0, semicolonIndex)
            }
            out["@elementClass"] = classVersion

            var size = cursor.i32()
            // Unpacks the true element count by reversing the negative sign used by ROOT as a structural flag
            if (size < 0) size = -size
            out["fLowerBound"] = cursor.i32()
            cursor.checkCount(size, 1, "TClonesArray size")

            if (version.memberWise) {
                // BypassStreamer (the default): TBufferFile::WriteClones, members column by column.
                out["@memberwise"] = true
                out["items"] = readClonesMemberwise(classVersion, size)
            } else {
                // TClonesArray::Streamer: a 1-byte "not null" flag precedes every element.
                out["items"] = List(size) { if (cursor.u8() == 0) null else readClass(classVersion) }
            }
        } catch (e: Exception) {
            out["@error"] = e
        } finally {
            seekEnd(version)
        }
        return out
    }

    /**
     * Elements of a member-wise streamed TClonesArray: for every streamer element in order,
     * that member of all [n] objects. Only TObject/TString bases and basic/TString members are supported.
     */
    private fun readClonesMemberwise(className: String, n: Int): List<Any?> {
        val info = streamers[className]
            ?: error("memberwise TClonesArray of $className: no streamer info")
        val objs = List(n) { LinkedHashMap<String, Any?>() }
        for (el in info.fElements) {
            val t = el.fType
            when {
                el.elementClass == "TStreamerBase" && el.fName == "TObject" ->
                    objs.forEach { readTObject(it) }
                el.elementClass == "TStreamerBase" ->
                    error("memberwise TClonesArray of $className: base ${el.fName} is not supported")
                t in DataTypes.kChar..DataTypes.kFloat16 && t != DataTypes.kCharStar ->
                    objs.forEach { it[el.fName] = readBasic(t, el) }
                t in (DataTypes.kOffsetL + DataTypes.kChar)..(DataTypes.kOffsetL + DataTypes.kFloat16) ->
                    objs.forEach { o -> o[el.fName] = List(el.fArrayLength) { readBasic(t - DataTypes.kOffsetL, el) } }
                t == DataTypes.kTString ->
                    objs.forEach { it[el.fName] = cursor.readTString() }
                else -> error("memberwise TClonesArray of $className: member ${el.fName} (fType=$t) is not supported")
            }
        }
        return if (className == "TObjString") objs.map { it["fString"] as? String ?: "" } else objs
    }

    private fun readTRef(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["@class"] = "TRef"
        // TRef::Streamer = TObject::Streamer (fUniqueID is the referenced object's id) + UShort_t pidf,
        // 12 bytes in total. Without pidf every following TRef in the entry is shifted by 2 bytes.
        // (With kHasUUID set a TObjString UUID is written instead of pidf; not seen in practice.)
        readTObject(out)
        out["fPID"] = cursor.u16()
        return out
    }

    private fun readTBasket(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["@class"] = "TBasket"

        // header
        out["fNbytes"] = cursor.i32()
        val keyVersion = cursor.i16().toInt() and 0xFFFF
        out["fObjlen"] = cursor.i32()
        out["fDatime"] = cursor.i32()
        out["fKeylen"] = cursor.i16().toInt() and 0xFFFF
        out["fCycle"] = cursor.i16().toInt() and 0xFFFF
        val large = keyVersion > 1000
        out["fSeekKey"] = if (large) cursor.i64() else cursor.i32().toLong()
        out["fSeekPdir"] = if (large) cursor.i64() else cursor.i32().toLong()

        /** Reads a short Pascal-style string native to TKey headers */
        fun keyString(): String {
            val size = cursor.u8()
            if (size == 0) return ""
            val s = String(data, cursor.pointer, size, Charsets.ISO_8859_1)
            cursor.pointer += size
            return s
        }

        out["fClassName"] = keyString()
        out["fName"] = keyString()
        out["fTitle"] = keyString()

        // tbasket fields
        out["@basketVersion"] = cursor.i16().toInt()
        out["fBufferSize"] = cursor.i32()
        out["fNevBufSize"] = cursor.i32() // Number of Events Buffer Size
        out["fNewBuf"] = cursor.i32() // Number of Events Buffer
        out["fLast"] = cursor.i32()
        val flag = cursor.u8()
        out["fHeaderOnly"] = flag
        out["@partial"] = true

        // A basket embedded in a TBranch (its unflushed tail, in fBaskets) carries its payload after the
        // header, as in TBasket::Streamer: [entry offsets] [displacements] [fLast bytes of buffer].
        // The buffer starts with fKeylen bytes of key header, entry offsets include fKeylen.
        if (flag == 0) return out
        if (flag >= 80) {
            out["@error"] = "TBasket flag=$flag: generated entry offsets are not supported"
            return out
        }
        val keylen = out["fKeylen"] as Int
        val nevBuf = out["fNewBuf"] as Int
        val last = out["fLast"] as Int
        if (flag % 10 != 2 && nevBuf > 0) {
            val n = cursor.i32()
            require(n in 0..(data.size - cursor.pointer) / 4) { "TBasket: entry offsets count $n at pointer ${cursor.pointer}" }
            out["@entryOffsets"] = IntArray(n) { cursor.i32() }
        }
        if (flag > 40) {
            val n = cursor.i32()
            require(n in 0..(data.size - cursor.pointer) / 4) { "TBasket: displacement count $n at pointer ${cursor.pointer}" }
            cursor.skip(n * 4)
        }
        if (flag == 1 || flag > 10) {
            val size = if ((out["@basketVersion"] as Int) > 1) last else out["fBufferSize"] as Int
            require(last in keylen..size && size <= data.size - cursor.pointer) {
                "TBasket: buffer of $size byte(s) (fLast=$last, fKeylen=$keylen) at pointer ${cursor.pointer}, data.size=${data.size}"
            }
            out["@buffer"] = data.copyOfRange(cursor.pointer + keylen, cursor.pointer + last)
            cursor.pointer += size
            out.remove("@partial")
        }
        return out

    }

    /** === C++ Standard Template Library Deserialization === */

    /** Extracts element type from "std::vector<type>" */
    private fun stlElementType(typeName: String): String {
        val open = typeName.indexOf('<')
        val close = typeName.lastIndexOf('>')
        if (open < 0 || close < open) return ""
        val inner = typeName.substring(open + 1, close).trim()
        return inner.substringBefore(',').trim().removeSuffix("*").trim()
    }

    /** Splits a template argument list on top-level commas only, ignoring commas
     * nested inside further template brackets (e.g. "int,vector<int,alloc>" -> [int, vector<int,alloc>]) */
    private fun splitTemplateArgs(inner: String): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var start = 0
        for (i in inner.indices) {
            when (inner[i]) {
                '<' -> depth++
                '>' -> depth--
                ',' -> if (depth == 0) {
                    args.add(inner.substring(start, i))
                    start = i + 1
                }
            }
        }
        args.add(inner.substring(start))
        return args.map { it.trim() }
    }

    /** Extracts the key and value type arguments from "std::map<Key,Value,...>" (or "std::multimap<...>") */
    private fun stlPairTypes(typeName: String): Pair<String, String> {
        val open = typeName.indexOf('<')
        val close = typeName.lastIndexOf('>')
        if (open < 0 || close < open) return "" to ""
        val args = splitTemplateArgs(typeName.substring(open + 1, close))
        val key = args.getOrElse(0) { "" }.removeSuffix("*").trim()
        val value = args.getOrElse(1) { "" }.removeSuffix("*").trim()
        return key to value
    }

    private fun readSTLScalar(rawType: String): Any? {
        val isPointer = rawType.trimEnd().endsWith("*")
        val t = rawType.trim().removeSuffix("*").trim()
        if (t == "string" || t == "std::string") return readStlStringElement()
        // Elements of STL collections carry no range: Double32_t is a float, Float16_t 12-bit truncated.
        BasicType.ofCppName(t)?.let { return it.read(cursor) }
        return if (isPointer) readObjectAny() else readClass(t)
    }

    private fun isStlTypeName(typeName: String): Boolean {
        val bare = typeName.trim().removePrefix("std::")
        return STL_OBJECT_PREFIXES.any { bare.startsWith(it) }
    }

    /**
     * An STL container streamed as a whole object (top-level branch, container element, map value...).
     *
     * Object-wise:  [bcnt+version] i32 n, then n elements (map: key, value, key, value...).
     * Member-wise (version has 0x4000), verified on uproot-issue367b.root:
     *   [bcnt+version|0x4000] i16 classVersion [u32 checksum if classVersion == 0] i32 n
     *   then for a map: [bcnt+version] n keys, [bcnt+version] n values; nested values carry no headers.
     */
    private fun readStlObject(typeName: String): Any? {
        val start = cursor.pointer
        val peek = cursor.peekU32()
        val v = if ((peek and kByteCountMask) != 0L && peek != kNewClassTag) version()
        else ObjectVersion(version = 0, byteCount = 0, start = start)
        try {
            if (v.memberWise) {
                val clVersion = cursor.i16().toInt()
                if (clVersion == 0) cursor.u32L()
            }
            val n = cursor.i32()
            require(n in 0..(data.size - cursor.pointer)) {
                "$typeName: declared size $n exceeds remaining buffer at pointer ${cursor.pointer}"
            }
            val bare = typeName.trim().removePrefix("std::")
            val isMap = bare.startsWith("map<") || bare.startsWith("multimap<") || bare.startsWith("unordered_map<")
            if (isMap) {
                val (keyType, valueType) = stlPairTypes(typeName)
                if (v.memberWise) {
                    val keys = readStlBlock(keyType, n)
                    val values = readStlBlock(valueType, n)
                    return List(n) { linkedMapOf("key" to keys[it], "value" to values[it]) }
                }
                return List(n) { linkedMapOf("key" to readStlValue(keyType, true), "value" to readStlValue(valueType, true)) }
            }
            val open = typeName.indexOf('<')
            val close = typeName.lastIndexOf('>')
            val elemType = splitTemplateArgs(typeName.substring(open + 1, close)).first()
            if (v.memberWise) {
                val plain = elemType.trim().removeSuffix("*").trim()
                if (isStlTypeName(plain) || plain.removePrefix("std::") == "string" || plain == "TString" || BasicType.ofCppName(plain) != null)
                    return List(n) { readStlValue(elemType, false) }
                cursor.pointer -= 4           // readMemberwiseVector reads the size itself
                return readMemberwiseVector(elemType.trimEnd('*').trim())
            }
            return List(n) { readStlValue(elemType, true) }
        } finally {
            seekEnd(v)
        }
    }

    /** n values of [type] preceded by one bcnt+version header (a member-wise column). */
    private fun readStlBlock(type: String, n: Int): List<Any?> {
        val peek = cursor.peekU32()
        val v = if ((peek and kByteCountMask) != 0L && peek != kNewClassTag) version() else null
        try {
            return List(n) { readStlValue(type, false) }
        } finally {
            if (v != null) seekEnd(v)
        }
    }

    /** One value of [type]; [allowHeader] lets strings and nested containers carry their own bcnt+version. */
    private fun readStlValue(type: String, allowHeader: Boolean): Any? {
        val t = type.trim()
        val bare = t.removePrefix("std::")
        return when {
            bare == "string" -> if (allowHeader) readStlStringElement() else cursor.readTString()
            t == "TString" -> cursor.readTString()
            isStlTypeName(t) && allowHeader -> readStlObject(t)
            isStlTypeName(t) -> {
                // nested container inside a member-wise column: bare i32 size + elements
                if (bare.startsWith("map<") || bare.startsWith("multimap<") || bare.startsWith("unordered_map<")) {
                    val (k, v) = stlPairTypes(t)
                    val m = cursor.checkCount(cursor.i32(), 1, "$t size")
                    List(m) { linkedMapOf("key" to readStlValue(k, false), "value" to readStlValue(v, false)) }
                } else {
                    val elem = splitTemplateArgs(t.substring(t.indexOf('<') + 1, t.lastIndexOf('>'))).first()
                    val m = cursor.i32()
                    require(m in 0..(data.size - cursor.pointer)) { "$t: nested size $m at pointer ${cursor.pointer}" }
                    List(m) { readStlValue(elem, false) }
                }
            }
            else -> readSTLScalar(t)
        }
    }

    private fun readStdString(): String {
        val version = version()
        val s = cursor.readTString()
        seekEnd(version)
        return s
    }

    private fun readStlStringElement(): String {
        val peek = cursor.peekU32()
        return if ((peek and kByteCountMask) != 0L && peek != kNewClassTag) {
            val version = version()
            val str = cursor.readTString()
            seekEnd(version)
            str
        } else {
            cursor.readTString()
        }
    }

    private fun readMemberwiseVector(className: String): Any {
        val info = streamers[className] ?: return mapOf("@memberwise" to true, "@unresolved" to className)

        val size = cursor.i32()
        val remaining = data.size - cursor.pointer
        require(size in 0..remaining) {
            "memberwise vector<$className>: declared size $size exceeds remaining buffer $remaining byte(s) at pointer ${cursor.pointer}"
        }

        // Columns go in streamer order, bases included. A TObject base is its own column:
        // for every object Version(2) + fUniqueID(4) + fBits(4) [+ fPID(2) if kIsReferenced].
        // Skipping it (as before) shifted every following column by 10 bytes per object.
        val elements = info.fElements
        val supported = elements.isNotEmpty() && elements.all {
            if (it.elementClass == "TStreamerBase") it.fName == "TObject"
            else it.fType in DataTypes.kChar..DataTypes.kFloat16
        }
        if (!supported) {
            return mapOf("@memberwise" to true, "@unsupportedFields" to className, "@size" to size)
        }

        val results = List(size) { LinkedHashMap<String, Any?>() }
        for (el in elements) {
            if (el.elementClass == "TStreamerBase") {
                for (i in 0 until size) readTObject(results[i])
            } else {
                for (i in 0 until size) results[i][el.fName] = readBasic(el.fType, el)
            }
        }
        return results
    }

    /** Deserializes a standard C++ STL container from the stream
     * by dynamically matching its element metadata to a supported reading strategy */
    private fun readSTL(element: TStreamerElement): Any? {

        val peekStart = cursor.pointer
        val peekHeader = cursor.u32L()
        cursor.pointer = peekStart
        val hasVersionHeader = (peekHeader and kByteCountMask) != 0L && peekHeader != kNewClassTag

        val version = if (hasVersionHeader) {
            version()
        } else {
            ObjectVersion(version = 0, byteCount = 0, start = peekStart, memberWise = false)
        }
        val out = ArrayList<Any?>()

        try {

            if (element.fType == DataTypes.kSTLstring || element.fSTLtype == ESTLTypes.kString) {
                return readStdString()
            }

            if (version.memberWise) {
                val ctype = element.fCtype
                val elementsAreObjects = ctype == DataTypes.kObject || ctype == DataTypes.kAny ||
                        ctype == DataTypes.kObjectp || ctype == DataTypes.kAnyp
                return if (elementsAreObjects) {
                    version()
                    readMemberwiseVector(stlElementType(element.fTypeName))
                } else {
                    mapOf("@memberwise" to true, "@stl" to element.fSTLtype)
                }
            }

            if (element.fSTLtype == ESTLTypes.kMap || element.fSTLtype == ESTLTypes.kMultiMap) {
                val (keyType, valueType) = stlPairTypes(element.fTypeName)
                val size = cursor.i32()
                val remaining = data.size - cursor.pointer
                require(size in 0..remaining) {
                    "map<$keyType,$valueType>: declared size $size exceeds remaining buffer $remaining byte(s) at pointer ${cursor.pointer}"
                }
                val pairs = ArrayList<Map<String, Any?>>(size)
                repeat(size) {
                    val key = readSTLScalar(keyType)
                    val value = readSTLScalar(valueType)
                    pairs.add(linkedMapOf("key" to key, "value" to value))
                }
                return pairs
            }

            val ctype = element.fCtype
            val elementClass = stlElementType(element.fTypeName)

            val size = cursor.i32()
            val remaining = data.size - cursor.pointer
            require(size in 0..remaining) {
                "vector<$elementClass>: declared size $size exceeds remaining buffer $remaining byte(s) at pointer ${cursor.pointer}"
            }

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
            return mapOf("@error" to e)
        } finally {
            seekEnd(version)
        }
        return out
    }

    fun readSTLInClones(fTypeName: String, n: Int): List<Any?> {
        val v = version()
        val open = fTypeName.indexOf('<')
        val close = fTypeName.lastIndexOf('>')
        val elemRaw = if (open in 0 until close) splitTemplateArgs(fTypeName.substring(open + 1, close)).first().trim() else ""
        val elemType = stlElementType(fTypeName)
        val out = ArrayList<Any?>(n)
        try {
            if (v.memberWise) {
                val clVersion = cursor.i16().toInt()
                if (clVersion == 0) cursor.u32L() // checksum
                for (k in 0 until n) {
                    val r = readMemberwiseVector(elemType)
                    out.add(r)
                    if (r is Map<*, *>) { // unsupported layout: columns not consumed, stop and rely on seekEnd
                        while (out.size < n) out.add(r)
                        break
                    }
                }
            } else {
                for (k in 0 until n) {
                    val size = cursor.i32()
                    require(size in 0..(data.size - cursor.pointer)) {
                        "$fTypeName in clones: element $k declares size $size at pointer ${cursor.pointer}"
                    }
                    out.add(List(size) { readSTLScalar(elemRaw) })
                }
            }
        } finally {
            if (v.hasCount && cursor.pointer != v.end) {
                System.err.println(
                    "[readSTLInClones] MISMATCH $fTypeName n=$n memberWise=${v.memberWise} " +
                            "start=${v.start} cursor=${cursor.pointer} end=${v.end}"
                )
            }
            seekEnd(v)
        }
        return out
    }

    /** === Pointers === */

    fun readEntryObject(className: String): Any? {
        val start = cursor.pointer
        val h = cursor.peekU32()
        // A null pointer element is written as a bare 4-byte 0 tag (no bytecount, no version).
        if (h == 0L && start + 4 <= data.size) {
            cursor.pointer = start + 4
            return null
        }
        val tagged = when {
            h == kNewClassTag || (h and kClassMask) != 0L -> true
            (h and kByteCountMask) != 0L && start + 8 <= data.size -> {
                cursor.pointer = start + 4
                val next = cursor.peekU32()
                cursor.pointer = start
                next == kNewClassTag || (next and kClassMask) != 0L
            }
            else -> false
        }
        return if (tagged) readObjectAny(rethrow = true) else readClass(className)
    }

    /** Resolves a class back-reference by reading the kNewClassTag + name at the referenced position. */
    private fun resolveClassTagFromBuffer(key: Long): String? {
        val p = (key - kMapOffset - tagOffset).toInt()
        if (p < 0 || p + 5 > data.size) return null
        val saved = cursor.pointer
        return try {
            cursor.pointer = p
            if (cursor.u32L() != kNewClassTag) null
            else cursor.readCString().also { classMap[key] = it }
        } finally {
            cursor.pointer = saved
        }
    }

    private fun readObjectAny(rethrow: Boolean = false): Any? {
        val localStart = cursor.pointer
        val beg = cursor.pointer.toLong() + tagOffset

        // Header field, which keep byte counts OR special tags
        // Called "bcnt" in the ROOT framework. As some other variables, we renamed it for better understanding
        val tagHeader = cursor.u32L()
        val afterTagsHeader = cursor.pointer.toLong() + tagOffset

        val tag: Long
        val byteCount: Int

        if ((tagHeader and kByteCountMask) == 0L || tagHeader == kNewClassTag) {
            tag = tagHeader
            byteCount = 0
        } else {
            byteCount = (tagHeader and kByteCountMask.inv()).toInt()
            tag = cursor.u32L()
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
            val className = cursor.readCString()
            // Register this class name in the metadata cache map under its absolute stream memory offset key
            classMap.putIfAbsent(
                if (byteCount > 0) afterTagsHeader + kMapOffset else beg + kMapOffset, className
            )
            className
        } else {
            // kNewClassTag = 0 means the class has already been parsed before
            val key = tag and kClassMask.inv()
            classMap[key] ?: resolveClassTagFromBuffer(key)
            ?: if (rethrow) error("unresolved class reference 0x${tag.toString(16)} at pointer=$localStart") else null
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
            if (rethrow) throw e
            null
        }

        // If there are remaining bytes after reading all objects
        if (byteCount > 0) cursor.pointer =
            localStart + byteCount + Int.SIZE_BYTES // Int.SIZE_BYTES because 32 byteCountHeader

        objMap[beg + kMapOffset] = obj
        return obj

    }

    /**
     * Parses a single object of class [className].
     *
     * @param className as it's written in the file, e.g. "TH1F", "TTree", "TObjArray".
     * @return depending on the class:
     *         - Map<String, Any?> for ordinary objects: key is the field name,
     *           value is the field itself;
     *         - String for TString and string wrappers like TObjString;
     *         - List<*> for TList, TObjArray, TClonesArray;
     *         - FloatArray/DoubleArray/IntArray etc. for TArray* classes;
     *         - null if the stream held a null pointer.
     */
    fun readClass(className: String): Any? {
        return when (className) {
            "TString" -> cursor.readTString()
            "string", "std::string" -> readStdString()
            in TARRAY_CLASSES -> readTArray(className)
            "TList", "THashList" -> readTList()
            "TObjArray" -> readTObjArray()
            "TClonesArray" -> readTClonesArray()
            "TBasket" -> readTBasket()
            "TRef" -> readTRef()
            "TObject" -> LinkedHashMap<String, Any?>().also { readTObject(it) }
            "TObjString" -> readByStreamer(className)["fString"] as? String ?: ""
            else -> if (isStlTypeName(className)) readStlObject(className) else readByStreamer(className)
        }
    }

    private fun readByStreamer(
        className: String,
        out: MutableMap<String, Any?> = LinkedHashMap()
    ): MutableMap<String, Any?> {

        val info = streamers[className]

        if (info == null) {
            // no recursive scanning: a nested unresolved class is just skipped
            if (scanDepth > 0) {
                out["@unresolved"] = className
                skipObject()
                return out
            }
            return readUnresolvedByScan(className, out)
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
            out["@error"] = e
        } finally {
            currentDeclaredEnd = savedDeclaredEnd
        }

        seekEnd(version)
        selfStack.removeLastOrNull()
        return out

    }

    /**
     * Fallback for classes that have no TStreamerInfo in the file (e.g. classes with a hand-written Streamer).
     * Scans the object bytes for embedded objects, written as "FF FF FF FF <ClassName>\0", whose classes
     * are known from [streamers], and reads each of them via [readObjectAny].
     * Found objects are stored as "@embedded0", "@embedded1", ...; wrapper's own fields are not decoded.
     */
    private var scanDepth = 0

    private fun u32At(p: Int): Long =
        ((data[p].toLong() and 0xFF) shl 24) or ((data[p + 1].toLong() and 0xFF) shl 16) or
                ((data[p + 2].toLong() and 0xFF) shl 8) or (data[p + 3].toLong() and 0xFF)

    private fun readUnresolvedByScan(className: String, out: MutableMap<String, Any?>): MutableMap<String, Any?> {
        out["@class"] = className
        out["@unresolved"] = className
        val start = cursor.pointer

        if (start + 4 > data.size) return out
        val header32 = u32At(start)
        val end = if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag)
            minOf(data.size, start + (header32 and kByteCountMask.inv()).toInt() + 4)
        else data.size
        var i = start + 4
        var n = 0
        while (i < end - 5) {
            if (data[i] == (-1).toByte() && data[i + 1] == (-1).toByte() &&
                data[i + 2] == (-1).toByte() && data[i + 3] == (-1).toByte()
            ) {
                var j = i + 4
                while (j < end && data[j] != 0.toByte()) j++
                val name = String(data, i + 4, j - (i + 4), Charsets.US_ASCII)
                if (i - 4 >= start && name in streamers && name.all { it.isLetterOrDigit() || it in "_:<>" }) {
                    val hdr = u32At(i - 4)
                    val count = (hdr and kByteCountMask.inv()).toInt()
                    val objEnd = i + count // (i - 4) + 4 + count

                    if ((hdr and kByteCountMask) != 0L && count > 0 && objEnd <= end) {
                        cursor.pointer = i - 4
                        scanDepth++
                        val obj = try {
                            runCatching { readObjectAny(rethrow = true) }.getOrNull()
                        } finally {
                            scanDepth--
                        }

                        if (obj != null && (obj as? Map<*, *>)?.containsKey("@error") != true && cursor.pointer == objEnd) {
                            out["@embedded$n"] = obj
                            n++
                            i = objEnd
                            continue
                        }
                    }
                }
            }
            i++
        }
        cursor.pointer = end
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
                -> out[element.fName] = readBasic(elementType, element)

            // Handles fixed-size arrays of primitive values by stripping the memory layout offset.
            elementType in (DataTypes.kOffsetL + DataTypes.kChar)..(DataTypes.kOffsetL + DataTypes.kFloat16)
                -> {
                val base = elementType - DataTypes.kOffsetL
                out[element.fName] = List(element.fArrayLength) { readBasic(base, element) }
            }

            // Processes variable-length arrays driven by a separate length counter attribute.
            elementType in (DataTypes.kOffsetP + DataTypes.kChar)..(DataTypes.kOffsetP + DataTypes.kFloat16) -> {
                val base = elementType - DataTypes.kOffsetP
                val flag = cursor.u8()
                val size = if (flag == 0) 0 else (out[element.fCountName] as? Number)?.toInt() ?: 0
                out[element.fName] = readCountedArray(base, size, element)
            }

            // Deserializes standard optimized framework-native string types.
            elementType == DataTypes.kTString -> out[element.fName] = cursor.readTString()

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
            el.fName == "TString" -> out["fString"] = cursor.readTString()

            // Routes standard flat primitive memory array layouts based on class prefix naming.
            el.fName.startsWith("TArray") -> out["fArray"] = readTArray(el.fName)

            // Handles structural complex parent class layout deserialization and fallback alignment.
            else -> {
                val info = streamers[el.fName]

                // Checks for specific legacy metadata layouts (Version 0 descriptors) that require lookahead alignment.
                if (info != null && info.fClassVersion == 0 && el.fName != "THashList") {
                    if (cursor.pointer + 4 <= data.size) {
                        // Performs a non-advancing 32-bit big-endian lookahead (peek) from the raw byte buffer.
                        val peek = ((data[cursor.pointer].toInt() and 0xFF).toLong() shl 24) or
                                ((data[cursor.pointer + 1].toInt() and 0xFF).toLong() shl 16) or
                                ((data[cursor.pointer + 2].toInt() and 0xFF).toLong() shl 8) or
                                (data[cursor.pointer + 3].toInt() and 0xFF).toLong()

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
    private fun readCountedArray(base: Int, size: Int, element: TStreamerElement): List<Any> {
        if (size <= 0) return emptyList()
        cursor.checkCount(size, 1, "${element.fName} counted array size")

        // Evaluates a legacy platform compatibility edge case for 64-bit integer tracking variables.
        if ((base == DataTypes.kLong64 || base == DataTypes.kULong64) && currentDeclaredEnd != Int.MAX_VALUE) {
            val need8 = size.toLong() * 8
            val need4 = size.toLong() * 4

            // If reading full 8-byte blocks exceeds the allocated structure boundary, but 4-byte fields
            // fit precisely, fall back to reading the data stream as 32-bit integers upcast to Long.
            if (cursor.pointer + need8 > currentDeclaredEnd && cursor.pointer + need4 <= currentDeclaredEnd) {
                return List(size) { cursor.i32().toLong() }
            }
        }

        // Sequentially extracts the array items
        return List(size) { readBasic(base, element) }
    }

    /**
     * Decodes a single basic value of type code [t] (1..19). [element] supplies the title range
     * of Double32_t / Float16_t members; everything else about sizes and decoding is in [BasicType].
     */
    private fun readBasic(t: Int, element: TStreamerElement? = null): Any {
        if (t == DataTypes.kCharStar) {
            val size = cursor.i32()
            return if (size <= 0) "" else String(data, cursor.pointer, size, Charsets.ISO_8859_1)
                .also { cursor.pointer += size }
        }
        val type = BasicType.ofCode(t) ?: error("unresolved base type $t")
        return type.read(cursor, RealPacking.of(type, element?.fTitle))
    }

}
