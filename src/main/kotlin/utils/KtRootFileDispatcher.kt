package monkey1.utils

import monkey1.models.TStreamerInfo
import monkey1.parsers.getKtRootFile
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.string
import java.util.IdentityHashMap

class IdentityCache<K, V> {
    private val entries = IdentityHashMap<K, V>()

    fun getOrPut(key: K, compute: () -> V): V =
        entries.getOrPut(key, compute)

    fun get(key: K): V? = entries[key]
    fun put(key: K, value: V) { entries[key] = value }
}

private val branchNameCache = IdentityCache<Meta, MutableMap<Boolean, Map<String, Meta>>>()

fun branchesByName(tree: Meta, recursive: Boolean = true): Map<String, Meta> =
    branchNameCache.getOrPut(tree) { mutableMapOf() }
        .getOrPut(recursive) {
            val result = LinkedHashMap<String, Meta>()
            collectBranches(tree, result, recursive)
            result
        }

private fun collectBranches(node: Meta, result: MutableMap<String, Meta>, recursive: Boolean) {
    val branchesNode = node["fBranches"] ?: return
    branchesNode.items.entries
        .filter { (itemKey, _) -> itemKey.toString().startsWith("item") }
        .forEach { (_, branchMeta) ->
            val branchName = branchMeta["fName"]?.string ?: ""
            result[branchName] = branchMeta
            if (recursive) collectBranches(branchMeta, result, recursive)
        }
}

fun getBranch(tree: Meta, branchName: String, recursive: Boolean = true): Meta? =
    branchesByName(tree, recursive)[branchName]

// Каждому дереву, отданному через RootFile.getTree(), сопоставляется контекст
// чтения (streamers + доступ к байтам файла) — по идентичности Meta-инстанса,
// чтобы readBranchData могла найти его сама, не требуя этих параметров от вызывающего.
data class TreeReadContext(
    val streamers: Map<String, TStreamerInfo>,
    val read: (Long, Int) -> ByteArray,
)

private val treeContexts = IdentityCache<Meta, TreeReadContext>()

fun treeContext(tree: Meta): TreeReadContext =
    treeContexts.get(tree) ?: error("дерево получено не через RootFile.getTree()")

// Единая точка входа: сам парсит файл, сам строит Meta, сам достаёт streamers,
// сам открывает файл для чтения байт корзин — снаружи нужен только путь.
class KRootFile private constructor(
    filePath: String,
    private val rootFileMeta: Meta,
    private val streamers: Map<String, TStreamerInfo>,
) : AutoCloseable {
    private val handle = java.io.RandomAccessFile(filePath, "r")
    private val read: (Long, Int) -> ByteArray = { offset, length ->
        ByteArray(length).also { handle.seek(offset); handle.readFully(it) }
    }
    private val treeByPath = HashMap<String, Meta>()

    // path example: "bmndata;15"
    fun getTree(path: String): Meta =
        treeByPath.getOrPut(path) {
            val objectNode = rootFileMeta["DataRecords.Objects.$path"]
                ?: Meta { "error" put "object at path was not found: $path" }
            val tree = objectNode["value"] ?: Meta { "error" put "object at path was not found: $path" }
            treeContexts.put(tree, TreeReadContext(streamers, read))
            tree
        }

    override fun close() = handle.close()

    companion object {
        fun open(filePath: String): KRootFile {
            val ktRootFile = getKtRootFile(filePath)
            val meta = ktRootToMeta(ktRootFile)
            val streamers = ktRootFile.streamerInfo.tList.objects.associateBy { it.fName }
            return KRootFile(filePath, meta, streamers)
        }
    }
}
