package space.kscience.krootio.tests

import space.kscience.krootio.event.BranchView
import space.kscience.krootio.event.readBranchColumn
import space.kscience.krootio.tests.utils.FakeFile
import space.kscience.krootio.tests.utils.basketRecord
import space.kscience.krootio.tests.utils.branchOf
import space.kscience.krootio.tests.utils.embeddedBasketMap
import space.kscience.krootio.tests.utils.rootBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BranchColumnTest {

    private fun floatsFile(vararg baskets: Pair<Int, Int>) = FakeFile(
        baskets.map { (from, entries) -> basketRecord(rootBytes { repeat(entries * 3) { f32(from + it + 1f) } }, entries) }
    )

    private fun intsBranch(): Pair<BranchView, FakeFile> {
        val f = FakeFile(listOf(basketRecord(rootBytes { i32(1); i32(2); i32(3) }, 3)))
        val b = BranchView(
            mapOf(
                "fName" to "x",
                "fBasketSeek" to listOf(f.locations[0].first, 0L),
                "fBasketBytes" to listOf(f.locations[0].second, 0),
                "fBasketEntry" to listOf(0L, 3L, 0L),
                "fWriteBasket" to 1,
                "fEntries" to 5L,
                "fLeaves" to listOf(mapOf("@class" to "TLeafI", "fName" to "x")),
                "fBaskets" to listOf(null, embeddedBasketMap(rootBytes { i32(4); i32(5) }, 2)),
            )
        )
        return b to f
    }

    @Test
    fun jaggedBranchAcrossBaskets() {
        val f = FakeFile(
            listOf(
                basketRecord(rootBytes { f64(1.0); f64(2.0); f64(3.0) }, 3, intArrayOf(0, 16, 16)),
                basketRecord(rootBytes { f64(4.0) }, 1, intArrayOf(0)),
            )
        )
        val b = branchOf(f, "TLeafD", listOf(0, 3, 4), entryOffsetLen = 4)
        val all = readBranchColumn(b, f)
        assertEquals(4, all.size)
        assertEquals(listOf(1.0, 2.0), all[0])
        assertEquals(emptyList<Any?>(), all[1])
        assertEquals(listOf(3.0), all[2])
        assertEquals(listOf(4.0), all[3])

        val mid = readBranchColumn(b, f, 1, 4)
        assertEquals(listOf(emptyList(), listOf(3.0), listOf(4.0)), (0 until mid.size).map { mid[it] })
    }

    @Test
    fun fixedArrayLeafRangeAcrossBaskets() {
        // корзина 0: записи 0..1 (значения 1..6), корзина 1: записи 2..3 (значения 7..12)
        val f = floatsFile(0 to 2, 6 to 2)
        val b = branchOf(f, "TLeafF", listOf(0, 2, 4), fLen = 3)
        val col = readBranchColumn(b, f, 1, 3)
        assertEquals(2, col.size)
        assertEquals(listOf(4f, 5f, 6f), col[0])
        assertEquals(listOf(7f, 8f, 9f), col[1])
    }

    @Test
    fun columnIncludesEmbeddedTail() {
        val (b, f) = intsBranch()
        assertContentEquals(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), readBranchColumn(b, f).toDoubleArray())
        assertContentEquals(doubleArrayOf(3.0, 4.0), readBranchColumn(b, f, 2, 4).toDoubleArray())
    }
}
