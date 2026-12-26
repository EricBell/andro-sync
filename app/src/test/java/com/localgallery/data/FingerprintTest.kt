package com.localgallery.data

import com.localgallery.data.local.FingerprintStore
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A frame with detail in it; [shift] brightens it evenly, so two shifts differ by exactly that much. */
fun testFrame(pattern: Int, shift: Int = 0) =
    ByteArray(FRAME_SIDE * FRAME_SIDE) { (((it * pattern) % 200) + shift).toByte() }

fun testPrint(pattern: Int, shift: Int = 0, aspect: Float = 1.78f) = Fingerprint(aspect, List(5) { testFrame(pattern, shift) })

class FingerprintTest {
    @Test
    fun `slightly different frames match and different pictures or shapes do not`() {
        assertEquals(3.0, testPrint(7).difference(testPrint(7, shift = 3))!!, 0.001)
        assertTrue(testPrint(7).difference(testPrint(13))!! > SAME_PICTURE_LIMIT)
        assertNull(testPrint(7).difference(testPrint(7, aspect = 0.56f)))
    }

    @Test
    fun `one differing frame is enough to tell videos apart`() {
        val other = Fingerprint(1.78f, List(4) { testFrame(7) } + testFrame(13))

        assertTrue(testPrint(7).difference(other)!! > SAME_PICTURE_LIMIT)
    }

    @Test
    fun `flat frames are not evidence`() {
        assertFalse(Fingerprint(1f, List(5) { ByteArray(FRAME_SIDE * FRAME_SIDE) }).isUsable)
        assertTrue(testPrint(7).isUsable)
    }

    @Test
    fun `a chain of near matches does not join pictures that differ`() {
        val groups = matchGroups(listOf(0, 8, 16)) { a, b -> kotlin.math.abs(a - b).toDouble() }

        assertEquals(listOf(listOf(0, 8)), groups.map { it.members })
        assertEquals(8.0, groups.single().difference, 0.0)
    }

    @Test
    fun `fingerprints are remembered and damaged lines ignored`() {
        val file = File.createTempFile("prints", ".txt").apply { delete() }
        try {
            FingerprintStore(file).put("abc", testPrint(7))
            file.appendText("def\t1.0\t!!!\nhalf")

            val read = FingerprintStore(file)

            assertArrayEquals(testFrame(7), read.get("abc")!!.frames.first())
            assertNull(read.get("def"))
        } finally {
            file.delete()
        }
    }
}
