package space.kscience.krootio.parsers

import space.kscience.krootio.models.DataSegment
import space.kscience.krootio.models.FileHeader
import space.kscience.krootio.models.KtRootFile
import space.kscience.krootio.models.ObjectsList
import space.kscience.krootio.models.TDirectory
import space.kscience.krootio.models.TKey
import space.kscience.krootio.models.TStreamerInfo
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun readHeader(mappedHeader: ByteBuffer): FileHeader {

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

private fun readTDirectory(mappedTDirectory: ByteBuffer): TDirectory {
    with(mappedTDirectory) {
        val version = short
        val large = version >= 1_000
        val fDatimeC = int
        val DatimeM = int
        val NbytesKeys = int
        val NbytesName = int
        val seekDir = when { large -> long else -> int.toLong()}
        val seekParent = when { large -> long else -> int.toLong()}
        val seekKeys = when { large -> long else -> int.toLong()}
        val UUID_vers = short
        val UUID = ByteArray(16)
        get(UUID)

        return TDirectory(
            version,
            fDatimeC,
            DatimeM,
            NbytesKeys,
            NbytesName,
            seekDir,
            seekParent,
            seekKeys,
            UUID_vers,
            UUID
        )
    }
}

private fun readKeysList(mappedKeysRecord: ByteBuffer): List<TKey> {
    return try {
        with(mappedKeysRecord) {
            readTKey(this)
            val nkeys = int
            List(nkeys) { readTKey(this) }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun parseFileSegments(
    read: (Long, Int) -> ByteBuffer
): KtRootFile {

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

    return KtRootFile(
        header,
        DataSegment(tDirectory, tDirectoryObjects, keysList),
        streamerInfo
    )

}

/**
 * Reads the ROOT file metadata and collect it in RootFileMetadata class.
 * The most important segments for data reading is StreamerInfo and TDirectory.
 * */
fun getKtRootFile(filepath: String): KtRootFile {
    RandomAccessFile(filepath, "r").use { file ->
        val reader: (Long, Int) -> ByteBuffer = { offset, length ->
            val b = ByteArray(length)
            file.seek(offset)
            file.readFully(b)
            ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN)
        }
        return parseFileSegments(reader)
    }
}