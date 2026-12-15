package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TDirectory (
    val version: Short,
    val fDatimeC: Int,
    val DatimeM: Int,
    val NbytesKeys: Int,
    val NbytesName: Int,
    val seekDir: Long,
    val seekParent: Long,
    val seekKeys: Long,
    val UUID_vers: Short,
    val UUID: ByteArray
) : MetaRepr {
    override fun toMeta(): Meta {
        return Meta {
            "version" put version
            "fDatimeC" put fDatimeC
            "DatimeM" put DatimeM
            "NbytesKeys" put NbytesKeys
            "NbytesName" put NbytesName
            "seekDir" put seekDir
            "seekParent" put seekParent
            "seekKeys" put seekKeys
            "UUID_vers" put UUID_vers
            "UUID" put UUID
        }
    }
}