package com.localgallery.ui

import com.localgallery.data.Album
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaSyncState
import com.localgallery.ui.settings.FolderOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderOptionsTest {
    private val cover = MediaItem("h", 1, "content://x", "a.jpg", "DCIM/Camera/", "image/jpeg", 1, 1, 0, false, MediaSyncState.SYNCED)
    private fun album(path: String, count: Int) = Album(path, path.trimEnd('/').substringAfterLast('/'), count, cover)

    private val albums = listOf(album("DCIM/Camera/", 5), album("Pictures/Screenshots/", 2), album("Pictures/Trips/", 3), album("Download/", 1))

    @Test
    fun `nothing is ticked by default`() {
        assertTrue(FolderOptions.build(albums, emptySet()).none { it.checked })
    }

    @Test
    fun `a parent with several subfolders gets one entry for the whole tree`() {
        val group = FolderOptions.build(albums, emptySet()).single { it.isGroup }
        assertEquals("Pictures/", group.path)
        assertEquals(5, group.itemCount)
    }

    @Test
    fun `ticking a parent marks its subfolders as covered and locked`() {
        val rows = FolderOptions.build(albums, setOf("Pictures/"))
        val trips = rows.single { it.path == "Pictures/Trips/" }
        assertTrue(trips.checked)
        assertTrue(trips.coveredByParent)
        assertFalse(rows.single { it.path == "DCIM/Camera/" }.checked)
    }

    @Test
    fun `a saved folder with no photos right now stays listed so it can be unticked`() {
        val rows = FolderOptions.build(albums, setOf("Old/Stuff/"))
        val saved = rows.single { it.path == "Old/Stuff/" }
        assertTrue(saved.checked)
        assertEquals(0, saved.itemCount)
    }

    @Test
    fun `toggle adds and removes a folder`() {
        val on = FolderOptions.toggle(emptySet(), "DCIM/Camera/")
        assertEquals(setOf("DCIM/Camera/"), on)
        assertTrue(FolderOptions.toggle(on, "DCIM/Camera/").isEmpty())
    }

    @Test
    fun `ticking a parent replaces redundant subfolder entries`() {
        val result = FolderOptions.toggle(setOf("Pictures/Trips/", "DCIM/Camera/"), "Pictures/")
        assertEquals(setOf("Pictures/", "DCIM/Camera/"), result)
    }
}
