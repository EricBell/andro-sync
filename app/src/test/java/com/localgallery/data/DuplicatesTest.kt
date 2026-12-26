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

    @Test
    fun `only videos of about the same length are grouped`() {
        fun item(name: String, durationMs: Long, video: Boolean = true) =
            MediaItem(name, 1, "content://$name", name, "DCIM/", "video/mp4", 1, 1, durationMs, video, MediaSyncState.SYNCED)

        val groups = sameLengthGroups(
            listOf(item("a", 15_001), item("b", 14_999), item("c", 20_000), item("photo", 15_000, video = false), item("d", 0), item("e", 0)),
        )

        assertEquals(listOf(listOf("b", "a")), groups.map { group -> group.map { it.displayName } })
    }
}
