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

/**
 * Returns the direct (and, if [recursive], nested) branches of [tree] as a name -> Meta map.
 * Computed once per tree and cached by instance identity, so repeated calls are free.
 *
 * @param tree a tree Meta node, as returned by [KRootFile.getTree]
 * @param recursive if true (default), also descends into sub-branches of split branches
 * @return map from branch name to that branch's Meta node
 */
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

/**
 * Finds one branch of [tree] by name.
 *
 * @param tree a tree Meta node, as returned by [KRootFile.getTree]
 * @param branchName exact branch name (e.g. "StsVector", or "StsVector.fMvdHits" for a sub-branch)
 * @param recursive if true (default), also searches nested sub-branches of split branches
 * @return the branch's Meta node, or null if no branch with that name exists
 */
fun getBranch(tree: Meta, branchName: String, recursive: Boolean = true): Meta? =
    branchesByName(tree, recursive)[branchName]

data class TreeReadContext(
    val streamers: Map<String, TStreamerInfo>,
    val read: (Long, Int) -> ByteArray,
)

private val treeContexts = IdentityCache<Meta, TreeReadContext>()

fun treeContext(tree: Meta): TreeReadContext =
    treeContexts.get(tree) ?: error("дерево получено не через RootFile.getTree()")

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

    /**
     * Returns the tree stored at the given path, opening/reading it on first access
     * and returning the same cached Meta instance on subsequent calls.
     *
     * @param path object path within the file, e.g. "bmndata;15"
     * @return the tree's Meta node (pass it to [getBranch] / [branchesByName] / readBranchData)
     */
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
        /**
         * Opens a ROOT file: parses it, builds its Meta representation, and keeps
         * the file handle open for reading basket bytes on demand. Call [close]
         * (or use [use]) when done with it.
         *
         * @param filePath path to the .root file on disk
         * @return a ready-to-use handle; call [getTree] on it to get to a tree's Meta
         */
        fun open(filePath: String): KRootFile {
            val ktRootFile = getKtRootFile(filePath)
            val meta = ktRootToMeta(ktRootFile)
            val streamers = ktRootFile.streamerInfo.tList.objects.associateBy { it.fName }
            return KRootFile(filePath, meta, streamers)
        }
    }
}
