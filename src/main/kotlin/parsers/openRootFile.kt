package monkey1.parsers

import monkey1.models.DataSegment
import monkey1.models.RootFileKt
import monkey1.models.ObjectsList
import monkey1.models.TKey
import monkey1.models.TStreamerInfo
import space.kscience.dataforge.meta.Meta
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun parseFileSegments(
    read: (Long, Int) -> ByteBuffer
): RootFileKt {

    val header = readHeader(read(0, 100))

    val tDirectory = readTDirectory(read(header.begin + header.NBytesName.toLong(), 80))

    val keysList = readKeysList(read(tDirectory.seekKeys, tDirectory.NbytesKeys))

    val streamerInfo = parseStreamerInfo(read(header.SeekInfo, header.NBytesInfo))

    val streamers: Map<String, TStreamerInfo> = streamerInfo.tList.objects.associateBy { it.fName }

    /** Parsing file's TDirectory data. */
    fun parseTDirectoryContent(
        tKeys: List<TKey>
    ): MutableMap<TKey, Any?> {
        return tKeys.associateWithTo(LinkedHashMap()) { tKey ->
            try {
                // If the current object is a directory, we descend recursively.
                if (tKey.className.startsWith("TDirectory")) {
                    val dataStart = tKey.seekKey + tKey.keylen.toInt()
                    val subDirKey = readTDirectory(read(dataStart, 80))
                    val subKeys = readKeysList(read(subDirKey.seekKeys, subDirKey.NbytesKeys))
                    mapOf(
                        "@class" to tKey.className,
                        "@directory" to true,
                        "items" to parseTDirectoryContent(subKeys).mapKeys { (k, _) -> k.name },
                    )
                } else {
                    // If an object, we use parsingObjectData.
                    val dataStart = tKey.seekKey + tKey.keylen.toInt()
                    val dataLength = tKey.nbytes - tKey.keylen.toInt()
                    parseObjectData(read(dataStart, dataLength), tKey, streamers)
                }
            } catch (e: Exception) {
                mapOf("@class" to tKey.className, "@error" to (e.message ?: e.toString()))
            }
        }
    }

    val tDirectoryObjects = ObjectsList(parseTDirectoryContent(keysList))

    return RootFileKt(
        header,
        DataSegment(tDirectory, tDirectoryObjects, keysList),
        streamerInfo
    )

}

/**
 * The function reads the ROOT file metadata and collect it in RootFileMetadata class.
 * The most important segments for data reading is StreamerInfo and TDirectory.
 * */
fun openRootFile(filepath: String): Meta {
    RandomAccessFile(filepath, "r").use { file ->
        val reader: (Long, Int) -> ByteBuffer = { offset, length ->
            val b = ByteArray(length)
            file.seek(offset)
            file.readFully(b)
            ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN)
        }
        return rootKtToMeta(parseFileSegments(reader))
    }
}