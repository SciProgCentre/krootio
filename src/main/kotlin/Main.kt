package monkey1

import monkey1.events.readBranchData
import monkey1.utils.KRootFile
import monkey1.utils.getBranch

fun main() {

    val kRootFile = KRootFile.open("../bmndst.root")

    val tree = kRootFile.getTree("bmndata;15")

    val branch = getBranch(tree, "StsVector")!!

    val event = readBranchData(tree, branch, entry = 6)

    println(event)

    kRootFile.close()

}

//    "PrimaryVertex",
//    "BmnGlobalTrack",
//    "StsVector",
//    "StsHit",
//    "BmnTof400Hit",
//    "BmnTof700Hit",
//    "BmnCSCHit",
//    "BmnGemStripHit",
//    "BmnSiliconHit"