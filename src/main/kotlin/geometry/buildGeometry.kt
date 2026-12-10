package space.kscience.krootio.geometry

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.string
import space.kscience.krootio.utils.KRootFile

private fun Meta.findVolume(name: String? = null): Meta? =
    if (this["fNodes"] != null && (name == null || this["fName"]?.string == name)) this
    else items.values.firstNotNullOfOrNull { it.findVolume(name) }

/**
 * Reads geometry from a ROOT file and returns it as a [DGeoManager]
 *
 * @param path path to the .root file.
 * @param key object key in the file: "name;cycle" or just "name" (latest cycle is used)
 * @param volume fName of the volume to extract; if null, the whole geometry
 * @return [DGeoManager] wrapping the found geometry (or volume) with the $ref cache; the file closed after reading.
 * @throws IllegalStateException if the object [key] or the volume [volume] is not found.
 */
fun buildGeometry(path: String, key: String, volume: String? = null): DGeoManager {
    val kRootFile = KRootFile.open(path)
    val cache = mutableListOf<Meta>()
    val obj = kRootFile.getObject(key, cache)
    val meta = obj.findVolume(volume) ?: error("not found: ${volume ?: "geometry root"} in $key")
    return DGeoManager(meta, DObjectCache(cache)).also { kRootFile.close() }
}