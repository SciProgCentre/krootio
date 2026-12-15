package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TObject(
    val version: Short = 0,
    val fUniqueID: UInt = 0u,
    val fBits: UInt = 0u,
    val fPID: UShort? = null
) : MetaRepr {

    override fun toMeta(): Meta = Meta {
        "version" put version.toInt()
        "fUniqueID" put fUniqueID.toLong()
        "fBits" put fBits.toLong()
        fPID?.let { "fPID" put it.toInt() }
    }
}