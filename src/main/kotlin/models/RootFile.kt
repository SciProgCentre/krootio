package monkey1.models

class RootFile(
    val fileHeader: FileHeader,
    val dataRecords : DataSegment,
    val streamerInfo: StreamerInfo
)