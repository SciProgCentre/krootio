package monkey1.models

class TStreamerInfo(
    val tObject: TObject,
    val fName: String,
    val fTitle: String,
    val fChecksum: UInt,
    val fClassVersion: Int,
    val fElements: List<TStreamerElement>
)