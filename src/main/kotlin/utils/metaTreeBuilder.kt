package space.kscience.krootio.utils

import space.kscience.krootio.models.TKey

// Flattens the nested directory/object structure of a ROOT file into a flat list,
// so it can be correctly written into Meta.

data class ObjectEntry(
    val path: String,
    val cycle: Short,
    val key: TKey?,
    val value: Any?,
    val isDirectory: Boolean = false,
) {
    // Meta node key in "path;cycle" form, like uproot — enables O(1) lookup without tree traversal.
    val metaKey: String get() = "$path;$cycle"
}

// Keeps only the latest cycle (version) for each key name.
private fun latestCycles(items: Map<TKey, Any?>): List<Pair<TKey, Any?>> =
    items.entries
        .groupBy { it.key.name }
        .map { (_, group) -> group.maxByOrNull { it.key.cycle }!! }
        .map { it.key to it.value }

// Builds a list of "path;cycle" entries for a directory and all its nested subdirectories.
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

// Recursively walks directories and collects all objects (and optionally directory nodes) into a flat list with paths.
fun collectObjectTree(
    items: Map<TKey, Any?>,
    includeDirectoryNodes: Boolean = true,
): List<ObjectEntry> {
    val out = ArrayList<ObjectEntry>()

    fun directory(nested: Map<*, Any?>, path: String, depth: Int) {
        if (depth > 10) return
        if (includeDirectoryNodes) {
            out += ObjectEntry(path, 1, null, flattenDirectoryKeys(nested), isDirectory = true)
        }
        for ((name, obj) in nested) {
            val childPath = "$path/$name"
            val map = obj as? Map<*, Any?>
            if (map != null && map["@directory"] == true) {
                val inner = map["items"] as? Map<*, Any?> ?: continue
                directory(inner, childPath, depth + 1)
            } else {
                out += ObjectEntry(childPath, 1, null, obj)
            }
        }
    }

    for ((key, obj) in latestCycles(items)) {
        val map = obj as? Map<*, Any?>
        if (map != null && map["@directory"] == true) {
            val nested = map["items"] as? Map<*, Any?> ?: continue
            directory(nested, key.name, 0)
        } else {
            out += ObjectEntry(key.name, key.cycle, key, obj)
        }
    }
    return out
}
