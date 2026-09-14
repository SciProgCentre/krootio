package monkey1.utils

import monkey1.models.TKey

// Flattens a nested directory/object structure of a ROOT file into a flat list,
// so that it can be correctly written to Meta
data class ObjectEntry(
    val path: String,
    val key: TKey?,
    val value: Any?,
    val isDirectory: Boolean = false,
)

// Leaves only the most recent version (cycle) out of several versions of the same key.
private fun latestCycles(items: Map<TKey, Any?>): List<Pair<TKey, Any?>> =
    items.entries
        .groupBy { it.key.name }
        .map { (_, group) -> group.maxByOrNull { it.key.cycle }!! }
        .map { it.key to it.value }

// Builds a "path;cycle" list for a directory and all its nested subdirectories.
private fun flattenDirectoryKeys(items: Map<*, Any?>, prefix: String = "", depth: Int = 0): List<String> {
    if (depth > 8) return emptyList()
    val out = ArrayList<String>()
    for ((k, v) in items) {
        val name = k.toString()
        val here = if (prefix.isEmpty()) name else "$prefix/$name"
        out += "$here;1"
        val map = v as? Map<*, Any?>
        if (map != null && map["@directory"] == true) {
            val nested = map["items"] as? Map<*, Any?>
            if (nested != null) out += flattenDirectoryKeys(nested, here, depth + 1)
        }
    }
    return out
}

/** Recursively traverses directories and collects all objects
 * (and optionally the directory nodes themselves) into a flat list with paths.
 * */
fun collectObjectTree(
    items: Map<TKey, Any?>,
    includeDirectoryNodes: Boolean = true,
): List<ObjectEntry> {
    val out = ArrayList<ObjectEntry>()

    fun directory(nested: Map<*, Any?>, path: String, depth: Int) {
        if (depth > 10) return
        if (includeDirectoryNodes) {
            out += ObjectEntry(path, null, flattenDirectoryKeys(nested), isDirectory = true)
        }
        for ((name, obj) in nested) {
            val childPath = "$path/$name"
            val map = obj as? Map<*, Any?>
            if (map != null && map["@directory"] == true) {
                val inner = map["items"] as? Map<*, Any?> ?: continue
                directory(inner, childPath, depth + 1)
            } else {
                out += ObjectEntry(childPath, null, obj)
            }
        }
    }

    for ((key, obj) in latestCycles(items)) {
        val map = obj as? Map<*, Any?>
        if (map != null && map["@directory"] == true) {
            val nested = map["items"] as? Map<*, Any?> ?: continue
            directory(nested, key.name, 0)
        } else {
            out += ObjectEntry(key.name, key, obj)
        }
    }
    return out
}
