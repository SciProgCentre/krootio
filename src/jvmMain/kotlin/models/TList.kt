package space.kscience.krootio.models

import space.kscience.krootio.utils.safeName
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TList(
    val bytesCount: Int,
    val version: Short,
    val tObject: TObject,
    val fName: String,
    val nObjects: Int,
    val objects: List<TStreamerInfo>,
) : MetaRepr {

    override fun toMeta(): Meta = Meta {
        "bytesCount" put bytesCount
        "version" put version.toInt()
        "TObject" put tObject.toMeta()
        "fName" put fName
        "nObjects" put nObjects
        "objects" put Meta {
            objects.forEach { info ->
                safeName(info.fName) put info.toMeta()
            }
        }
    }
}