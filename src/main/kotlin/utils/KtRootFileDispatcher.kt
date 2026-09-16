package monkey1.utils

import monkey1.event.BranchView
import monkey1.event.ReadCaches
import monkey1.models.KtRootFile
import monkey1.models.ObjectEntry
import monkey1.models.TStreamerInfo
import monkey1.models.collectObjectTree
import monkey1.parsers.getKtRootFile
import space.kscience.dataforge.meta.Meta
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.iterator

/**
 * Map with a fixed capacity that evicts the least recently used entry.
 * Access order: [get]/[getOrPut] on an existing key make it the most recent.
 */
class LruCache<K, V>(val capacity: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
    init {
        require(capacity > 0) { "capacity must be positive: $capacity" }
    }

    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > capacity
}

fun branchesByName(tree: BranchView, recursive: Boolean = true): Map<String, BranchView> {
    fun collect(): Map<String, BranchView> {
        val result = LinkedHashMap<String, BranchView>()
        collectBranches(tree, result, recursive)
        return result
    }
    val caches = tree.context?.caches ?: return collect()
    return caches.branchNames.getOrPut(tree) { mutableMapOf() }.getOrPut(recursive, ::collect)
}

private fun collectBranches(node: BranchView, result: MutableMap<String, BranchView>, recursive: Boolean) {
    for (branch in node.subBranches) {
        result[branch.name] = branch
        if (recursive) collectBranches(branch, result, recursive)
    }
}

data class TreeReadContext(
    val streamers: Map<String, TStreamerInfo>,
    val read: (Long, Int) -> ByteArray,
) {
    /** Caches of the file this context belongs to; they live and die with the [KRootFile]. */
    val caches: ReadCaches = ReadCaches()
}

fun treeContext(tree: BranchView): TreeReadContext =
    tree.context ?: error("дерево получено не через RootFile.getTree()")

class KRootFile private constructor(
    filePath: String,
    private val ktRootFile: KtRootFile,
    private val streamers: Map<String, TStreamerInfo>,
) : AutoCloseable {
    private val handle = java.io.RandomAccessFile(filePath, "r")
    private val read: (Long, Int) -> ByteArray = { offset, length ->
        ByteArray(length).also { handle.seek(offset); handle.readFully(it) }
    }

    private val objectEntries: List<ObjectEntry> by lazy {
        collectObjectTree(ktRootFile.dataRecords.objectsList.list, includeDirectoryNodes = false)
    }

    private val objectsByKey: Map<String, Any?> by lazy {
        objectEntries.associate { it.metaKey to it.value }
    }

    private val treeByPath = HashMap<String, BranchView>()

    /** One context (and so one set of caches) for the whole file: all trees share the streamers and the handle. */
    private val context = TreeReadContext(streamers, read)

    private fun treePaths(): List<String> =
        objectEntries.filter { it.key?.className == "TTree" }.map { it.metaKey }

    /**
     * All trees in the file as BranchView, keyed by path.
     */
    fun trees(): Map<String, BranchView> =
        treePaths().associateWith { getTree(it) }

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

    fun getBranchesList(branchNames: List<String>): MutableList<BranchView> {
        val branches = mutableListOf<BranchView>()
        for (name in branchNames) {
            for ((_, tree) in trees()) {
                val branch = getBranch(tree, name)
                if (branch != null) {
                    println("branch $name / tree ${tree.name} / branch ${branch.name} ")
                    branches.add(branch)
                }
            }
        }
        return branches
    }

    fun getTreesList(treeNames: List<String>): MutableList<BranchView> {
        return trees().values.filter { it.name in treeNames }.toMutableList()
    }

    /**
     * Returns the tree at the given path as a typed [BranchView], resolving it on first
     * access and returning the same cached instance on subsequent calls.
     *
     * @param path object path within the file, e.g. "bmndata;15" (see [treePaths] to
     *   discover paths instead of hardcoding them)
     * @return the tree's BranchView (pass it to [getBranch] / [branchesByName] / readBranchData)
     */
    @Suppress("UNCHECKED_CAST")
    fun getTree(path: String): BranchView =
        treeByPath.getOrPut(path) {
            val raw = objectsByKey[path] as? Map<String, Any?>
                ?: error("объект по пути не найден или это не дерево: $path")
            BranchView(raw, context)
        }

    fun toMeta(): Meta = ktRootToMeta(ktRootFile)

    override fun close() {
        context.caches.clear()
        handle.close()
    }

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
