package monkey1.models

import monkey1.utils.putAny
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr

class ObjectsList(
    val list: Map<TKey, Any?> = emptyMap(),
) : MetaRepr {
    override fun toMeta(): Meta = Meta {
        list.forEach { (key, value) ->
            putAny(key.name, value)
        }
    }
}