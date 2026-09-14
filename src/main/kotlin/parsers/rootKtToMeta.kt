package monkey1.parsers

import monkey1.models.RootFileKt
import monkey1.utils.NameAllocator
import monkey1.utils.collectObjectTree
import monkey1.utils.putAny
import space.kscience.dataforge.meta.Meta

fun rootKtToMeta(rootFileKt: RootFileKt): Meta {
    return Meta {
        with(rootFileKt) {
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
                    val alloc = NameAllocator()
                    for (entry in collectObjectTree(
                        dataRecords.objectsList.list,
                        includeDirectoryNodes = false,
                    )) {
                        alloc.allocate(entry.path) put Meta {
                            entry.key?.let { "TKey" put it.toMeta() }
                            "path" put entry.path
                            putAny("TObject", entry.value)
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