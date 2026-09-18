package space.kscience.krootio.parsers

import space.kscience.krootio.models.StreamerInfo
import space.kscience.krootio.models.TKey
import space.kscience.krootio.models.TList
import space.kscience.krootio.models.TObject
import space.kscience.krootio.models.TStreamerElement
import space.kscience.krootio.models.TStreamerInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import space.kscience.krootio.utils.Cursor
import space.kscience.krootio.utils.unzipRoot

fun parseStreamerInfo(
    mappedStreamerInfo: ByteBuffer
): StreamerInfo {

    mappedStreamerInfo.order(ByteOrder.BIG_ENDIAN)
    mappedStreamerInfo.position(0)

    return try {
        val tKey = readTKey(mappedStreamerInfo)
        val keylen = tKey.keylen.toInt() and 0xFFFF

        val raw = ByteArray(tKey.nbytes - keylen)
        mappedStreamerInfo.position(keylen)
        mappedStreamerInfo.get(raw)

        val data = if (raw.size == tKey.objlen) raw else unzipRoot(raw, tKey.objlen)

        val tList = RootStream(data, tagOffset = keylen).readTList()

        StreamerInfo(tKey, tList)
    } catch (e: Exception) {
        StreamerInfo(
            EMPTY_TKEY,
            TList(0, 0.toShort(), EMPTY_TOBJECT, "", 0, emptyList())
        )
    }
}

private val EMPTY_TOBJECT = TObject(0.toShort(), 0u, 0u, null)
private val EMPTY_TKEY = TKey(
    0, 0.toShort(), 0, 0, 0.toShort(), 0.toShort(),
    0L, 0L, 0.toByte(), "", 0.toByte(), "", 0.toByte(), ""
)

private const val kByteCountMask = 0x40000000L
private const val kNewClassTag = 0xFFFFFFFFL
private const val kClassMask = 0x80000000L
private const val kMapOffset = 2
private const val kIsReferenced = 0x10

private const val kIsOnHeap = 0x01000000
private const val kStreamedMemberWise = 0x4000

private class VTag(
    val version: Short,
    val byteCount: Int,
    val start: Int
) {
    val hasCount: Boolean get() = byteCount > 0
    val end: Int get() = start + byteCount + 4
}

