package monkey1.models

class RootFileKt(
    val fileHeader: FileHeader,
    val dataRecords : DataSegment,
    val streamerInfo: StreamerInfo
)