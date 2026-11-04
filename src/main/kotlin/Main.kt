package space.kscience.krootio

import space.kscience.dataforge.meta.toJson
import space.kscience.krootio.event.readBranchesData
import space.kscience.krootio.utils.KRootFile
import java.io.File

fun main() {
    getGeometryExample()
   // getEventsExample()
}

private fun getGeometryExample() {
    val kRootFile = KRootFile.open("../../Desktop/bmnsim.root")

    val obj = kRootFile.getObject("FairGeoParSet")

    File("./FairGeoParSet.json").writeText(obj.toJson().toString())

    val json = File("./FairGeoParSet.json").readText()

}

private fun getEventsExample() {
    val kRootFile = KRootFile.open("../bmndst.root")

    val tree = kRootFile.getTree("bmndata;15")

    val branchnames = listOf(
        "PrimaryVertex.",
        "BmnGlobalTrack",
        "StsVector",
        "StsHit",
        "BmnTof400Hit",
        "BmnTof700Hit",
        "BmnCSCHit",
        //  "BmnGemStripHit",
        //  "BmnSiliconHit"
    )

    val branches = kRootFile.getBranchesList(branchnames)

    val event = readBranchesData(tree, branches, 6)

    File("./bmndst-meta.json")
        .writeText(event.toJson().toString())

    kRootFile.close()
}