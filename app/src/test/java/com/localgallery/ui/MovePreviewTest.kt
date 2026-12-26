package com.localgallery.ui

import com.localgallery.data.MoveSide
import com.localgallery.sync.PendingMove
import com.localgallery.ui.gallery.groupMoves
import org.junit.Assert.assertEquals
import org.junit.Test

class MovePreviewTest {
    private fun move(name: String, to: String = "Pictures/Trip/", toName: String = name, side: MoveSide = MoveSide.DEVICE) =
        PendingMove(name, side, "DCIM/Camera/", name, to, toName)

    @Test
    fun `moves are grouped by side and folders, biggest group first`() {
        val groups = groupMoves(
            listOf(move("z.jpg", side = MoveSide.NAS), move("b.jpg"), move("a.jpg"), move("c.jpg", "DCIM/Camera/", "d.jpg")),
        )

        assertEquals("DCIM/Camera/ → Pictures/Trip/", groups[0].title)
        assertEquals("On this device · 2 files", groups[0].subtitle)
        assertEquals(listOf("a.jpg", "b.jpg"), groups[0].files)
        val renamed = groups.single { it.from == it.to }
        assertEquals("Renamed in DCIM/Camera/", renamed.title)
        assertEquals(listOf("c.jpg → d.jpg"), renamed.files)
        assertEquals("On the NAS · 1 file", groups.single { it.side == MoveSide.NAS }.subtitle)
    }
}
