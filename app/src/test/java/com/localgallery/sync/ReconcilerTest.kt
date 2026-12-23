package com.localgallery.sync

import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.remote.ManifestItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconcilerTest {

    private fun row(
        hash: String = "h1",
        name: String = "a.jpg",
        path: String = "DCIM/Camera/",
        state: MediaSyncState = MediaSyncState.SYNCED,
        updated: Long = 1_000,
        mediaStoreId: Long? = 1,
        deletedAt: Long? = null,
    ) = MediaEntity(hash, name, path, "image/jpeg", 10, 5, 5, mediaStoreId, state, updated, deletedAtMillis = deletedAt)

    private fun item(
        name: String = "a.jpg",
        path: String = "DCIM/Camera/",
        updated: Long = 1_000,
        deleted: Boolean = false,
    ) = ManifestItem(path, name, "image/jpeg", 10, 5, updated, deleted)

    private fun plan(rows: List<MediaEntity>, manifest: Map<String, ManifestItem>, allowDeletes: Boolean = true) =
        Reconciler.plan(rows, manifest, allowDeletes)

    private inline fun <reified T : SyncAction> single(actions: List<SyncAction>): T {
        assertEquals(actions.toString(), 1, actions.size)
        return actions.single() as T
    }

    @Test
    fun `local only file is uploaded`() {
        single<SyncAction.Upload>(plan(listOf(row(state = MediaSyncState.PENDING_UPLOAD)), emptyMap()))
    }

    @Test
    fun `remote only file is downloaded`() {
        val action = single<SyncAction.Download>(plan(emptyList(), mapOf("h1" to item())))
        assertEquals("DCIM/Camera/a.jpg", action.item.remotePath)
    }

    @Test
    fun `remote tombstone for a file we never had does nothing`() {
        assertTrue(plan(emptyList(), mapOf("h1" to item(deleted = true))).isEmpty())
    }

    @Test
    fun `identical file on both sides needs nothing`() {
        assertTrue(plan(listOf(row()), mapOf("h1" to item())).isEmpty())
    }

    @Test
    fun `new local file whose content the NAS already has is adopted without a transfer`() {
        single<SyncAction.MarkSynced>(plan(listOf(row(state = MediaSyncState.PENDING_UPLOAD)), mapOf("h1" to item())))
    }

    @Test
    fun `local move newer than the NAS is pushed to the NAS`() {
        val local = row(path = "Pictures/Trip/", state = MediaSyncState.PENDING_MOVE, updated = 2_000)
        single<SyncAction.MoveRemote>(plan(listOf(local), mapOf("h1" to item(updated = 1_000))))
    }

    @Test
    fun `remote move newer than a pending local move wins`() {
        val local = row(path = "Pictures/Trip/", state = MediaSyncState.PENDING_MOVE, updated = 1_000)
        single<SyncAction.MoveLocal>(plan(listOf(local), mapOf("h1" to item(path = "Pictures/Other/", updated = 2_000))))
    }

    @Test
    fun `a synced file whose NAS location changed is moved locally`() {
        val action = single<SyncAction.MoveLocal>(plan(listOf(row()), mapOf("h1" to item(path = "Pictures/New/", updated = 9_000))))
        assertEquals("Pictures/New/", action.item.relativePath)
    }

    @Test
    fun `a rename alone is a move`() {
        single<SyncAction.MoveLocal>(plan(listOf(row()), mapOf("h1" to item(name = "renamed.jpg", updated = 9_000))))
    }

    @Test
    fun `file deleted on the NAS is deleted locally`() {
        single<SyncAction.DeleteLocal>(plan(listOf(row()), mapOf("h1" to item(deleted = true, updated = 5_000))))
    }

    @Test
    fun `local edit newer than a remote delete is kept and re-uploaded`() {
        val local = row(state = MediaSyncState.PENDING_MOVE, updated = 9_000, path = "Pictures/")
        single<SyncAction.Upload>(plan(listOf(local), mapOf("h1" to item(deleted = true, updated = 5_000))))
    }

    @Test
    fun `file deleted locally is trashed on the NAS`() {
        val local = row(state = MediaSyncState.PENDING_DELETE, deletedAt = 3_000)
        single<SyncAction.TrashRemote>(plan(listOf(local), mapOf("h1" to item())))
    }

    @Test
    fun `file deleted locally that the NAS never had only becomes a tombstone`() {
        val local = row(state = MediaSyncState.PENDING_DELETE, deletedAt = 3_000)
        single<SyncAction.Tombstone>(plan(listOf(local), emptyMap()))
    }

    @Test
    fun `an interrupted local delete is finished`() {
        val local = row(state = MediaSyncState.DELETED_TOMBSTONE, deletedAt = 3_000, mediaStoreId = null)
        single<SyncAction.TrashRemote>(plan(listOf(local), mapOf("h1" to item(updated = 1_000))))
    }

    @Test
    fun `a file re-added on another device after we deleted it is downloaded again`() {
        val local = row(state = MediaSyncState.DELETED_TOMBSTONE, deletedAt = 3_000, mediaStoreId = null)
        single<SyncAction.Download>(plan(listOf(local), mapOf("h1" to item(updated = 8_000))))
    }

    @Test
    fun `a settled tombstone needs nothing`() {
        val local = row(state = MediaSyncState.DELETED_TOMBSTONE, deletedAt = 3_000, mediaStoreId = null)
        assertTrue(plan(listOf(local), mapOf("h1" to item(deleted = true, updated = 3_000))).isEmpty())
    }

    @Test
    fun `first sync mode drops every delete`() {
        val rows = listOf(
            row("h1"),
            row("h2", state = MediaSyncState.PENDING_DELETE, deletedAt = 1),
            row("h3", state = MediaSyncState.DELETED_TOMBSTONE, deletedAt = 1, mediaStoreId = null),
        )
        val manifest = mapOf("h1" to item(deleted = true), "h2" to item(), "h3" to item(updated = 0))

        val actions = plan(rows, manifest, allowDeletes = false)

        assertTrue(actions.toString(), actions.none { it.isDelete })
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `the plan is deterministic`() {
        val rows = listOf(row("b", state = MediaSyncState.PENDING_UPLOAD), row("a", state = MediaSyncState.PENDING_UPLOAD))
        assertEquals(listOf("a", "b"), plan(rows, emptyMap()).map { it.contentHash })
    }
}
