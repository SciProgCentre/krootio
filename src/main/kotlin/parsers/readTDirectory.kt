package monkey1.parsers

import monkey1.models.TDirectory
import monkey1.models.TKey
import java.nio.ByteBuffer

fun readTDirectory(mappedTDirectory: ByteBuffer): TDirectory {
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

fun readKeysList(mappedKeysRecord: ByteBuffer): List<TKey> {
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
