package com.localgallery.data

import com.localgallery.data.local.DeleteResult
import com.localgallery.data.local.MediaSyncState
import com.localgallery.sync.Hasher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DuplicatesTest {
    private val dao = FakeMediaDao()
    private val source = FakeMediaStoreSource()

    private fun TestScope.repo() = GalleryRepository(
        dao = dao,
        mediaStore = source,
        hasher = Hasher(),
        clock = { 10_000L },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
    )

    private val content = ByteArray(300_000) { (it % 251).toByte() }

    private fun add(id: Long, path: String, bytes: ByteArray = content) {
        source.files += FakeFile(id, "clip.mp4", path, bytes.copyOf(), isVideo = true)
    }

    private fun row() = dao.table.value.values.single()

    @Test
    fun `identical copies are removed and the shown one keeps its record untouched`() = runTest {
        add(1, "DCIM/Camera/")
        add(2, "Movies/Copy/")
        add(3, "Download/")
        val repo = repo()
        repo.refresh()
        val before = row()

        val found = repo.findDuplicates()
        val outcome = repo.removeDuplicates(found.extras)
        repo.refresh()

        assertEquals(2, outcome.removed)
        assertEquals(listOf(before.mediaStoreId), source.files.map { it.id })
        assertEquals(before, row())
        assertEquals(MediaSyncState.PENDING_UPLOAD, row().syncState)
    }

    @Test
    fun `files that differ only in the middle are not duplicates`() = runTest {
        add(1, "DCIM/Camera/")
        add(2, "Movies/Copy/", content.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        val repo = repo()
        repo.refresh()

        assertTrue(repo.findDuplicates().extras.isEmpty())
    }

    @Test
    fun `nothing is removed if the kept copy changed or vanished after the check`() = runTest {
        add(1, "DCIM/Camera/")
        add(2, "Movies/Copy/")
        val repo = repo()
        repo.refresh()
        val found = repo.findDuplicates()
        source.files.removeAll { it.id == found.extras.single().keptMediaStoreId }

        val outcome = repo.removeDuplicates(found.extras)

        assertEquals(0, outcome.removed)
        assertEquals(1, outcome.skipped)
        assertEquals(1, source.files.size)
    }

    @Test
    fun `a copy Android must approve is returned and left in place`() = runTest {
        add(1, "DCIM/Camera/")
        add(2, "Movies/Copy/")
        val repo = repo()
        repo.refresh()
        val found = repo.findDuplicates()
        source.deleteResult = DeleteResult.NeedsUserConfirmation

        val outcome = repo.removeDuplicates(found.extras)

        assertEquals(1, outcome.needsApproval.size)
        assertEquals(2, source.files.size)
    }

    @Test
    fun `nothing is compared when Android would hide location data`() = runTest {
        add(1, "DCIM/Camera/")
        add(2, "Movies/Copy/")
        val repo = repo()
        repo.refresh()
        source.originalsReadable = false

        val found = repo.findDuplicates()

        assertFalse(found.allowed)
        assertTrue(found.extras.isEmpty())
    }

    private fun item(id: Long, durationMs: Long, video: Boolean = true, size: Long = 100) = MediaItem(
        "h$id", id, "content://$id", "$id", "DCIM/", "video/mp4", size, 1, durationMs, video, MediaSyncState.SYNCED,
    )

    @Test
    fun `likely duplicates need the same length and the same picture`() = runTest {
        source.pictures[1] = testPrint(7)
        source.pictures[2] = testPrint(7, shift = 2)
        source.pictures[3] = testPrint(13) // same length, different picture
        source.pictures[4] = testPrint(7) // same picture, different length
        val items = listOf(item(1, 65_000), item(2, 65_100), item(3, 65_000), item(4, 90_000), item(5, 65_000, video = false))

        val found = repo().likelyDuplicates(items)

        assertEquals(listOf(listOf("h1", "h2")), found.map { group -> group.members.map { it.contentHash } })
    }

    @Test
    fun `checking a selection says which match, which differ and which cannot be told`() = runTest {
        source.pictures[1] = testPrint(7)
        source.pictures[2] = testPrint(13)
        source.pictures[3] = testPrint(7, shift = 1)
        val items = listOf(item(1, 65_000), item(2, 65_000), item(3, 65_000), item(4, 65_000))

        val check = repo().checkSelection(items)

        assertEquals(listOf(listOf("h1", "h3")), check.same)
        assertEquals(setOf("h4"), check.unknown)
    }

    @Test
    fun `a video is examined only once`() = runTest {
        source.pictures[1] = testPrint(7)
        source.pictures[2] = testPrint(7)
        val repo = repo()

        repo.checkSelection(listOf(item(1, 65_000), item(2, 65_000)))
        repo.checkSelection(listOf(item(1, 65_000), item(2, 65_000)))

        assertEquals(2, source.examined)
    }

    @Test
    fun `closest matches come first, then the most space`() {
        fun match(id: Long, difference: Double, size: Long) =
            Match(listOf(item(id, 1, size = size), item(id + 100, 1, size = size)), difference)

        val sorted = sortMatches(listOf(match(1, 4.0, 900), match(2, 0.2, 10), match(3, 0.9, 500)))

        assertEquals(listOf("h3", "h2", "h1"), sorted.map { it.members.first().contentHash })
    }
}
