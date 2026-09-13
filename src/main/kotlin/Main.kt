package monkey1

fun main() {
    //    "PrimaryVertex",
    //    "BmnGlobalTrack",
    //    "StsVector",
    //    "StsHit",
    //    "BmnTof400Hit",
    //    "BmnTof700Hit",
    //    "BmnCSCHit",
    //    "BmnGemStripHit",
    //    "BmnSiliconHit"
    val metaEvent = rootEventToMeta(

    )

    File("").writeText(metaEvent.toString())

}