private class RootStream(
    val data: ByteArray,
    val tagOffset: Int,
) {

    val cursor = Cursor(data)

    private val classMap = HashMap<Long, String>()
    private val objMap = HashMap<Long, Any?>()

    private val stack = ArrayDeque<String>()

    private fun recordResidual(className: String, version: VTag) {
        if (!version.hasCount) return
        val residual = cursor.pointer - version.end
        if (residual == 0) return
    }

    private fun version(): VTag {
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

        val versionNumber = (rawVersion and kStreamedMemberWise.inv()).toShort()

        return VTag(versionNumber, byteCount, start)
    }

    private fun seekEnd(version: VTag) {
        if (version.hasCount) cursor.pointer = version.end
    }

    private fun readTObject(): TObject {
        val version = cursor.i16()
        val uniqueId = cursor.u32()
        val flags = cursor.u32() or kIsOnHeap.toUInt()
        val pid = if ((flags.toInt() and kIsReferenced) != 0) cursor.u16().toUShort() else null
        return TObject(version, uniqueId, flags, pid)
    }

    private fun readTNamed(): Triple<TObject, String, String> {
        val version = version()
        val obj = readTObject()
        val name = cursor.readTString()
        val title = cursor.readTString()
        seekEnd(version)
        return Triple(obj, name, title)
    }

    private fun readObjectAny(context: String = ""): Any? {
        val localStart = cursor.pointer
        val beg = localStart.toLong() + tagOffset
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

        if ((tag and kClassMask) == 0L) {
            if (tag == 0L) return null
            return objMap[tag]
        }

        val className: String? = if (tag == kNewClassTag) {
            val name = cursor.readCString()
            classMap.putIfAbsent(
                if (byteCount > 0) afterTagsHeader + kMapOffset else beg + kMapOffset, name
            )
            name
        } else {
            classMap[tag and kClassMask.inv()]
        }

        val obj: Any? = try {
            when {
                className == null -> { skipObject(); null }
                className == "TObjArray" -> readTObjArray()
                className == "TList" || className == "THashList" -> readGenericTList()
                className == "TStreamerInfo" -> readTStreamerInfo()
                className.startsWith("TStreamer") -> readTStreamerElement(className)
                else -> { skipObject(); null }
            }
        } catch (e: Exception) {
            null
        }

        if (byteCount > 0) cursor.pointer = localStart + byteCount + 4

        objMap[beg + kMapOffset] = obj
        return obj
    }

    private fun skipObject() {
        val start = cursor.pointer
        val header32 = cursor.u32L()
        if ((header32 and kByteCountMask) != 0L && header32 != kNewClassTag) {
            cursor.pointer = start + (header32 and kByteCountMask.inv()).toInt() + 4
        } else {
            cursor.pointer = start
        }
    }

    fun readTList(): TList {
        val version = version()
        val obj = readTObject()
        val fName = cursor.readTString()
        val size = cursor.i32()

        val items = ArrayList<TStreamerInfo>(size)
        repeat(size) { index ->
            val item = try {
                readObjectAny("StreamerList[$index]")
            } catch (e: Exception) {
                null
            }
            if (item is TStreamerInfo) items.add(item)

            if (version.version > 3) {
                val nchars = cursor.u8()
                if (nchars > 0) cursor.skip(nchars)
            }
        }
        seekEnd(version)

        return TList(version.byteCount, version.version, obj, fName, size, items)
    }

    private fun readGenericTList(): List<Any?> {
        val version = version()
        readTObject()
        cursor.readTString()
        val size = cursor.i32()
        val items = ArrayList<Any?>(size)
        repeat(size) { index ->
            val item = try {
                readObjectAny("listOfRules[$index]")
            } catch (e: Exception) {
                null
            }
            items.add(item)
            if (version.version > 3) {
                val nchars = cursor.u8()
                if (nchars > 0) cursor.skip(nchars)
            }
        }
        seekEnd(version)
        return items
    }

    private fun readTObjArray(): List<TStreamerElement> {
        val version = version()
        if (version.version > 2) readTObject()
        if (version.version > 1) cursor.readTString()      // fName
        val size = cursor.i32()
        cursor.i32()                             // fLowerBound

        val out = ArrayList<TStreamerElement>(size)
        repeat(size) { index ->
            val item = try {
                readObjectAny("TObjArray[$index]")
            } catch (e: Exception) {
                null
            }
            if (item is TStreamerElement) out.add(item)
        }
        seekEnd(version)
        return out
    }

    private fun readTStreamerInfo(): TStreamerInfo {
        val version = version()
        val (obj, name, title) = readTNamed()
        stack.addLast("$name v${version.version}")
        val checksum = cursor.u32()
        val classVersion = cursor.i32()
        val elements = readObjectAny("TStreamerInfo($name).elements") as? List<*>

        recordResidual("TStreamerInfo($name)", version)
        seekEnd(version)
        stack.removeLastOrNull()

        return TStreamerInfo(
            obj, name, title, checksum, classVersion,
            elements?.filterIsInstance<TStreamerElement>() ?: emptyList()
        )
    }

    private fun readTStreamerElement(className: String): TStreamerElement {
        val outer = version()

        val inner = version()
        val (obj, name, title) = readTNamed()
        var fType = cursor.i32()
        val fSize = cursor.i32()
        val arrayLength = cursor.i32()
        val arrayDim = cursor.i32()
        val maxIndex = if (inner.version.toInt() == 1) {
            val n = cursor.i32()
            IntArray(n) { cursor.i32() }
        } else {
            IntArray(5) { cursor.i32() }
        }
        val typeName = cursor.readTString()

        // ROOT пишет bool как kUChar(11); чиним, иначе позже прочитаем не тот размер
        if (fType == 11 && (typeName == "Bool_t" || typeName == "bool")) fType = 18

        seekEnd(inner)   // хвост v3 (fXmin/fXmax/fFactor) пропускаем по счётчику

        var baseVersion = 0
        var countName = ""
        var countClass = ""
        var stlType = 0
        var ctype = 0

        when (className) {
            "TStreamerBase" -> if (outer.version > 2) baseVersion = cursor.i32()
            "TStreamerBasicPointer", "TStreamerLoop" -> {
                cursor.i32()                     // fCountVersion
                countName = cursor.readTString()
                countClass = cursor.readTString()
            }

            "TStreamerSTL" -> {
                stlType = cursor.i32()
                ctype = cursor.i32()
            }
        }

        recordResidual(className, outer)
        seekEnd(outer)

        return TStreamerElement(
            elementClass = className,
            tObject = obj,
            fName = name,
            fTitle = title,
            fType = fType,
            fSize = fSize,
            fArrayLength = arrayLength,
            fArrayDim = arrayDim,
            fMaxIndex = maxIndex,
            fTypeName = typeName,
            fBaseVersion = baseVersion,
            fCountName = countName,
            fCountClass = countClass,
            fSTLtype = stlType,
            fCtype = ctype,
        )
    }
}
