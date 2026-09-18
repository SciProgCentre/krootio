package space.kscience.krootio.utils

import com.github.luben.zstd.Zstd
import net.jpountz.lz4.LZ4Factory
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.util.zip.Inflater

object RootCompression {

    private const val HEADER = 9 // Size of the compression block header in bytes
    private const val LZ4_CHECKSUM = 8 // Extra checksum offset for LZ4 blocks

    /** In the ROOT header, the size is stored in 3 bytes instead of the usual 4.
     * This function combines these bytes into an Int. */
    private fun le24(buffer: ByteArray, offset: Int): Int =
        (buffer[offset].toInt() and 0xFF) or
                ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
                ((buffer[offset + 2].toInt() and 0xFF) shl 16)

    /**
     * Decompresses a byte array containing sequentially packed blocks.
     * provides following compressions: ZL (Zlib), CS (Deflate), L4 (LZ4), XZ (XZ), ZS (Zstd)
     */
    fun decompress(src: ByteArray, objLen: Int): ByteArray {
        val out = ByteArray(objLen)
        var sourcePointer = 0
        var outputPointer = 0
        while (outputPointer < objLen && sourcePointer + HEADER <= src.size) {
            // tag contains the name of the compression algorithm e.g: ZL, CS, etc
            val tag = "${(src[sourcePointer].toInt() and 0xFF).toChar()}" + "${(src[sourcePointer + 1].toInt() and 0xFF).toChar()}"

            val compressedSize = le24(src,sourcePointer + 3)
            val uncompressedSize = le24(src, sourcePointer + 6)

            val dataStart = sourcePointer + HEADER

            // Check if the source buffer has enough bytes left for the compressed block data
            require (dataStart + compressedSize <= src.size) {
                "decompression error: the block on the position ${sourcePointer} requires $compressedSize bytes, but only ${src.size - dataStart} left"
            }
            // Check if the source buffer has enough bytes left for the uncompressed block data
            require (outputPointer + uncompressedSize <= objLen) {
                "decompression error: the block on the position ${sourcePointer} have uncompressed size of ${uncompressedSize}, but only ${objLen - outputPointer} exists"
            }

            when(tag) {
                "ZL" -> inflate(src, dataStart, compressedSize, out,
                    outputPointer, uncompressedSize, rawDeflateFlag = false)
                "CS" -> inflate(src, dataStart, compressedSize, out,
                    outputPointer, uncompressedSize, rawDeflateFlag = true)
                "L4" -> lz4(src, dataStart, compressedSize, out,
                    outputPointer, uncompressedSize)
                "XZ" -> xz(src, dataStart, compressedSize, out,
                    outputPointer, uncompressedSize)
                "ZS" -> zstd(src, dataStart, compressedSize, out,
                    outputPointer, uncompressedSize)
                else -> error("unresolved compression algorithm: $tag")
            }

            sourcePointer += HEADER + compressedSize
            outputPointer += uncompressedSize

        }

        check(outputPointer == objLen) { "decompressed $outputPointer bytes from $objLen" }
        return out
    }

    // Decompression using deflate for ZL (rawDeflateFlag = true) or CS
    private fun inflate(
        src: ByteArray, srcOffset: Int, srcLen: Int, dst: ByteArray,
        dstOffset: Int, dstLen: Int, rawDeflateFlag: Boolean
    ) {
        val inflater = Inflater(rawDeflateFlag)
        try {
            inflater.setInput(src, srcOffset, srcLen)
            var writtenBytes = 0
            while (writtenBytes < dstLen && !inflater.finished()) {
                val n = inflater.inflate(dst, dstOffset + writtenBytes, dstLen - writtenBytes)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            }
        } catch (t: Throwable) {
            System.err.println("inflate error: $t at $srcOffset")
        } finally {
            inflater.end()
        }
    }

    private fun lz4(
        src: ByteArray, srcOffset: Int, srcLen: Int,
        dst: ByteArray, dstOffset: Int, dstLen: Int
    ) {
        require(srcLen > LZ4_CHECKSUM) { "the LZ4 block on $srcOffset is shorter than LZ4_CHECKSUM" }
        LZ4Factory.fastestInstance().fastDecompressor().decompress(
            src, srcOffset + LZ4_CHECKSUM,
            dst, dstOffset, dstLen
        )
    }

    private fun xz(
        src: ByteArray, srcOffset: Int, srcLen: Int,
        dst: ByteArray, dstOffset: Int, dstLen: Int
    ) {
        XZInputStream(ByteArrayInputStream(src, srcOffset, srcLen)).use { stream ->
            var writtenBytes = 0
            while (writtenBytes < dstLen) {
                val n = stream.read(dst, dstOffset + writtenBytes, dstLen - writtenBytes)
                if (n == 0) break
                writtenBytes += n
            }
        }
    }

    private fun zstd(
        src: ByteArray, srcOffset: Int, srcLen: Int,
        dst: ByteArray, dstOffset: Int, dstLen: Int
    ) = Zstd.decompressByteArray(dst, dstOffset, dstLen, src, srcOffset, srcLen)

}

fun unzipRoot(src: ByteArray, objLen: Int): ByteArray = RootCompression.decompress(src, objLen)
