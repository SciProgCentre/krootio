package space.kscience.krootio.parsers

import space.kscience.krootio.models.TKey
import space.kscience.krootio.models.TStreamerInfo
import space.kscience.krootio.utils.unzipRoot
import java.nio.ByteBuffer

/**
 * Deserializes an object data from a ByteBuffer.
 *
 * @param mappedObjectSegment The memory buffer containing the raw key and object bytes.
 * @param key The TKey header containing size metadata and the class name.
 * @param streamers A map of ROOT class schemas used for parsing.
 */
fun parseObjectData(
    mappedObjectSegment: ByteBuffer,
    key: TKey,
    streamers: Map<String, TStreamerInfo>
): Any? {

    // Strips system flags from the key length variable, leaving the lower 16 bits.
    val keylen = key.keylen.toInt() and 0xFFFF

    // Resets the buffer position to zero to read from the absolute start.
    mappedObjectSegment.position(0)

    val bytes = ByteArray(mappedObjectSegment.remaining())
    // Copies all bytes from the ByteBuffer into the local byte array.
    mappedObjectSegment.limit(bytes.size).get(bytes)

    // unzip if compressed
    val data = if (bytes.size == key.objlen) bytes else unzipRoot(bytes, key.objlen)

    return ObjectStream(data, keylen, streamers).readClass(key.className)

}