package space.kscience.krootio.utils

import space.kscience.krootio.models.KtRootFile
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.put

fun ktRootToMeta(ktRootFile: KtRootFile): Meta {
    return Meta {
        with(ktRootFile) {
            "FileHeader" put fileHeader.toMeta()
            "DataRecords" put {
                "TDirectory" put dataRecords.tdirectory.toMeta()
                "KeysList" put Meta {
                    val alloc = NameAllocator()
                    dataRecords.keysList.forEach { key ->
                        alloc.allocate("${key.name}_${key.cycle}") put key.toMeta()
                    }
                }

                "Objects" put Meta {
                    for (entry in collectObjectTree(
                        dataRecords.objectsList.list,
                        includeDirectoryNodes = false,
                    )) {
                        entry.metaKey put Meta {
                            entry.key?.let { "_cycle" put it.cycle }
                            putAny("value", entry.value)
                        }
                    }
                }

            }

            "StreamerInfo" put Meta {
                "TKey" put streamerInfo.tKey.toMeta()
                "TList" put streamerInfo.tList.toMeta()
            }

        }

    }
}