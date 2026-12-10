package space.kscience.krootio

import java.io.File
import visionforge.DGeoManager
import space.kscience.dataforge.meta.toJson
import space.kscience.krootio.utils.KRootFile
import space.kscience.krootio.event.readBranchesData
import visionforge.buildGeometry

fun main() {
    // getGeometryExample()
    // getEventsExample()
}

private fun getGeometryExample(): DGeoManager {
    return buildGeometry("Desktop/bmnsim.root", "FairGeoParSet", "Magnet")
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