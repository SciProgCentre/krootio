package space.kscience.krootio.tests.utils

import space.kscience.krootio.models.TObject
import space.kscience.krootio.models.TStreamerElement
import space.kscience.krootio.models.TStreamerInfo

internal val NO_TOBJECT = TObject(1, 0u, 0u, null)

internal fun el(
    name: String,
    fType: Int,
    typeName: String = "",
    elementClass: String = "TStreamerBasicType",
    stlType: Int = 0,
    ctype: Int = 0,
) = TStreamerElement(
    elementClass, NO_TOBJECT, name, "", fType, 0, 0, 0,
    IntArray(5), typeName, fSTLtype = stlType, fCtype = ctype,
)

internal fun stlEl(name: String, typeName: String, stlType: Int, ctype: Int) =
    el(name, 500, typeName, "TStreamerSTL", stlType = stlType, ctype = ctype)

internal fun info(name: String, vararg elements: TStreamerElement, classVersion: Int = 1) =
    TStreamerInfo(NO_TOBJECT, name, "", 0u, classVersion, elements.toList())

internal fun streamersOf(vararg infos: TStreamerInfo) = infos.associateBy { it.fName }
