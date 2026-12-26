package com.localgallery.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class MoveApprovalsTest {
    @Test
    fun `approvals survive a restart until they are removed`() {
        val file = File.createTempFile("approvals", ".txt").apply { delete(); deleteOnExit() }
        val a = MoveKey("h1", MoveSide.DEVICE, "Pictures/Trip/a b.jpg")
        val b = MoveKey("h2", MoveSide.NAS, "Pictures/Trip/c.jpg")

        MoveApprovals(file).add(listOf(a, b))
        assertEquals(setOf(a, b), MoveApprovals(file).all())

        MoveApprovals(file).remove(listOf(a))
        assertEquals(setOf(b), MoveApprovals(file).all())
    }
}
