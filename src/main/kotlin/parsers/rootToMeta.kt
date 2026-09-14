package monkey1

import monkey1.meta.NameAllocator
import monkey1.meta.putAny
import monkey1.models.collectObjectTree
import space.kscience.dataforge.meta.Meta

fun rootToMeta(rootFile: RootFile): Meta = with(rootFile) {
    Meta {
        "FileHeader" put {
            "version" put fileHeader.version
            "begin" put fileHeader.begin
            "end" put fileHeader.end
            "seekFree" put fileHeader.seekFree
            "NBytesfree" put fileHeader.NBytesfree
            "nfree" put fileHeader.nfree
            "NBytesName" put fileHeader.NBytesName
            "units" put fileHeader.Units.toInt()
            "compress" put fileHeader.Compress
            "seekInfo" put fileHeader.SeekInfo
            "NBytesInfo" put fileHeader.NBytesInfo
            "UUID_vers" put fileHeader.UUID_vers.toInt()
            "UUID" put fileHeader.UUID.joinToString("") { "%02x".format(it) }
        }

        "TDirectory" put {
            "version" put dataRecords.tdirectory.version.toInt()
            "fDatimeC" put dataRecords.tdirectory.fDatimeC
            "DatimeM" put dataRecords.tdirectory.DatimeM
            "NbytesKeys" put dataRecords.tdirectory.NbytesKeys
            "NbytesName" put dataRecords.tdirectory.NbytesName
            "seekDir" put dataRecords.tdirectory.seekDir
            "seekParent" put dataRecords.tdirectory.seekParent
            "seekKeys" put dataRecords.tdirectory.seekKeys
            "UUID_vers" put dataRecords.tdirectory.UUID_vers.toInt()
            "UUID" put dataRecords.tdirectory.UUID.joinToString("") { "%02x".format(it) }
        }

        "KeysList" put Meta {
            val alloc = NameAllocator()
            dataRecords.keysList.forEach { key ->
                alloc.allocate("${key.name}_${key.cycle}") put key.toMeta()
            }
        }

        "StreamerInfo" put Meta {
            "TKey" put streamerInfo.tKey.toMeta()
            "TList" put streamerInfo.tList.toMeta()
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

        "FreeSegments" put Meta {
        }
    }
}
