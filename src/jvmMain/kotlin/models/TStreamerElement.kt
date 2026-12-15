package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TStreamerElement(
    val elementClass: String,
    val tObject: TObject,
    val fName: String,
    val fTitle: String,
    val fType: Int,
    val fSize: Int,
    val fArrayLength: Int,
    val fArrayDim: Int,
    val fMaxIndex: IntArray,
    val fTypeName: String,
    val fBaseVersion: Int = 0,
    val fCountName: String = "",
    val fCountClass: String = "",
    val fSTLtype: Int = 0,
    val fCtype: Int = 0
) : MetaRepr {

    override fun toMeta(): Meta = Meta {
        "elementClass" put elementClass
        "fName" put fName
        "fTitle" put fTitle
        "fType" put fType
        "fSize" put fSize
        "fArrayLength" put fArrayLength
        "fArrayDim" put fArrayDim
        "fTypeName" put fTypeName
        if (fBaseVersion != 0) "fBaseVersion" put fBaseVersion
        if (fCountName.isNotEmpty()) "fCountName" put fCountName
        if (fCountClass.isNotEmpty()) "fCountClass" put fCountClass
        if (fSTLtype != 0) "fSTLtype" put fSTLtype
        if (fCtype != 0) "fCtype" put fCtype
    }
}