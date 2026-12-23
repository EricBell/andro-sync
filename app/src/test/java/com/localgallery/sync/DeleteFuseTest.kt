package com.localgallery.sync

import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaSyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteFuseTest {
    private fun delete(n: Int): SyncAction {
        val row = MediaEntity("h$n", "f$n.jpg", "DCIM/", "image/jpeg", 1, 1, 1, n.toLong(), MediaSyncState.PENDING_DELETE, 1)
        return SyncAction.Tombstone(row) // any action works: the fuse only looks at hashes and counts
    }

    private fun deletes(count: Int) = (1..count).map(::delete)

    @Test
    fun `ten deletes in a big library pass`() {
        val result = DeleteFuse.apply(deletes(10), libraryCount = 1_000)
        assertEquals(10, result.allowed.size)
        assertTrue(result.held.isEmpty())
    }

    @Test
    fun `eleven deletes trip the file limit even in a huge library`() {
        val result = DeleteFuse.apply(deletes(11), libraryCount = 100_000)
        assertTrue(result.allowed.isEmpty())
        assertEquals(11, result.held.size)
    }

    @Test
    fun `more than ten percent of the library trips the fuse`() {
        val result = DeleteFuse.apply(deletes(3), libraryCount = 20) // 15%
        assertTrue(result.allowed.isEmpty())
        assertEquals(3, result.held.size)
    }

    @Test
    fun `exactly ten percent passes`() {
        val result = DeleteFuse.apply(deletes(2), libraryCount = 20)
        assertEquals(2, result.allowed.size)
    }

    @Test
    fun `no deletes never trips`() {
        assertTrue(DeleteFuse.apply(emptyList(), libraryCount = 0).held.isEmpty())
    }

    @Test
    fun `approved deletes run and the rest stay held`() {
        val all = deletes(13)
        val result = DeleteFuse.apply(all, libraryCount = 1_000, approved = setOf("h1", "h2"))
        assertEquals(listOf("h1", "h2"), result.allowed.map { it.contentHash })
        assertEquals(11, result.held.size)
    }

    @Test
    fun `approving everything that was shown lets them all run`() {
        val all = deletes(12)
        val result = DeleteFuse.apply(all, libraryCount = 1_000, approved = all.map { it.contentHash }.toSet())
        assertEquals(12, result.allowed.size)
        assertTrue(result.held.isEmpty())
    }

    @Test
    fun `a stale approval does not excuse new deletes`() {
        val result = DeleteFuse.apply(deletes(12), libraryCount = 1_000, approved = setOf("someone-else"))
        assertTrue(result.allowed.isEmpty())
    }
}
