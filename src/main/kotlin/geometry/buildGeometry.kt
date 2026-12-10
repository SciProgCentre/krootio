package space.kscience.krootio.geometry

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.string
import space.kscience.krootio.utils.KRootFile

private fun Meta.findVolume(name: String? = null): Meta? =
    if (this["fNodes"] != null && (name == null || this["fName"]?.string == name)) this
    else items.values.firstNotNullOfOrNull { it.findVolume(name) }

fun buildGeometry(path: String, key: String, volume: String? = null): DGeoManager {
    val kRootFile = KRootFile.open(path)
    val cache = mutableListOf<Meta>()
    val obj = kRootFile.getObject(key, cache)
    val meta = obj.findVolume(volume) ?: error("not found: ${volume ?: "geometry root"} in $key")
    return DGeoManager(meta, DObjectCache(cache)).also { kRootFile.close() }
}