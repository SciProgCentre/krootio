package monkey1

import monkey1.events.readBranchData
import monkey1.events.toMeta
import monkey1.utils.KRootFile
import monkey1.utils.getBranch
import java.io.File

fun main() {

    val kRootFile = KRootFile.open("../bmndst.root")

    val tree = kRootFile.getTree("bmndata;15")

    val branch = getBranch(tree, "StsVector")!!

    print(branch.toMeta())

    val event = readBranchData(tree, branch, entry = 6)

    File("/Users/Adm123/Desktop/event-bmndata;15-StsVector-6.json")
        .writeText(event.toString())

    kRootFile.close()

}