package monkey1.utils

import monkey1.events.BranchView
import monkey1.models.KtRootFile
import monkey1.models.TStreamerInfo
import monkey1.models.collectObjectTree
import monkey1.parsers.getKtRootFile
import space.kscience.dataforge.meta.Meta
import java.util.IdentityHashMap

class IdentityCache<K, V> {
    private val entries = IdentityHashMap<K, V>()

    fun getOrPut(key: K, compute: () -> V): V =
        entries.getOrPut(key, compute)

    fun get(key: K): V? = entries[key]
    fun put(key: K, value: V) { entries[key] = value }
}

private val branchNameCache = IdentityCache<BranchView, MutableMap<Boolean, Map<String, BranchView>>>()

fun branchesByName(tree: BranchView, recursive: Boolean = true): Map<String, BranchView> =
    branchNameCache.getOrPut(tree) { mutableMapOf() }
        .getOrPut(recursive) {
            val result = LinkedHashMap<String, BranchView>()
            collectBranches(tree, result, recursive)
            result
        }

private fun collectBranches(node: BranchView, result: MutableMap<String, BranchView>, recursive: Boolean) {
    for (branch in node.subBranches) {
        result[branch.name] = branch
        if (recursive) collectBranches(branch, result, recursive)
    }
}

/**
 * Finds one branch of [tree] by name.
 *
 * @param tree a tree node, as returned by [KRootFile.getTree]
 * @param branchName exact branch name (e.g. "StsVector", or "StsVector.fMvdHits" for a sub-branch)
 * @param recursive if true (default), also searches nested sub-branches of split branches
 * @return the branch's BranchView, or null if no branch with that name exists
 */
fun getBranch(tree: BranchView, branchName: String, recursive: Boolean = true): BranchView? =
    branchesByName(tree, recursive)[branchName]

data class TreeReadContext(
    val streamers: Map<String, TStreamerInfo>,
    val read: (Long, Int) -> ByteArray,
)

private val treeContexts = IdentityCache<BranchView, TreeReadContext>()

fun treeContext(tree: BranchView): TreeReadContext =
    treeContexts.get(tree) ?: error("дерево получено не через RootFile.getTree()")

class KRootFile private constructor(
    filePath: String,
    private val ktRootFile: KtRootFile,
    private val streamers: Map<String, TStreamerInfo>,
) : AutoCloseable {
    private val handle = java.io.RandomAccessFile(filePath, "r")
    private val read: (Long, Int) -> ByteArray = { offset, length ->
        ByteArray(length).also { handle.seek(offset); handle.readFully(it) }
    }

    @Suppress("UNCHECKED_CAST")
    private val objectsByKey: Map<String, Any?> by lazy {
        collectObjectTree(ktRootFile.dataRecords.objectsList.list, includeDirectoryNodes = false)
            .associate { it.metaKey to it.value }
    }

    private val treeByPath = HashMap<String, BranchView>()

    /**
     * Returns the tree at the given path, resolving it on first
     * access and returning the same cached instance on subsequent calls.
     *
     * @param path object path within the file
     * @return the tree's BranchView (pass it to [getBranch] / [branchesByName] / readBranchData)
     */
    @Suppress("UNCHECKED_CAST")
    fun getTree(path: String): BranchView =
        treeByPath.getOrPut(path) {
            val raw = objectsByKey[path] as? Map<String, Any?>
                ?: error("объект по пути не найден или это не дерево: $path")
            val view = BranchView(raw)
            treeContexts.put(view, TreeReadContext(streamers, read))
            view
        }

    fun toMeta(): Meta = ktRootToMeta(ktRootFile)

    override fun close() = handle.close()

    companion object {
        /**
         * Opens a ROOT file: parses it and keeps the file handle open for reading basket
         * bytes on demand. Call [close] (or use [use]) when done with it.
         *
         * @param filePath path to the .root file on disk
         * @return a ready-to-use handle; call [getTree] on it to get to a tree's BranchView
         */
        fun open(filePath: String): KRootFile {
            val ktRootFile = getKtRootFile(filePath)
            val streamers = ktRootFile.streamerInfo.tList.objects.associateBy { it.fName }
            return KRootFile(filePath, ktRootFile, streamers)
        }
    }
}
