package monkey1.models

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
) {
}