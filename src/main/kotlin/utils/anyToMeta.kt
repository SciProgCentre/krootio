package space.kscience.krootio.utils

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.MutableMeta
import space.kscience.dataforge.meta.Value
import space.kscience.dataforge.meta.put

fun safeName(raw: String): String =
    raw.map { if (it.isLetterOrDigit() || it == '_') it else '_' }
        .joinToString("")
        .ifEmpty { "unnamed" }

class NameAllocator {
    private val used = HashSet<String>()

    fun allocate(raw: String): String {
        val base = safeName(raw)
        if (used.add(base)) return base
        var i = 2
        while (!used.add("${base}_$i")) i++
        return "${base}_$i"
    }
}

private fun nonFiniteToString(x: Double): String = when {
    x.isNaN() -> "NaN"
    x == Double.POSITIVE_INFINITY -> "Infinity"
    else -> "-Infinity"
}

private fun MutableMeta.putNumber(k: String, value: Number) {
    val d = value.toDouble()
    if (d.isNaN() || d.isInfinite()) {
        k put nonFiniteToString(d)
    } else {
        k put value
    }
}

private fun MutableMeta.putPrimitiveList(k: String, list: List<*>) {
    val sanitized: List<Any?> = list.map { v ->
        if (v is Number) {
            val d = v.toDouble()
            if (d.isNaN() || d.isInfinite()) nonFiniteToString(d) else v
        } else v
    }
    k put Value.of(sanitized)
}

fun MutableMeta.putAny(
    key: String,
    value: Any?,
    depth: Int = 0,
    onPath: MutableSet<Any> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap()),
    seen: MutableMap<Any, String> = java.util.IdentityHashMap(),
    /** Полный путь до текущего узла — чтобы _ref указывал на что-то находимое. */
    path: String = "",
) {
    val k = safeName(key)
    val here = if (path.isEmpty()) k else "$path.$k"
    if (depth > 12) {
        k put "<...>"
        return
    }

    when (value) {
        null -> k put "null"
        is Meta -> k put value
        is MetaRepr -> k put value.toMeta()

        is Map<*, *> -> {
            if (value in onPath) {
                k put "<cycle>"
                return
            }
            val firstPath = seen[value]
            if (firstPath != null) {
                // тот же объект уже развёрнут в другой ветке — не дублируем
                k put Meta {
                    "_ref" put firstPath
                    (value["@class"] as? String)?.let { "_class" put it }
                }
                return
            }

            seen[value] = here
            onPath.add(value)
            val alloc = NameAllocator()
            k put Meta {
                value.forEach { (kk, vv) ->
                    putAny(alloc.allocate(kk.toString()), vv, depth + 1, onPath, seen, here)
                }
            }
            onPath.remove(value)
        }

        is List<*> -> when {
            value.isEmpty() -> k put Meta { "size" put 0 }
            value.all { it is Number || it is String || it is Boolean } ->
                putPrimitiveList(k, value)
            else -> {
                if (value in onPath) {
                    k put "<cycle>"
                    return
                }
                onPath.add(value)
                k put Meta {
                    "size" put value.size
                    value.forEachIndexed { i, e ->
                        putAny("item$i", e, depth + 1, onPath, seen, here)
                    }
                }
                onPath.remove(value)
            }
        }

        is String -> k put value
        is Number -> putNumber(k, value)
        is Boolean -> k put value

        is ByteArray -> k put value.joinToString("") { "%02x".format(it) }
        is ShortArray -> putPrimitiveList(k, value.toList())
        is IntArray -> putPrimitiveList(k, value.toList())
        is LongArray -> putPrimitiveList(k, value.toList())
        is FloatArray -> putPrimitiveList(k, value.toList())
        is DoubleArray -> putPrimitiveList(k, value.toList())

        else -> k put value.toString()
    }
}


