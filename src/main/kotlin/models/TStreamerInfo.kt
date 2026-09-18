package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TStreamerInfo(
    val tObject: TObject,
    val fName: String,
    val fTitle: String,
    val fChecksum: UInt,
    val fClassVersion: Int,
    val fElements: List<TStreamerElement>
) : MetaRepr {
    override fun toMeta(): Meta = Meta {
        "fName" put fName
        "fTitle" put fTitle
        "fChecksum" put fChecksum.toLong()
        "fClassVersion" put fClassVersion
        "fElements" put Meta {
            fElements.forEachIndexed { i, el -> "e$i" put el.toMeta() }
        }
    }
}