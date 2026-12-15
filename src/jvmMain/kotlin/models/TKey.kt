package space.kscience.krootio.models

import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaRepr
import space.kscience.dataforge.meta.put

class TKey (
    val nbytes: Int,
    val version: Short,
    val objlen: Int,
    val datime: Int,
    val keylen: Short,
    val cycle: Short,
    val seekKey: Long,
    val seekPdir: Long,
    val lnameClass: Byte,
    val className: String,
    val lnameObject: Byte,
    val name: String,
    val lnameTitle: Byte,
    val title: String
) : MetaRepr {
    override fun toMeta(): Meta {
        return Meta {
            "nbytes" put nbytes
            "version" put version
            "objlen" put objlen
            "datime" put datime
            "keylen" put keylen
            "cycle" put cycle
            "seekKey" put seekKey
            "seekPdir" put seekPdir
            "lnameClass" put lnameClass
            "className" put className
            "lnameObject" put lnameObject
            "name" put name
            "lnameTitle" put lnameTitle
            "title" put title
        }
    }
}