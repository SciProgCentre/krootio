package monkey1

import monkey1.event.BranchView
import monkey1.event.readBranchData
import monkey1.event.readBranchesData
import monkey1.utils.KRootFile
import monkey1.utils.getBranch
import java.io.File

fun main() {

    val kRootFile = KRootFile.open("../bmndst.root")

    val tree = kRootFile.getTree("bmndata;15")

    val branchnames = listOf(
        "PrimaryVertex",
        "BmnGlobalTrack",
        "StsVector",
        "StsHit",
        "BmnTof400Hit",
        "BmnTof700Hit",
        "BmnCSCHit",
        "BmnGemStripHit",
        "BmnSiliconHit"
    )

    val branches = kRootFile.getBranchesByNames(branchnames)

    val event = readBranchesData(tree, branches, 6)

    File("/Users/Adm123/Desktop/event-bmndata;15-8branches.json")
        .writeText(event.toString())

    kRootFile.close()

}