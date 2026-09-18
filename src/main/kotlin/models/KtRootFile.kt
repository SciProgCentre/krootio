package models

class KtRootFile(
    val fileHeader: FileHeader,
    val dataRecords : DataSegment,
    val streamerInfo: StreamerInfo
)