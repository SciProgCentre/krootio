package space.kscience.krootio.utils

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.MutableMeta
import space.kscience.dataforge.meta.Null
import space.kscience.dataforge.meta.Value
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.setIndexed
import space.kscience.dataforge.names.Name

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

private const val ELEMENT = "element"

fun MutableMeta.putAny(
    key: String,
    value: Any?,
    onPath: MutableSet<Any> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap()),
    seen: MutableMap<Any, Int> = java.util.IdentityHashMap(),
    cache: MutableList<Meta> = mutableListOf(),
    path: String = "",
    selfPath: String? = null,
) {
    val k = safeName(key)
    val here = selfPath ?: if (path.isEmpty()) k else "$path.$k"
    when (value) {
        null -> k put Null
        is Meta -> k put value
        is MetaRepr -> k put value.toMeta()

        is Map<*, *> -> {
            val firstIdx = seen[value]
            if (firstIdx != null) {
                k put Meta {
                    "\$ref" put firstIdx
                    (value["@class"] as? String)?.let { "_typename" put it }
                }
                return
            }
            val idx = cache.size
            cache.add(Meta.EMPTY)
            seen[value] = idx
            onPath.add(value)
            val alloc = NameAllocator()
            val m = Meta {
                (value["@class"] as? String)?.let { "_typename" put it }
                value.forEach { kk, vv ->
                    putAny(alloc.allocate(kk.toString()), vv, onPath, seen, cache, here)
                }
            }
            k put m
            cache[idx] = m
            onPath.remove(value)
        }

        is List<*> -> when {
            value.isEmpty() -> putPrimitiveList(k, emptyList<Any?>())
            value.all { it is Number || it is String || it is Boolean } ->
                putPrimitiveList(k, value)
            else -> {
                if (value in onPath) {
                    k put "<cycle>"
                    return
                }
                onPath.add(value)
                val items = value.filterNotNull().mapIndexed { i, e ->
                    val tmp = Meta { putAny(ELEMENT, e, onPath, seen, cache,here, selfPath = "$here[$i]") }
                    tmp[ELEMENT] ?: Meta.EMPTY
                }
                setIndexed(Name.of(k, "arr"), items)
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


