package com.localgallery.data

import com.localgallery.data.local.MediaSyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveTargetsTest {
    private fun item(video: Boolean) = MediaItem(
        contentHash = "h", mediaStoreId = 1, uri = "u", displayName = "a", relativePath = "DCIM/Camera/",
        mimeType = if (video) "video/mp4" else "image/jpeg", sizeBytes = 1, dateTakenMillis = 1, durationMs = 0,
        isVideo = video, syncState = MediaSyncState.SYNCED,
    )

    @Test
    fun `photos may go to DCIM and Pictures, videos also to Movies`() {
        assertEquals(listOf("DCIM/", "Pictures/"), MoveTargets.allowedRoots(listOf(item(false))))
        assertEquals(listOf("DCIM/", "Movies/", "Pictures/"), MoveTargets.allowedRoots(listOf(item(true))))
    }

    @Test
    fun `a mixed selection gets only the folders both kinds may use`() {
        assertEquals(listOf("DCIM/", "Pictures/"), MoveTargets.allowedRoots(listOf(item(false), item(true))))
        assertTrue(MoveTargets.allowedRoots(emptyList()).isEmpty())
    }

    @Test
    fun `isAllowed checks the top-level folder`() {
        val roots = listOf("DCIM/", "Pictures/")
        assertTrue(MoveTargets.isAllowed("Pictures/Trips/", roots))
        assertFalse(MoveTargets.isAllowed("Download/", roots))
        assertFalse(MoveTargets.isAllowed("Movies/", roots))
    }

    @Test
    fun `normalize cleans a typed folder and adds the trailing slash`() {
        assertEquals("Pictures/Trips/", MoveTargets.normalize("Pictures/Trips"))
        assertEquals("Pictures/Trips/2026/", MoveTargets.normalize("  Pictures\\Trips//2026/ "))
    }

    @Test
    fun `normalize rejects empty names, dot parts and characters Android refuses`() {
        assertNull(MoveTargets.normalize("  "))
        assertNull(MoveTargets.normalize("Pictures/../Download"))
        assertNull(MoveTargets.normalize("Pictures/a:b"))
        assertNull(MoveTargets.normalize("Pictures/what?"))
    }

    @Test
    fun `a free name is kept`() {
        assertEquals("a.jpg", MoveTargets.uniqueName("a.jpg", setOf("b.jpg")))
    }

    @Test
    fun `a taken name gets a numeric suffix before the extension`() {
        assertEquals("a (1).jpg", MoveTargets.uniqueName("a.jpg", setOf("a.jpg")))
        assertEquals("a (2).jpg", MoveTargets.uniqueName("a.jpg", setOf("a.jpg", "a (1).jpg")))
    }

    @Test
    fun `names are compared ignoring case and work without an extension`() {
        assertEquals("A (1).JPG", MoveTargets.uniqueName("A.JPG", setOf("a.jpg")))
        assertEquals("notes (1)", MoveTargets.uniqueName("notes", setOf("notes")))
    }
}
