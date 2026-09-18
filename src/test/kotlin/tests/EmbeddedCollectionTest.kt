package space.kscience.krootio.tests

import space.kscience.krootio.event.BranchView
import space.kscience.krootio.event.readBranchesData
import space.kscience.krootio.tests.utils.FakeFile
import space.kscience.krootio.tests.utils.basketRecord
import space.kscience.krootio.tests.utils.embeddedBasketMap
import space.kscience.krootio.tests.utils.info
import space.kscience.krootio.tests.utils.rootBytes
import space.kscience.krootio.tests.utils.stlEl
import space.kscience.krootio.tests.utils.streamersOf
import space.kscience.krootio.utils.TreeReadContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

import space.kscience.dataforge.meta.get

class EmbeddedCollectionTest {

    private val hit = info("Hit", stlEl("fIdx", "vector<int>", 1, 3))

    private fun tree(embedded: Boolean = false): Pair<BranchView, BranchView> {
        fun block(vararg clones: IntArray) = rootBytes {
            withByteCount { u16(9); clones.forEach { c -> i32(c.size); c.forEach { i32(it) } } }
        }
        val entries = listOf(block(intArrayOf(10)), block(), block(intArrayOf(20), intArrayOf(30, 31)))
        val offsets = entries.runningFold(0) { acc, b -> acc + b.size }.dropLast(1).toIntArray()
        val stlData = entries.reduce { a, b -> a + b }
        val countData = rootBytes { i32(1); i32(0); i32(2) }
        val file = if (embedded) FakeFile(emptyList())
        else FakeFile(listOf(basketRecord(stlData, 3, offsets), basketRecord(countData, 3)))

        fun baskets(i: Int) = if (embedded) mapOf(
            "fBasketEntry" to listOf(0L),
            "fWriteBasket" to 0,
            "fEntries" to 3L,
            "fBaskets" to listOf(if (i == 0) embeddedBasketMap(stlData, 3, offsets) else embeddedBasketMap(countData, 3)),
        ) else mapOf(
            "fBasketSeek" to listOf(file.locations[i].first),
            "fBasketBytes" to listOf(file.locations[i].second),
            "fBasketEntry" to listOf(0L, 3L),
            "fWriteBasket" to 1,
            "fEntries" to 3L,
        )

        val sub = baskets(0) + mapOf(
            "fName" to "Hits.fIdx", "fID" to 0, "fClassName" to "Hit",
            "fLeaves" to listOf(mapOf("@class" to "TLeafElement", "fName" to "Hits.fIdx", "fType" to 500)),
        )
        val hits = baskets(1) + mapOf(
            "fName" to "Hits", "fType" to 3, "fID" to -1, "fClonesName" to "Hit",
            "fLeaves" to listOf(mapOf("@class" to "TLeafElement", "fName" to "bmnroot_0.X.Hits_", "fType" to -1)),
            "fBranches" to listOf(sub),
        )
        val ctx = TreeReadContext(streamersOf(hit)) { o, l -> file.read(o, l) }
        val t = BranchView(mapOf("fName" to "t", "fEntries" to 3L, "fBranches" to listOf(hits)), ctx)
        return t to t.subBranches.single()
    }

    @Test
    fun collectionInEmbeddedBaskets() {
        val (t, hits) = tree(embedded = true)
        val meta = readBranchesData(t, listOf(hits))
        assertNull(meta["problems"], "${meta["problems"]}")
        val (diskTree, diskHits) = tree()
        assertEquals(readBranchesData(diskTree, listOf(diskHits)).toString(), meta.toString())
    }
}
