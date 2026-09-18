package space.kscience.krootio.parsers

import space.kscience.krootio.models.TKey
import java.nio.ByteBuffer

fun readTKey(buf: ByteBuffer): TKey {

    with(buf) {
        val nbytes = int
        val version = short
        val objlen = int
        val datime = int
        val keylen = short
        val cycle = short
        val large = version >= 1000
        val seekKey = if (large) long else int.toLong()
        val seekPdir = if (large) long else int.toLong()

        fun countedString(): Pair<Byte, String> {
            val lraw = get()
            var n = lraw.toInt() and 0xFF
            if (n == 255) n = int
            val bytes = ByteArray(n)
            get(bytes)
            return lraw to String(bytes)
        }

        val (lnameClass, className) = countedString()
        val (lnameObject, name) = countedString()
        val (lnameTitle, title) = countedString()

        return TKey(
            nbytes,
            version,
            objlen,
            datime,
            keylen,
            cycle,
            seekKey,
            seekPdir,
            lnameClass,
            className,
            lnameObject,
            name,
            lnameTitle,
            title
        )
    }

}
