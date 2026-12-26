package com.localgallery.ui

import com.localgallery.data.Album
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.prefs.AlbumSort
import com.localgallery.ui.folders.jumpIndex
import com.localgallery.ui.folders.parentLabels
import com.localgallery.ui.folders.sortAlbums
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumSortingTest {
    private val cover = MediaItem("h", 1, "content://x", "a.jpg", "DCIM/Camera/", "image/jpeg", 1, 1, 0, false, MediaSyncState.SYNCED)

    private fun album(path: String, created: Long = 0) =
        Album(path, path.trimEnd('/').substringAfterLast('/'), 1, cover, created)

    private fun names(albums: List<Album>) = albums.map { it.name }

    @Test
    fun `by name ignores case and orders numbers by value`() {
        val albums = listOf(album("Pictures/Trip 10/"), album("Pictures/zoo/"), album("Pictures/Trip 2/"), album("DCIM/Camera/"))

        assertEquals(listOf("Camera", "Trip 2", "Trip 10", "zoo"), names(sortAlbums(albums, AlbumSort.NAME)))
    }

    @Test
    fun `by date created puts the newest album first`() {
        val albums = listOf(album("Pictures/Old/", 10), album("Pictures/New/", 30), album("Pictures/Mid/", 20))

        assertEquals(listOf("New", "Mid", "Old"), names(sortAlbums(albums, AlbumSort.CREATED)))
    }

    @Test
    fun `equal names and dates are ordered by path`() {
        val albums = listOf(album("Pictures/Family/", 5), album("DCIM/Family/", 5))

        for (sort in AlbumSort.entries) {
            assertEquals(listOf("DCIM/Family/", "Pictures/Family/"), sortAlbums(albums, sort).map { it.relativePath })
        }
    }

    @Test
    fun `jumping finds the first name starting with the text`() {
        val albums = listOf(album("Pictures/Ascot/"), album("Pictures/Scans/"), album("Pictures/Screenshots/"))

        assertEquals(1, jumpIndex(albums, "sc"))
        assertEquals(2, jumpIndex(albums, "SCR"))
        assertEquals(-1, jumpIndex(albums, "cot"))
        assertEquals(-1, jumpIndex(albums, ""))
    }

    @Test
    fun `only albums that share a name get a parent label`() {
        val albums = listOf(album("DCIM/Family/"), album("Pictures/family/"), album("Family/"), album("DCIM/Camera/"))

        assertEquals(
            mapOf("DCIM/Family/" to "DCIM", "Pictures/family/" to "Pictures", "Family/" to "Top level"),
            parentLabels(albums),
        )
    }
}
