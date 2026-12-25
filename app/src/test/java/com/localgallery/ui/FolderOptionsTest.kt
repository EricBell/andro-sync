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

    private val onNas = mapOf("DCIM/Camera/" to 40, "DCIM/Vacation/" to 7, "Movies/" to 2)

    @Test
    fun `NAS and device folders are merged, each listed once with both counts`() {
        val rows = FolderOptions.build(albums, emptySet(), onNas)
        val camera = rows.single { it.path == "DCIM/Camera/" }
        assertEquals(5, camera.itemCount)
        assertEquals(40, camera.nasCount)
        assertEquals("5 on device\n40 on NAS", camera.countLabel)
        assertEquals("7 on NAS", rows.single { it.path == "DCIM/Vacation/" }.countLabel)
        assertEquals("1 on device", rows.single { it.path == "Download/" }.countLabel)
    }

    @Test
    fun `an empty device can tick NAS folders, including a whole tree`() {
        val rows = FolderOptions.build(emptyList(), setOf("DCIM/"), onNas)
        val group = rows.single { it.isGroup }
        assertEquals("DCIM/", group.path)
        assertEquals(47, group.nasCount)
        assertTrue(rows.single { it.path == "DCIM/Vacation/" }.coveredByParent)
    }

    @Test
    fun `all subfolders counts across the device and the NAS`() {
        val rows = FolderOptions.build(albums, emptySet(), mapOf("Pictures/Old/" to 4))
        val group = rows.single { it.isGroup && it.path == "Pictures/" }
        assertEquals(5, group.itemCount)
        assertEquals(4, group.nasCount)
    }

    @Test
    fun `without a NAS list the rows show device counts only`() {
        val camera = FolderOptions.build(albums, emptySet()).single { it.path == "DCIM/Camera/" }
        assertEquals("5", camera.countLabel)
    }

    @Test
    fun `select all keeps other ticks and drops folders covered by a parent`() {
        val result = FolderOptions.selectAll(setOf("Download/", "DCIM/"), onNas.keys)
        assertEquals(setOf("Download/", "DCIM/", "Movies/"), result)
    }

    private fun selectAllOf(albumList: List<Album>, nas: Map<String, Int>?): List<com.localgallery.ui.settings.FolderOption> {
        val listed = FolderOptions.build(albumList, emptySet(), nas).map { it.path }
        return FolderOptions.build(albumList, FolderOptions.selectAll(emptySet(), listed), nas)
    }

    @Test
    fun `select all ticks every row for device folders, NAS folders and both`() {
        assertTrue(FolderOptions.allSelected(selectAllOf(albums, null)))
        assertTrue(FolderOptions.allSelected(selectAllOf(emptyList(), onNas)))
        assertTrue(FolderOptions.allSelected(selectAllOf(albums, onNas)))
    }

    @Test
    fun `select all stores a parent once, not its subfolders`() {
        val result = FolderOptions.selectAll(emptySet(), listOf("DCIM/", "DCIM/Camera/", "Movies/"))
        assertEquals(setOf("DCIM/", "Movies/"), result)
    }

    @Test
    fun `not all selected when a row is unticked or nothing is listed`() {
        assertFalse(FolderOptions.allSelected(FolderOptions.build(albums, setOf("Pictures/"))))
        assertFalse(FolderOptions.allSelected(emptyList()))
    }
}
