package space.kscience.krootio.tests

import space.kscience.krootio.tests.utils.rootBytes
import space.kscience.krootio.tests.utils.stream
import kotlin.collections.get
import kotlin.test.Test
import kotlin.test.assertEquals

class ObjectStreamTest {

    private fun twoTaggedObjects(tagOffset: Int): ByteArray = rootBytes {
        withByteCount { i32(-1); cstring("TObject"); tobject(uid = 42) }        // 26 байт
        val key = 4 + tagOffset + 2                                                // afterTagsHeader + kMapOffset
        withByteCount { i32(0x80000000L or key.toLong()); tobject(uid = 43) }
    }

    @Test
    fun unknownClassIsSkippedByByteCount() {
        val data = rootBytes { withByteCount { u16(3); i32(1); i32(2) }; i32(777) }
        val s = stream(data)
        val m = s.readClass("BmnSomethingUnknown") as Map<*, *>
        assertEquals("BmnSomethingUnknown", m["@unresolved"])
        assertEquals(777, s.cursor.i32())
    }

    @Test
    fun backReferenceRespectsTagOffset() {
        val tagOffset = 100
        val s = stream(twoTaggedObjects(tagOffset), tagOffset)
        s.cursor.pointer = 26
        val second = s.readEntryObject("Ignored") as Map<*, *>
        assertEquals(43L, second["fUniqueID"])
    }

    @Test
    fun rowWiseVectorOfInt() {
        val data = rootBytes {
            withByteCount {
                u16(9)
                i32(2); i32(10); i32(20)
                i32(0)
                i32(1); i32(-3)
            }
        }
        val s = stream(data)
        val res = s.readSTLInClones("vector<int>", 3)
        assertEquals(listOf(listOf(10, 20), emptyList(), listOf(-3)), res)
        assertEquals(data.size, s.cursor.pointer)
    }
}
