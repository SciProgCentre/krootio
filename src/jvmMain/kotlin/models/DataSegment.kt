package space.kscience.krootio.models

class DataSegment(
    val tdirectory: TDirectory,
    val objectsList: ObjectsList,
    val keysList: List<TKey>
)