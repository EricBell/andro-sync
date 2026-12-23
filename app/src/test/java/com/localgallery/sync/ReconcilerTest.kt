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

    private fun plan(
        rows: List<MediaEntity>,
        manifest: Map<String, ManifestItem>,
        allowDeletes: Boolean = true,
        scope: SyncScope = SyncScope.all(),
    ) = Reconciler.plan(rows, manifest, allowDeletes, scope)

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

    // ---- folder scope ----

    private val camera = SyncScope.of(listOf("DCIM/Camera/"))

    @Test
    fun `scope - nothing selected plans nothing at all`() {
        val rows = listOf(row(hash = "a", state = MediaSyncState.PENDING_UPLOAD), row(hash = "b", state = MediaSyncState.PENDING_DELETE))
        assertTrue(plan(rows, mapOf("c" to item(name = "c.jpg")), scope = SyncScope.of(emptyList())).isEmpty())
    }

    @Test
    fun `scope - only files in selected folders are uploaded`() {
        val rows = listOf(
            row(hash = "in", path = "DCIM/Camera/", state = MediaSyncState.PENDING_UPLOAD),
            row(hash = "out", path = "Pictures/Screenshots/", state = MediaSyncState.PENDING_UPLOAD),
        )
        val actions = plan(rows, emptyMap(), scope = camera)
        assertEquals(listOf("in"), actions.map { (it as SyncAction.Upload).row.contentHash })
    }

    @Test
    fun `scope - NAS items in other folders are not downloaded`() {
        val manifest = mapOf("in" to item(name = "in.jpg"), "out" to item(name = "out.jpg", path = "Pictures/Screenshots/"))
        val actions = plan(emptyList(), manifest, scope = camera)
        assertEquals(listOf("in.jpg"), actions.map { (it as SyncAction.Download).item.displayName })
    }

    @Test
    fun `scope - a NAS delete of a file in an unselected folder never touches the phone`() {
        val local = row(path = "Pictures/Screenshots/")
        assertTrue(plan(listOf(local), mapOf("h1" to item(path = "Pictures/Screenshots/", deleted = true, updated = 9_000)), scope = camera).isEmpty())
    }

    @Test
    fun `scope - a local delete in an unselected folder never trashes the NAS copy`() {
        val local = row(path = "Pictures/Screenshots/", state = MediaSyncState.PENDING_DELETE, deletedAt = 2_000)
        assertTrue(plan(listOf(local), mapOf("h1" to item(path = "Pictures/Screenshots/")), scope = camera).isEmpty())
    }

    @Test
    fun `scope - moving a file out of a synced folder is not a delete and leaves the NAS copy alone`() {
        val moved = row(path = "Pictures/Private/", state = MediaSyncState.PENDING_MOVE, updated = 5_000)
        assertTrue(plan(listOf(moved), mapOf("h1" to item(path = "DCIM/Camera/")), scope = camera).isEmpty())
    }

    @Test
    fun `scope - moving a file into a synced folder moves the NAS copy there without a transfer`() {
        val moved = row(path = "DCIM/Camera/", state = MediaSyncState.PENDING_MOVE, updated = 5_000)
        val actions = plan(listOf(moved), mapOf("h1" to item(path = "Pictures/Private/", updated = 1_000)), scope = camera)
        single<SyncAction.MoveRemote>(actions)
    }

    @Test
    fun `scope - a remote move to an unselected folder does not drag the local file along`() {
        val local = row(path = "DCIM/Camera/")
        assertTrue(plan(listOf(local), mapOf("h1" to item(path = "Pictures/Private/", updated = 9_000)), scope = camera).isEmpty())
    }

    @Test
    fun `scope - a subfolder of a selected folder is included`() {
        val deep = row(path = "DCIM/Camera/2024/", state = MediaSyncState.PENDING_UPLOAD)
        single<SyncAction.Upload>(plan(listOf(deep), emptyMap(), scope = camera))
    }
}
