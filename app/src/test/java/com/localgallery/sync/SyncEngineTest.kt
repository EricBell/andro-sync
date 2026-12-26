package com.localgallery.sync

import com.localgallery.data.FakeFile
import com.localgallery.data.FakeMediaDao
import com.localgallery.data.FakeMediaStoreSource
import com.localgallery.data.GalleryRepository
import com.localgallery.data.MoveSide
import com.localgallery.data.local.DeleteResult
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.remote.ManifestCodec
import com.localgallery.data.remote.ManifestDto
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.ManifestItem
import java.io.ByteArrayInputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy

/** A phone: fake MediaStore + fake Room, wired to the real repository and engine. */
@OptIn(ExperimentalCoroutinesApi::class)
private class Phone(scope: TestScope, val clock: () -> Long) {
    val dao = FakeMediaDao()
    val source = FakeMediaStoreSource()
    val log = SyncLog(clock = clock)
    private val dispatcher = UnconfinedTestDispatcher(scope.testScheduler)
    val repository = GalleryRepository(dao, source, Hasher(), clock, dispatcher, dispatcher)
    val engine = SyncEngine(dao, repository, source, Hasher(), log, clock, dispatcher)

    suspend fun sync(nas: FakeNas, options: SyncOptions = SyncOptions()): SyncOutcome = engine.run(nas, options)

    fun rows(): List<MediaEntity> = dao.table.value.values.toList()
    fun row(name: String): MediaEntity = rows().single { it.displayName == name }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SyncEngineTest {
    private var now = 10_000L
    private val nas = FakeNas()

    private fun TestScope.phone() = Phone(this) { now }

    private fun bytes(seed: Int, size: Int = 2_000) = ByteArray(size) { i -> (i * seed + seed).toByte() }
    private fun fastHash(b: ByteArray) = Hasher().fastHash(ByteArraySource(b))
    private fun fullHash(b: ByteArray) = Hasher().fullHash(ByteArrayInputStream(b))

    private var nextId = 1L

    private fun Phone.addFile(name: String, seed: Int, path: String = "DCIM/Camera/"): FakeFile {
        val file = FakeFile(nextId++, name, path, bytes(seed))
        source.files += file
        return file
    }

    /** A library of [n] photos, each with unique content. */
    private fun Phone.library(n: Int): List<FakeFile> = (1..n).map { addFile("IMG_$it.jpg", seed = it + 1) }

    private fun completed(outcome: SyncOutcome) = outcome as SyncOutcome.Completed

    /** Puts a photo on the NAS as another device would have, and returns its hash. */
    private fun remotePhoto(name: String, seed: Int, path: String = "DCIM/Camera/", updated: Long = 5_000): String {
        val content = bytes(seed)
        val hash = fastHash(content)
        nas.files[path + name] = content
        val current = nas.manifest
        nas.manifest = ManifestDto(
            current.revision + 1,
            updated,
            current.items + (hash to ManifestItem(path, name, "image/jpeg", content.size.toLong(), 5_000, updated, false, fullHash(content))),
        )
        return hash
    }

    // ---- the nine required behaviours (CLAUDE.md "Testing Rules") ----

    @Test
    fun `1 new local photo is uploaded, listed in the manifest and marked synced`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.uploaded)
        assertEquals(listOf("DCIM/Camera/a.jpg"), nas.mediaPuts)
        assertArrayEquals(file.content, nas.files["DCIM/Camera/a.jpg"])
        val item = nas.manifest.items.getValue(fastHash(file.content))
        assertEquals("DCIM/Camera/", item.relativePath)
        assertEquals(fullHash(file.content), item.sha256)
        assertFalse(item.isDeleted)
        assertEquals(1L, nas.manifest.revision)
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
    }

    @Test
    fun `2 new remote photo is downloaded into MediaStore and marked synced`() = runTest {
        val phone = phone()
        val hash = remotePhoto("r.jpg", seed = 7)

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.downloaded)
        assertEquals(listOf("DCIM/Camera/r.jpg"), phone.source.created)
        assertArrayEquals(bytes(7), phone.source.files.single().content)
        assertEquals(listOf("DCIM/Camera/r.jpg"), nas.mediaGets)
        val row = phone.dao.table.value.getValue(hash)
        assertEquals(MediaSyncState.SYNCED, row.syncState)
        assertNotNull(row.mediaStoreId)
        assertTrue(nas.mediaPuts.isEmpty())
    }

    @Test
    fun `3 a local move reaches the NAS as a MOVE without uploading the file again`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        val putsBefore = nas.mediaPuts.size
        now += 1_000
        file.path = "Pictures/Trip/"

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.movedOnNas)
        assertEquals(listOf("DCIM/Camera/a.jpg -> Pictures/Trip/a.jpg"), nas.moves)
        assertEquals(putsBefore, nas.mediaPuts.size)
        assertTrue(nas.mediaGets.isEmpty())
        assertEquals("Pictures/Trip/", nas.manifest.items.values.single().relativePath)
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
    }

    @Test
    fun `4 a remote move reaches the phone as a local move without downloading the file`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        val hash = fastHash(file.content)
        // Another device moved it on the NAS later.
        val item = nas.manifest.items.getValue(hash)
        nas.files["Pictures/Trip/a.jpg"] = nas.files.remove("DCIM/Camera/a.jpg")!!
        nas.manifest = nas.manifest.copy(
            revision = 2,
            items = mapOf(hash to item.copy(relativePath = "Pictures/Trip/", updatedAtMillis = item.updatedAtMillis + 5_000)),
        )
        now += 10_000

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.movedLocally)
        assertEquals(listOf("DCIM/Camera/a.jpg -> Pictures/Trip/a.jpg"), phone.source.moves)
        assertTrue(nas.mediaGets.isEmpty())
        assertEquals("Pictures/Trip/", file.path)
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
        assertTrue(phone.source.created.isEmpty())
    }

    @Test
    fun `5 a local delete moves the NAS copy to trash and writes a tombstone`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        val victim = files.first()
        phone.source.files.remove(victim)
        now += 1_000

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.trashedOnNas)
        assertEquals(listOf("DCIM/Camera/${victim.name}"), nas.trashes)
        assertTrue(nas.files.containsKey(".trash/DCIM/Camera/${victim.name}"))
        assertFalse(nas.files.containsKey("DCIM/Camera/${victim.name}"))
        val hash = fastHash(victim.content)
        assertTrue(nas.manifest.items.getValue(hash).isDeleted)
        val row = phone.dao.table.value.getValue(hash)
        assertEquals(MediaSyncState.DELETED_TOMBSTONE, row.syncState)
        assertNotNull(row.deletedAtMillis)
        assertTrue(result.heldDeletes.isEmpty())
    }

    @Test
    fun `6 a remote delete removes the local copy and keeps a tombstone`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        val victim = files[3]
        val hash = fastHash(victim.content)
        nas.manifest = nas.manifest.copy(
            revision = 2,
            items = nas.manifest.items + (hash to nas.manifest.items.getValue(hash).copy(isDeleted = true, updatedAtMillis = 50_000)),
        )
        now += 100_000

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.deletedLocally)
        assertEquals(listOf("DCIM/Camera/${victim.name}"), phone.source.deleted)
        assertEquals(19, phone.source.files.size)
        val row = phone.dao.table.value.getValue(hash)
        assertEquals(MediaSyncState.DELETED_TOMBSTONE, row.syncState)
        assertNull(row.mediaStoreId)
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `7a conflict - the newer local move wins`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        val hash = fastHash(file.content)
        nas.files["Pictures/Remote/a.jpg"] = nas.files.remove("DCIM/Camera/a.jpg")!!
        nas.manifest = nas.manifest.copy(
            items = mapOf(hash to nas.manifest.items.getValue(hash).copy(relativePath = "Pictures/Remote/", updatedAtMillis = 12_000)),
        )
        now = 20_000 // the local move happens after the remote one
        file.path = "Pictures/Local/"

        phone.sync(nas)

        assertEquals("Pictures/Local/", nas.manifest.items.getValue(hash).relativePath)
        assertTrue(nas.files.containsKey("Pictures/Local/a.jpg"))
        assertTrue(phone.source.moves.isEmpty())
    }

    @Test
    fun `7b conflict - the newer remote move wins`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        val hash = fastHash(file.content)
        now = 15_000
        file.path = "Pictures/Local/"
        nas.files["Pictures/Remote/a.jpg"] = nas.files.remove("DCIM/Camera/a.jpg")!!
        nas.manifest = nas.manifest.copy(
            items = mapOf(hash to nas.manifest.items.getValue(hash).copy(relativePath = "Pictures/Remote/", updatedAtMillis = 40_000)),
        )

        phone.sync(nas)

        assertEquals("Pictures/Remote/", file.path)
        assertEquals(listOf("Pictures/Local/a.jpg -> Pictures/Remote/a.jpg"), phone.source.moves)
        assertTrue(nas.moves.isEmpty())
    }

    @Test
    fun `8a safety fuse holds more than ten deletes and deletes nothing`() = runTest {
        val phone = phone()
        val files = phone.library(150)
        phone.sync(nas)
        files.take(11).forEach { phone.source.files.remove(it) }
        now += 1_000

        val result = completed(phone.sync(nas))

        assertEquals(11, result.heldDeletes.size)
        assertTrue(result.heldDeletes.all { it.direction == DeleteDirection.REMOTE })
        assertTrue(nas.trashes.isEmpty())
        assertEquals(0, result.summary.trashedOnNas)
        assertEquals(11, phone.rows().count { it.syncState == MediaSyncState.PENDING_DELETE })
        assertTrue(nas.manifest.items.values.none { it.isDeleted })
        assertTrue(phone.log.entries.value.any { it.message.contains("Safety fuse") })
    }

    @Test
    fun `8b safety fuse holds deletes above ten percent of the library`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        files.take(3).forEach { phone.source.files.remove(it) } // 15%
        now += 1_000

        val result = completed(phone.sync(nas))

        assertEquals(3, result.heldDeletes.size)
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `8c the fuse also holds remote deletes headed for this phone`() = runTest {
        val phone = phone()
        val files = phone.library(40)
        phone.sync(nas)
        val victims = files.take(5).map { fastHash(it.content) } // 12.5%
        nas.manifest = nas.manifest.copy(
            revision = 2,
            items = nas.manifest.items.mapValues { (h, it) -> if (h in victims) it.copy(isDeleted = true, updatedAtMillis = 90_000) else it },
        )
        now += 200_000

        val result = completed(phone.sync(nas))

        assertEquals(5, result.heldDeletes.size)
        assertTrue(result.heldDeletes.all { it.direction == DeleteDirection.LOCAL })
        assertEquals(40, phone.source.files.size)
        assertTrue(phone.source.deleted.isEmpty())
    }

    @Test
    fun `8d confirmed deletes run, and the rest of the sync was not blocked`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        files.take(3).forEach { phone.source.files.remove(it) }
        phone.addFile("new.jpg", seed = 99) // an upload alongside the held deletes
        now += 1_000

        val held = completed(phone.sync(nas))
        assertEquals(3, held.heldDeletes.size)
        assertEquals(1, held.summary.uploaded) // not blocked by the fuse

        val approved = held.heldDeletes.map { it.contentHash }.toSet()
        val result = completed(phone.sync(nas, SyncOptions(approvedDeletes = approved)))

        assertEquals(3, result.summary.trashedOnNas)
        assertTrue(result.heldDeletes.isEmpty())
        assertEquals(3, nas.trashes.size)
    }

    @Test
    fun `9a offline keeps pending uploads and deletes untouched`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        phone.source.files.remove(files.first())
        phone.addFile("new.jpg", seed = 99)
        nas.reachable = false
        now += 1_000

        val outcome = phone.sync(nas)

        assertEquals(SyncOutcome.Offline, outcome)
        // Offline returns before doing anything: no errors, no NAS calls, nothing lost or half-changed.
        assertEquals(20, phone.rows().count { it.syncState == MediaSyncState.SYNCED })
        assertEquals(20, phone.rows().size)
        assertEquals(20, phone.source.files.size) // 19 old photos + the new one are still on the phone
        assertTrue(nas.trashes.isEmpty())
        assertTrue(phone.source.deleted.isEmpty())

        nas.reachable = true
        val later = completed(phone.sync(nas))
        assertEquals(1, later.summary.uploaded)
        assertEquals(1, later.summary.trashedOnNas)
    }

    @Test
    fun `9b losing the connection mid-sync keeps finished work and finishes the rest later`() = runTest {
        val phone = phone()
        phone.library(5)
        nas.dropAfterTransfers = 2

        assertTrue(phone.sync(nas) is SyncOutcome.Interrupted)
        assertEquals(2, phone.rows().count { it.syncState == MediaSyncState.SYNCED })
        assertEquals(3, phone.rows().count { it.syncState == MediaSyncState.PENDING_UPLOAD })

        nas.dropAfterTransfers = null
        nas.reachable = true
        val result = completed(phone.sync(nas))

        assertTrue(result.summary.problems.toString(), result.summary.problems.isEmpty())
        assertEquals(5, nas.manifest.items.size)
        assertTrue(phone.rows().all { it.syncState == MediaSyncState.SYNCED })
    }

    // ---- safety and robustness ----

    @Test
    fun `a first sync never deletes, even when the NAS says a file was deleted`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        val hash = fastHash(file.content)
        nas.files["DCIM/Camera/a.jpg"] = file.content
        nas.manifest = ManifestDto(
            4, 1,
            mapOf(hash to ManifestItem("DCIM/Camera/", "a.jpg", "image/jpeg", 2000, 5, 90_000, isDeleted = true)),
        )

        val result = completed(phone.sync(nas, SyncOptions(allowDeletes = false)))

        assertEquals(0, result.summary.deletedLocally)
        assertEquals(1, phone.source.files.size)
        assertTrue(phone.source.deleted.isEmpty())
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `a first sync against a NAS that already has the same photos transfers nothing`() = runTest {
        val phone = phone()
        phone.addFile("a.jpg", 3)
        remotePhoto("a.jpg", 3)

        val result = completed(phone.sync(nas, SyncOptions(allowDeletes = false)))

        assertEquals(0, result.summary.changes)
        assertTrue(nas.mediaPuts.isEmpty() && nas.mediaGets.isEmpty())
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
    }

    @Test
    fun `a sync with nothing to do leaves the manifest alone`() = runTest {
        val phone = phone()
        phone.library(3)
        phone.sync(nas)
        val before = nas.manifest.revision
        val putsBefore = nas.puts.size

        val result = completed(phone.sync(nas))

        assertEquals(0, result.summary.changes)
        assertEquals(before, nas.manifest.revision)
        assertEquals(putsBefore, nas.puts.size)
    }

    @Test
    fun `an unreadable manifest stops the sync without touching anything`() = runTest {
        val phone = phone()
        phone.library(3)
        nas.files[ManifestCodec.PATH] = "{ not json".toByteArray()

        val outcome = phone.sync(nas)

        assertTrue(outcome is SyncOutcome.Failed)
        assertTrue(nas.puts.isEmpty())
        assertEquals(3, phone.rows().count { it.syncState == MediaSyncState.PENDING_UPLOAD })
    }

    @Test
    fun `an upload interrupted before the manifest was saved is recognised and completed`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        nas.files["DCIM/Camera/a.jpg"] = file.content // uploaded by an earlier run that died

        val result = completed(phone.sync(nas))

        assertTrue(result.summary.problems.toString(), result.summary.problems.isEmpty())
        assertEquals(1, result.summary.uploaded)
        assertEquals(1, nas.manifest.items.size)
    }

    @Test
    fun `a different file already at that NAS path is never overwritten`() = runTest {
        val phone = phone()
        phone.addFile("a.jpg", 3)
        val other = bytes(77)
        nas.files["DCIM/Camera/a.jpg"] = other

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.problems.size)
        assertArrayEquals(other, nas.files["DCIM/Camera/a.jpg"])
        assertEquals(MediaSyncState.PENDING_UPLOAD, phone.row("a.jpg").syncState)
        assertTrue(nas.manifest.items.isEmpty())
    }

    @Test
    fun `a corrupted download is discarded and not recorded`() = runTest {
        val phone = phone()
        val hash = remotePhoto("r.jpg", 7)
        phone.source.corruptOnCreate = true

        val result = completed(phone.sync(nas))

        assertEquals(0, result.summary.downloaded)
        assertEquals(1, result.summary.problems.size)
        assertTrue(phone.source.files.isEmpty())
        assertNull(phone.dao.table.value[hash])
    }

    @Test
    fun `a folder Android refuses is reported, not fatal`() = runTest {
        val phone = phone()
        remotePhoto("r.jpg", 7, path = "WhatsApp/Media/")
        remotePhoto("ok.jpg", 8)
        phone.source.rejectFolders = true

        val result = completed(phone.sync(nas))

        assertEquals(2, result.summary.problems.size)
        assertEquals(0, result.summary.downloaded)
    }

    @Test
    fun `a download that would clash with an existing local name is discarded`() = runTest {
        val phone = phone()
        remotePhoto("r.jpg", 7)
        phone.source.renameOnCreate = true

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.problems.size)
        assertTrue(phone.source.files.isEmpty())
    }

    @Test
    fun `when Android needs the user to approve a delete the row is left alone`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        val hash = fastHash(files[0].content)
        nas.manifest = nas.manifest.copy(
            revision = 2,
            items = nas.manifest.items + (hash to nas.manifest.items.getValue(hash).copy(isDeleted = true, updatedAtMillis = 90_000)),
        )
        now += 100_000
        phone.source.deleteResult = DeleteResult.NeedsUserConfirmation

        val result = completed(phone.sync(nas))

        assertEquals(listOf(hash), result.needsSystemDelete.map { it.contentHash })
        assertEquals(MediaSyncState.SYNCED, phone.dao.table.value.getValue(hash).syncState)

        phone.engine.recordLocalDeletes(listOf(hash))
        val row = phone.dao.table.value.getValue(hash)
        assertEquals(MediaSyncState.DELETED_TOMBSTONE, row.syncState)
        assertNull(row.mediaStoreId)
    }

    @Test
    fun `a change another device saves during our sync is merged, not overwritten`() = runTest {
        val phone = phone()
        phone.addFile("a.jpg", 3)
        var injected = false
        nas.onMediaPut = {
            if (!injected) {
                injected = true
                remotePhoto("other.jpg", 55) // the other device finishes while we are uploading
            }
        }

        completed(phone.sync(nas))

        val names = nas.manifest.items.values.map { it.displayName }.toSet()
        assertEquals(setOf("a.jpg", "other.jpg"), names)
    }

    @Test
    fun `identical files on two devices are one item that never moves bytes the second time`() = runTest {
        val first = phone()
        first.addFile("a.jpg", 3)
        first.sync(nas)
        val second = phone()
        second.addFile("a.jpg", 3)

        val result = completed(second.sync(nas))

        assertEquals(0, result.summary.uploaded + result.summary.downloaded)
        assertEquals(1, nas.mediaPuts.size)
        assertEquals(MediaSyncState.SYNCED, second.row("a.jpg").syncState)
    }

    @Test
    fun `an unreachable NAS with bad credentials is an error, not Offline`() = runTest {
        val phone = phone()
        val rejecting = object : com.localgallery.data.remote.NasClient by nas {
            override suspend fun checkConnection() =
                com.localgallery.data.remote.NasResult.Failure(com.localgallery.data.remote.NasError.Unauthorized(401))
        }

        val outcome = phone.engine.run(rejecting)

        assertTrue(outcome is SyncOutcome.Failed)
    }

    // ---- folder scope ----

    @Test
    fun `scope - only the selected folder reaches the NAS`() = runTest {
        val phone = phone()
        phone.addFile("cam.jpg", 2)
        phone.addFile("shot.jpg", 3, path = "Pictures/Screenshots/")

        val result = completed(phone.sync(nas, SyncOptions(scope = SyncScope.of(listOf("DCIM/Camera/")))))

        assertEquals(1, result.summary.uploaded)
        assertEquals(listOf("DCIM/Camera/cam.jpg"), nas.puts.filter { !it.startsWith(".gallery_index") })
    }

    @Test
    fun `scope - nothing selected transfers nothing`() = runTest {
        val phone = phone()
        phone.library(3)

        val result = completed(phone.sync(nas, SyncOptions(scope = SyncScope.of(emptyList()))))

        assertEquals(0, result.summary.uploaded)
        assertTrue(nas.puts.isEmpty())
    }

    @Test
    fun `scope - NAS photos in other folders are not downloaded`() = runTest {
        val phone = phone()
        remotePhoto("a.jpg", 2, path = "DCIM/Camera/")
        remotePhoto("b.jpg", 3, path = "Pictures/Screenshots/")

        completed(phone.sync(nas, SyncOptions(scope = SyncScope.of(listOf("DCIM/Camera/")))))

        assertEquals(listOf("a.jpg"), phone.source.files.map { it.name })
    }

    @Test
    fun `scope - deselecting a folder later deletes nothing on either side`() = runTest {
        val phone = phone()
        phone.library(20)
        phone.sync(nas)
        val before = nas.files.keys.toSet()
        now += 1_000

        val result = completed(phone.sync(nas, SyncOptions(scope = SyncScope.of(listOf("Elsewhere/")))))

        assertEquals(0, result.summary.deletedLocally + result.summary.trashedOnNas)
        assertEquals(20, phone.source.files.size)
        assertEquals(before, nas.files.keys.toSet())
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `scope - moving a file out of a synced folder keeps the NAS copy and does not trigger the fuse`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        phone.source.files.first().path = "Pictures/Private/"
        now += 1_000

        val result = completed(phone.sync(nas, SyncOptions(scope = SyncScope.of(listOf("DCIM/Camera/")))))

        assertTrue(result.heldDeletes.isEmpty())
        assertTrue(nas.trashes.isEmpty())
        assertTrue(nas.moves.isEmpty())
        assertTrue(nas.files.containsKey("DCIM/Camera/${files.first().name}"))
    }

    @Test
    fun `scope - the ten percent fuse counts only the selected library`() = runTest {
        val phone = phone()
        // 10 photos selected, 90 in a folder that is not synced: one delete is 10 percent of what is synced.
        (1..10).forEach { phone.addFile("S_$it.jpg", it + 1) }
        (1..90).forEach { phone.addFile("O_$it.jpg", it + 20, path = "Other/") }
        val scope = SyncScope.of(listOf("DCIM/Camera/"))
        phone.sync(nas, SyncOptions(scope = scope))
        phone.source.files.remove(phone.source.files.first { it.name == "S_1.jpg" })
        now += 1_000

        val result = completed(phone.sync(nas, SyncOptions(scope = scope)))

        assertEquals(1, result.summary.trashedOnNas)
        assertTrue(result.heldDeletes.isEmpty())
    }

    // ---- interrupted syncs (phone locked mid-transfer) ----

    @Test
    fun `an odd failure while the NAS has become unreachable is an interruption, not a skipped file`() = runTest {
        val phone = phone()
        phone.library(5)
        // The phone locks: a transfer dies with an unclear error and the NAS can no longer be reached.
        nas.failMediaPutWith = NasError.Other("software caused connection abort")
        nas.onMediaPutFailed = { nas.reachable = false }

        val outcome = phone.sync(nas)

        assertTrue(outcome.toString(), outcome is SyncOutcome.Interrupted)
        assertTrue(phone.rows().none { it.syncState == MediaSyncState.SYNCED })

        // Back on Wi-Fi: the next run finishes everything, with no file reported as skipped.
        nas.failMediaPutWith = null
        nas.onMediaPutFailed = null
        nas.reachable = true
        val result = completed(phone.sync(nas))
        assertTrue(result.summary.problems.toString(), result.summary.problems.isEmpty())
        assertEquals(5, nas.manifest.items.size)
    }

    @Test
    fun `an odd failure on one file while the NAS is still reachable is just that file skipped`() = runTest {
        val phone = phone()
        phone.library(3)
        nas.failMediaPutWith = NasError.Other("disk full on NAS")
        nas.onMediaPutFailed = { nas.failMediaPutWith = null }

        val outcome = phone.sync(nas)

        val result = completed(outcome)
        assertEquals(1, result.summary.problems.size)
        assertEquals(2, nas.manifest.items.size)
    }

    // ---- NAS out of space ----

    @Test
    fun `a full NAS stops the sync, keeps finished uploads and leaves the rest pending`() = runTest {
        val phone = phone()
        phone.library(5)
        nas.roomForMediaPuts = 2

        val outcome = phone.sync(nas)

        assertEquals(SyncOutcome.NasFull(uploaded = 2, remaining = 3), outcome)
        // It stopped at the first refusal: the other uploads were not each tried and reported as skipped.
        assertEquals(2, nas.manifest.items.size)
        assertEquals(2, phone.rows().count { it.syncState == MediaSyncState.SYNCED })
        assertEquals(3, phone.rows().count { it.syncState == MediaSyncState.PENDING_UPLOAD })
        assertTrue(phone.rows().none { it.syncState.isDeleted })

        // Space is freed: the next run uploads the rest.
        nas.roomForMediaPuts = null
        val result = completed(phone.sync(nas))
        assertEquals(3, result.summary.uploaded)
        assertEquals(5, nas.manifest.items.size)
    }

    @Test
    fun `a NAS that is full even for the index is reported as full, not as a generic failure`() = runTest {
        val phone = phone()
        phone.library(2)
        nas.manifestFull = true

        val outcome = phone.sync(nas)

        assertTrue(outcome.toString(), outcome is SyncOutcome.NasFull)
        assertTrue(phone.rows().all { it.syncState != MediaSyncState.DELETED_TOMBSTONE })
    }

    @Test
    fun `an error message that quotes the NAS address is redacted in the log`() = runTest {
        val phone = phone()
        phone.library(1)
        phone.log.setSecrets(listOf("https://nas.example.lan:5006/Photos", "nas.example.lan", "hunter2pw"))
        nas.failMediaPutWith = NasError.Other("cannot PUT https://nas.example.lan:5006/Photos/a.jpg (hunter2pw)")
        nas.onMediaPutFailed = { nas.failMediaPutWith = null }

        phone.sync(nas)

        val text = phone.log.entries.value.joinToString("\n") { it.message }
        assertTrue(text, text.contains("cannot PUT"))
        assertFalse(text, text.contains("nas.example.lan"))
        assertFalse(text, text.contains("hunter2pw"))
    }

    @Test
    fun `an interrupted run keeps the files it already finished`() = runTest {
        val phone = phone()
        phone.library(6)
        nas.dropAfterTransfers = 3

        val outcome = phone.sync(nas) as SyncOutcome.Interrupted

        assertEquals(3, outcome.done)
        assertEquals(6, outcome.total)
        assertEquals(3, phone.rows().count { it.syncState == MediaSyncState.SYNCED })
        // The NAS was already gone, so the manifest could not be saved; the next run adopts what arrived.
        nas.dropAfterTransfers = null
        nas.reachable = true
        val later = completed(phone.sync(nas))
        assertTrue(later.summary.problems.toString(), later.summary.problems.isEmpty())
        assertEquals(6, nas.manifest.items.size)
        assertEquals(6, nas.mediaPuts.distinct().size)
    }

    // ---- Check NAS (verify the NAS against the index and re-upload what is missing) ----

    private val verify = SyncOptions(verifyNas = true)

    @Test
    fun `check - a file deleted from the NAS is uploaded again and nothing else is touched`() = runTest {
        val phone = phone()
        val files = phone.library(5)
        phone.sync(nas)
        val gone = files.first()
        nas.files.remove("DCIM/Camera/${gone.name}")
        nas.puts.clear(); nas.gets.clear(); nas.moves.clear(); nas.trashes.clear()
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(1, result.summary.uploaded)
        assertEquals(listOf("DCIM/Camera/${gone.name}"), nas.mediaPuts)
        assertTrue(nas.files.containsKey("DCIM/Camera/${gone.name}"))
        assertTrue(nas.mediaGets.isEmpty() && nas.moves.isEmpty() && nas.trashes.isEmpty())
        assertEquals(5, nas.manifest.items.size)
        assertTrue(nas.manifest.items.values.none { it.isDeleted })
        assertTrue(phone.rows().all { it.syncState == MediaSyncState.SYNCED })
    }

    @Test
    fun `check - a whole folder removed from the NAS comes back`() = runTest {
        val phone = phone()
        phone.library(4)
        phone.sync(nas)
        nas.files.keys.filter { it.startsWith("DCIM/") }.forEach { nas.files.remove(it) }
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(4, result.summary.uploaded)
        assertEquals(4, nas.files.keys.count { it.startsWith("DCIM/Camera/") })
    }

    @Test
    fun `check - without it a removed file is not noticed`() = runTest {
        val phone = phone()
        phone.library(3)
        phone.sync(nas)
        nas.files.keys.filter { it.startsWith("DCIM/") }.forEach { nas.files.remove(it) }
        now += 1_000

        val result = completed(phone.sync(nas))

        assertEquals(0, result.summary.uploaded)
    }

    @Test
    fun `check - a file missing from the NAS and from this phone is only reported`() = runTest {
        val phone = phone()
        phone.library(3)
        val hash = remotePhoto("other.jpg", 99) // another device's photo
        nas.files.remove("DCIM/Camera/other.jpg")
        phone.sync(nas) // the first run cannot download it; the check must not try either
        nas.gets.clear(); nas.puts.clear()
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(listOf("DCIM/Camera/other.jpg"), result.summary.missingEverywhere)
        assertTrue(nas.mediaGets.none { it.endsWith("other.jpg") })
        assertFalse(nas.manifest.items.getValue(hash).isDeleted)
        assertTrue(phone.source.files.none { it.name == "other.jpg" })
        assertTrue(result.summary.problems.toString(), result.summary.problems.isEmpty())
    }

    @Test
    fun `check - unknown files on the NAS are counted and left alone`() = runTest {
        val phone = phone()
        phone.library(2)
        phone.sync(nas)
        nas.files["DCIM/Camera/stray.jpg"] = bytes(77)
        nas.files["DCIM/Camera/Sub/other.png"] = bytes(78)
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(2, result.summary.unknownOnNas)
        assertTrue(nas.files.containsKey("DCIM/Camera/stray.jpg"))
        assertTrue(nas.trashes.isEmpty())
        assertTrue(phone.source.files.none { it.name == "stray.jpg" })
    }

    @Test
    fun `check - never deletes or trashes anything even when deletes are pending`() = runTest {
        val phone = phone()
        val files = phone.library(5)
        phone.sync(nas)
        phone.source.files.remove(files.first()) // deleted on the phone: normal sync would trash the NAS copy
        nas.files.remove("DCIM/Camera/${files.last().name}") // and one went missing on the NAS
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(0, result.summary.trashedOnNas + result.summary.deletedLocally)
        assertTrue(nas.trashes.isEmpty())
        assertTrue(nas.files.containsKey("DCIM/Camera/${files.first().name}"))
        assertEquals(1, result.summary.uploaded)
    }

    @Test
    fun `check - folders that are not selected are not looked at`() = runTest {
        val phone = phone()
        phone.addFile("cam.jpg", 2)
        phone.addFile("shot.jpg", 3, path = "Pictures/Screenshots/")
        val both = SyncScope.of(listOf("DCIM/Camera/", "Pictures/Screenshots/"))
        phone.sync(nas, SyncOptions(scope = both))
        nas.files.remove("Pictures/Screenshots/shot.jpg")
        nas.files.remove("DCIM/Camera/cam.jpg")
        now += 1_000

        val onlyCamera = SyncOptions(scope = SyncScope.of(listOf("DCIM/Camera/")), verifyNas = true)
        val result = completed(phone.sync(nas, onlyCamera))

        assertEquals(1, result.summary.uploaded)
        assertTrue(nas.files.containsKey("DCIM/Camera/cam.jpg"))
        assertFalse(nas.files.containsKey("Pictures/Screenshots/shot.jpg"))
    }

    @Test
    fun `check - an unreachable NAS changes nothing and loses nothing`() = runTest {
        val phone = phone()
        phone.library(3)
        phone.sync(nas)
        val rowsBefore = phone.rows()
        nas.reachable = false

        assertEquals(SyncOutcome.Offline, phone.sync(nas, verify))

        assertEquals(rowsBefore, phone.rows())
    }

    @Test
    fun `check - a healthy NAS needs no uploads and leaves the index alone`() = runTest {
        val phone = phone()
        phone.library(3)
        phone.sync(nas)
        val revision = nas.manifest.revision
        nas.puts.clear()
        now += 1_000

        val result = completed(phone.sync(nas, verify))

        assertEquals(0, result.summary.uploaded)
        assertTrue(result.summary.missingEverywhere.isEmpty())
        assertEquals(0, result.summary.unknownOnNas)
        assertTrue(nas.puts.isEmpty())
        assertEquals(revision, nas.manifest.revision)
    }

    // ---- Milestone 4: delete and move chosen in the app ----

    @Test
    fun `app delete - the NAS copy goes to trash and a tombstone is written`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        val victim = files.first()
        now += 1_000

        val outcome = phone.repository.deleteItems(listOf(fastHash(victim.content)))
        assertEquals(1, outcome.deleted)
        assertFalse(phone.source.files.contains(victim))
        // Right after the tap the row is a pending delete, never removed from the database.
        assertEquals(MediaSyncState.PENDING_DELETE, phone.dao.table.value.getValue(fastHash(victim.content)).syncState)

        now += 1_000
        val result = completed(phone.sync(nas))

        assertEquals(listOf("DCIM/Camera/${victim.name}"), nas.trashes)
        assertTrue(nas.files.containsKey(".trash/DCIM/Camera/${victim.name}"))
        assertTrue(nas.manifest.items.getValue(fastHash(victim.content)).isDeleted)
        assertEquals(MediaSyncState.DELETED_TOMBSTONE, phone.dao.table.value.getValue(fastHash(victim.content)).syncState)
        assertTrue(result.heldDeletes.isEmpty())
    }

    @Test
    fun `app delete - many deliberate deletes are not held by the safety fuse`() = runTest {
        val phone = phone()
        val files = phone.library(60)
        phone.sync(nas)
        now += 1_000

        phone.repository.deleteItems(files.take(30).map { fastHash(it.content) })
        now += 1_000
        val result = completed(phone.sync(nas))

        assertTrue(result.heldDeletes.isEmpty())
        assertEquals(30, result.summary.trashedOnNas)
        assertEquals(30, nas.trashes.size)
    }

    @Test
    fun `app delete - files that vanished outside the app still go through the fuse`() = runTest {
        val phone = phone()
        val files = phone.library(60)
        phone.sync(nas)
        // Five chosen in the app, twelve removed some other way: the other twelve are still more than ten.
        now += 1_000
        phone.repository.deleteItems(files.take(5).map { fastHash(it.content) })
        files.drop(5).take(12).forEach { phone.source.files.remove(it) }
        now += 1_000

        val result = completed(phone.sync(nas))

        assertEquals(12, result.heldDeletes.size)
        assertEquals(5, result.summary.trashedOnNas)
    }

    @Test
    fun `app delete - offline it waits and is flushed when the NAS is back`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        nas.reachable = false
        now += 1_000

        phone.repository.deleteItems(listOf(fastHash(files.first().content)))
        assertEquals(SyncOutcome.Offline, phone.sync(nas))
        assertTrue(nas.trashes.isEmpty())
        assertEquals(MediaSyncState.PENDING_DELETE, phone.dao.table.value.getValue(fastHash(files.first().content)).syncState)

        nas.reachable = true
        now += 1_000
        assertEquals(1, completed(phone.sync(nas)).summary.trashedOnNas)
    }

    @Test
    fun `app delete - Android asking for approval leaves the row alone until the user agrees`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        phone.source.deleteResult = DeleteResult.NeedsUserConfirmation
        val hash = fastHash(files.first().content)
        now += 1_000

        val outcome = phone.repository.deleteItems(listOf(hash))

        assertEquals(0, outcome.deleted)
        assertEquals(listOf(hash), outcome.needsApproval.map { it.contentHash })
        assertEquals(MediaSyncState.SYNCED, phone.dao.table.value.getValue(hash).syncState)

        // The user agreed and Android deleted the file itself.
        phone.source.deleteResult = null
        phone.source.files.remove(files.first())
        assertEquals(1, phone.repository.confirmDeleted(listOf(hash)))
        val row = phone.dao.table.value.getValue(hash)
        assertEquals(MediaSyncState.PENDING_DELETE, row.syncState)
        assertTrue(row.userDeleted)
    }

    @Test
    fun `app delete - a scan that saw the file vanish first does not lose the user's choice`() = runTest {
        val phone = phone()
        val files = phone.library(20)
        phone.sync(nas)
        val hash = fastHash(files.first().content)
        phone.source.files.remove(files.first())
        now += 1_000
        phone.repository.refresh() // the media observer fired before the approval result arrived
        assertFalse(phone.dao.table.value.getValue(hash).userDeleted)

        phone.repository.confirmDeleted(listOf(hash))

        assertTrue(phone.dao.table.value.getValue(hash).userDeleted)
    }

    @Test
    fun `app move - the NAS file is moved, nothing is uploaded or downloaded`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        val putsBefore = nas.mediaPuts.size
        now += 1_000

        val outcome = phone.repository.moveItems(listOf(fastHash(file.content)), "Pictures/Trip/")
        assertEquals(1, outcome.moved)
        assertEquals(MediaSyncState.PENDING_MOVE, phone.row("a.jpg").syncState)

        now += 1_000
        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.movedOnNas)
        assertEquals(listOf("DCIM/Camera/a.jpg -> Pictures/Trip/a.jpg"), nas.moves)
        assertEquals(putsBefore, nas.mediaPuts.size)
        assertTrue(nas.mediaGets.isEmpty())
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
    }

    @Test
    fun `app move - offline keeps the move queued until the NAS is back`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        phone.sync(nas)
        nas.reachable = false
        now += 1_000
        phone.repository.moveItems(listOf(fastHash(file.content)), "Pictures/Trip/")

        assertEquals(SyncOutcome.Offline, phone.sync(nas))
        assertTrue(nas.moves.isEmpty())
        assertEquals(MediaSyncState.PENDING_MOVE, phone.row("a.jpg").syncState)

        nas.reachable = true
        now += 1_000
        assertEquals(1, completed(phone.sync(nas)).summary.movedOnNas)
    }

    // ---- Recently deleted: restore from the NAS trash ----

    /** Uploads [name] from [phone], deletes it in the app, syncs the delete, and returns its hash. */
    private suspend fun Phone.uploadAndDelete(name: String, seed: Int): String {
        val file = addFile(name, seed)
        library(19) // keep the library big enough that the fuse is irrelevant
        sync(nas)
        val hash = fastHash(file.content)
        now += 1_000
        repository.deleteItems(listOf(hash))
        now += 1_000
        sync(nas)
        return hash
    }

    @Test
    fun `restore - deleted items are listed newest first, only inside the synced folders`() = runTest {
        val phone = phone()
        val inScope = phone.uploadAndDelete("a.jpg", 500)
        // A deleted item from a folder this phone does not sync is not offered.
        val other = remotePhoto("far.jpg", 77, path = "Other/")
        nas.manifest = nas.manifest.copy(items = nas.manifest.items + (other to nas.manifest.items.getValue(other).copy(isDeleted = true)))

        val listing = phone.engine.listDeleted(nas, SyncScope.of(listOf("DCIM/"))) as DeletedListing.Items

        assertEquals(listOf(inScope), listing.items.map { it.contentHash })
        assertEquals("DCIM/Camera/", listing.items.single().relativePath)
        assertEquals("a.jpg", listing.items.single().displayName)
    }

    @Test
    fun `NAS folders - counts live files and ignores deleted ones, without writing anything`() = runTest {
        val phone = phone()
        remotePhoto("a.jpg", 71)
        remotePhoto("b.jpg", 72)
        val gone = remotePhoto("c.jpg", 73, path = "Gone/")
        nas.manifest = nas.manifest.copy(items = nas.manifest.items + (gone to nas.manifest.items.getValue(gone).copy(isDeleted = true)))
        val putsBefore = nas.puts.size

        val listing = phone.engine.listFolders(nas)

        assertEquals(NasFolderListing.Folders(mapOf("DCIM/Camera/" to 2)), listing)
        assertEquals(putsBefore, nas.puts.size)
        assertTrue(phone.source.created.isEmpty())
    }

    @Test
    fun `NAS folders - a missing index is an empty list`() = runTest {
        assertEquals(NasFolderListing.Folders(emptyMap()), phone().engine.listFolders(nas))
    }

    @Test
    fun `NAS folders - an unreachable NAS is reported as offline`() = runTest {
        nas.reachable = false
        assertEquals(NasFolderListing.Offline, phone().engine.listFolders(nas))
    }

    @Test
    fun `stop during an upload keeps what finished, and the next run sends the rest`() = runTest {
        val phone = phone()
        phone.addFile("a.jpg", 1)
        phone.addFile("b.jpg", 2)
        nas.hangOn = "DCIM/Camera/b.jpg"
        // Upload order follows the content hash, so hang whichever goes second.
        if (fastHash(bytes(2)) < fastHash(bytes(1))) nas.hangOn = "DCIM/Camera/a.jpg"

        val run = launch { phone.sync(nas) }
        runCurrent()
        run.cancelAndJoin()

        assertEquals(1, nas.manifest.items.size)
        assertEquals(1, phone.rows().count { it.syncState == MediaSyncState.SYNCED })
        nas.hangOn = null
        assertEquals(1, completed(phone.sync(nas)).summary.uploaded)
        assertEquals(2, nas.manifest.items.size)
    }

    @Test
    fun `a cut-off upload is moved to the trash and sent again`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 3)
        nas.hangOn = "DCIM/Camera/a.jpg"
        nas.partialBytes = 700
        val run = launch { phone.sync(nas) }
        runCurrent()
        run.cancelAndJoin()
        assertTrue(nas.manifest.items.isEmpty())
        nas.hangOn = null

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.uploaded)
        assertTrue(result.summary.problems.isEmpty())
        assertArrayEquals(file.content, nas.files["DCIM/Camera/a.jpg"])
        assertEquals(700, nas.files.getValue(".trash/DCIM/Camera/a.jpg").size)
    }

    @Test
    fun `a shorter file that is not the start of this one is left alone`() = runTest {
        val phone = phone()
        phone.addFile("a.jpg", 3)
        nas.files["DCIM/Camera/a.jpg"] = bytes(9, 500)

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.problems.size)
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `stop during a download leaves no file behind, and the next run fetches it`() = runTest {
        val phone = phone()
        remotePhoto("r.jpg", seed = 7)
        nas.hangOn = "DCIM/Camera/r.jpg"
        val run = launch { phone.sync(nas) }
        runCurrent()
        run.cancelAndJoin()

        assertTrue(phone.source.files.isEmpty())
        assertTrue(phone.rows().isEmpty())
        nas.hangOn = null
        assertEquals(1, completed(phone.sync(nas)).summary.downloaded)
    }

    private fun Phone.photos(count: Int) = (1..count).map { addFile("p$it.jpg", it) }

    @Test
    fun `parallel uploads - never more than three at once, each sent and indexed once`() = runTest {
        val phone = phone()
        phone.photos(8)
        nas.uploadGate = CompletableDeferred()
        val run = async { phone.sync(nas) }
        runCurrent()
        assertEquals(3, nas.uploadsInFlight)

        nas.uploadGate!!.complete(Unit)

        assertEquals(8, completed(run.await()).summary.uploaded)
        assertEquals(3, nas.mostUploadsInFlight)
        assertEquals(8, nas.mediaPuts.toSet().size)
        assertEquals(8, nas.mediaPuts.size)
        assertEquals(8, nas.manifest.items.size)
        assertEquals(1L, nas.manifest.revision)
    }

    @Test
    fun `parallel uploads - the index is saved every 100 files`() = runTest {
        val phone = phone()
        phone.photos(205)

        completed(phone.sync(nas))

        assertEquals(205, nas.manifest.items.size)
        assertEquals(3L, nas.manifest.revision)
    }

    @Test
    fun `parallel uploads - finished files are saved after 60 seconds while others are still going`() = runTest {
        val phone = phone()
        phone.photos(3)
        nas.hangOn = "DCIM/Camera/p1.jpg"
        val run = launch { phone.sync(nas) }
        runCurrent()
        assertTrue(nas.manifest.items.isEmpty())

        now += 60_000
        advanceTimeBy(60_001)

        assertEquals(2, nas.manifest.items.size)
        run.cancelAndJoin()
    }

    @Test
    fun `parallel uploads - one failure does not stop the others`() = runTest {
        val phone = phone()
        phone.photos(5)
        nas.files["DCIM/Camera/p2.jpg"] = bytes(99)

        val result = completed(phone.sync(nas))

        assertEquals(4, result.summary.uploaded)
        assertEquals(1, result.summary.problems.size)
    }

    @Test
    fun `parallel uploads - a full NAS starts nothing new and counts what is waiting`() = runTest {
        val phone = phone()
        phone.photos(8)
        nas.roomForMediaPuts = 1
        nas.uploadGate = CompletableDeferred()
        val run = async { phone.sync(nas) }
        runCurrent()

        nas.uploadGate!!.complete(Unit)

        assertEquals(SyncOutcome.NasFull(uploaded = 1, remaining = 7), run.await())
        assertEquals(1, nas.manifest.items.size)
        assertTrue(nas.uploadsStarted <= 4)
    }

    @Test
    fun `parallel uploads - a lost connection keeps finished files and resumes the rest`() = runTest {
        val phone = phone()
        phone.photos(8)
        nas.dropAfterTransfers = 2

        val cut = phone.sync(nas)

        assertTrue(cut is SyncOutcome.Interrupted)
        nas.reachable = true
        nas.dropAfterTransfers = null
        completed(phone.sync(nas))
        assertEquals(8, nas.manifest.items.size)
    }

    @Test
    fun `parallel uploads - stop cancels all of them and repairs every cut-off file`() = runTest {
        val phone = phone()
        val files = phone.photos(5)
        nas.hangAllUploads = true
        nas.partialBytes = 700
        val run = launch { phone.sync(nas) }
        runCurrent()
        assertEquals(3, nas.uploadsInFlight)

        run.cancelAndJoin()

        assertEquals(0, nas.uploadsInFlight)
        nas.hangAllUploads = false
        val result = completed(phone.sync(nas))
        assertEquals(5, result.summary.uploaded)
        assertTrue(result.summary.problems.isEmpty())
        assertEquals(3, nas.trashes.size)
        for (file in files) assertArrayEquals(file.content, nas.files[file.path + file.name])
    }

    /** A record made from different bytes than the file now holds, with the same size and date. */
    private suspend fun Phone.staleFile(name: String, seed: Int): FakeFile {
        val file = addFile(name, seed)
        repository.refresh(fullAccess = true)
        file.content = bytes(seed + 40)
        return file
    }

    @Test
    fun `an out-of-date record is re-read and uploaded, deleting nothing`() = runTest {
        val phone = phone()
        val file = phone.staleFile("a.jpg", 1)

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.uploaded)
        assertTrue(result.summary.problems.isEmpty())
        assertArrayEquals(file.content, nas.files["DCIM/Camera/a.jpg"])
        assertEquals(setOf(fastHash(file.content)), nas.manifest.items.keys)
        assertTrue(nas.trashes.isEmpty())
        assertTrue(phone.source.deleted.isEmpty())
        val next = completed(phone.sync(nas))
        assertEquals(0, next.summary.changes)
        assertTrue(next.summary.problems.isEmpty())
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `an out-of-date record for content already known is retired without a second upload`() = runTest {
        val phone = phone()
        val stale = phone.staleFile("a.jpg", 1)
        phone.addFile("b.jpg", 41) // the same bytes a.jpg holds now

        completed(phone.sync(nas))

        assertArrayEquals(stale.content, nas.files["DCIM/Camera/b.jpg"])
        assertEquals(listOf("DCIM/Camera/b.jpg"), nas.mediaPuts)
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `a file that keeps changing is left for the next run`() = runTest {
        val phone = phone()
        val file = phone.staleFile("a.jpg", 1)
        var seed = 60
        phone.source.beforeHashing = { file.content = bytes(seed++) }

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.problems.size)
        assertTrue(result.summary.problems.single().contains("not backed up"))
        assertTrue(nas.mediaPuts.isEmpty())
    }

    @Test
    fun `a record the NAS already has is not changed`() = runTest {
        val phone = phone()
        val file = phone.addFile("a.jpg", 1)
        phone.sync(nas)
        val before = phone.row("a.jpg")
        file.content = bytes(41)
        now += 1_000

        completed(phone.sync(nas, SyncOptions(verifyNas = true)))

        assertEquals(before.contentHash, phone.row("a.jpg").contentHash)
    }

    @Test
    fun `restore - the list needs the NAS and says so when it is away`() = runTest {
        val phone = phone()
        phone.uploadAndDelete("a.jpg", 500)
        nas.reachable = false

        assertEquals(DeletedListing.Offline, phone.engine.listDeleted(nas, SyncScope.all()))
    }

    @Test
    fun `restore - the file moves back on the NAS with no upload, and the phone downloads it`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        val putsBefore = nas.mediaPuts.size
        now += 1_000

        val result = phone.engine.restore(nas, listOf(hash))

        assertEquals(1, result.restored)
        assertEquals("DCIM/Camera/a.jpg", nas.moves.last().substringAfter(" -> "))
        assertTrue(nas.files.containsKey("DCIM/Camera/a.jpg"))
        assertFalse(nas.files.containsKey(".trash/DCIM/Camera/a.jpg"))
        assertEquals(putsBefore, nas.mediaPuts.size)
        val item = nas.manifest.items.getValue(hash)
        assertFalse(item.isDeleted)
        assertTrue(item.updatedAtMillis > 2_000)

        // The next sync brings it back to this phone, by download, and the row is live again.
        now += 1_000
        val sync = completed(phone.sync(nas))
        assertEquals(1, sync.summary.downloaded)
        assertEquals(1, phone.source.files.count { it.name == "a.jpg" && it.path == "DCIM/Camera/" })
        assertEquals(MediaSyncState.SYNCED, phone.row("a.jpg").syncState)
        assertFalse(phone.row("a.jpg").userDeleted)
        assertEquals(putsBefore, nas.mediaPuts.size)
    }

    @Test
    fun `restore - the other device gets it back too`() = runTest {
        val phone = phone()
        val tablet = phone()
        val file = phone.addFile("a.jpg", 500)
        phone.library(19)
        phone.sync(nas)
        tablet.sync(nas) // the tablet now has everything
        val hash = fastHash(file.content)
        now += 1_000
        phone.repository.deleteItems(listOf(hash))
        now += 1_000
        phone.sync(nas)
        now += 1_000
        tablet.sync(nas) // the delete reaches the tablet
        assertTrue(tablet.source.files.none { it.name == "a.jpg" })

        now += 1_000
        phone.engine.restore(nas, listOf(hash))
        now += 1_000
        tablet.sync(nas)

        assertEquals(1, tablet.source.files.count { it.name == "a.jpg" })
        assertEquals(MediaSyncState.SYNCED, tablet.row("a.jpg").syncState)
    }

    @Test
    fun `restore - a name now used by another file keeps both`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        // A different photo with the same name takes the free place on the NAS.
        phone.addFile("a.jpg", 501)
        now += 1_000
        phone.sync(nas)

        val result = phone.engine.restore(nas, listOf(hash))

        assertEquals(1, result.restored)
        assertEquals(1, result.renamed)
        assertTrue(nas.files.containsKey("DCIM/Camera/a.jpg"))
        assertTrue(nas.files.containsKey("DCIM/Camera/a (1).jpg"))
        assertEquals("a (1).jpg", nas.manifest.items.getValue(hash).displayName)
    }

    @Test
    fun `restore - an item missing from the NAS trash is reported and left alone`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        nas.files.remove(".trash/DCIM/Camera/a.jpg")

        val result = phone.engine.restore(nas, listOf(hash))

        assertEquals(0, result.restored)
        assertEquals(listOf("a.jpg"), result.notInTrash)
        assertTrue(nas.manifest.items.getValue(hash).isDeleted)
    }

    @Test
    fun `restore - finds a copy the NAS renamed because an older file was already in the trash`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        val content = nas.files.remove(".trash/DCIM/Camera/a.jpg")!!
        nas.files[".trash/DCIM/Camera/a (trashed 123).jpg"] = content
        nas.files[".trash/DCIM/Camera/a.jpg"] = ByteArray(5) // an older, different file with the plain name

        val result = phone.engine.restore(nas, listOf(hash))

        assertEquals(1, result.restored)
        assertArrayEquals(content, nas.files["DCIM/Camera/a.jpg"])
        assertEquals(5, nas.files[".trash/DCIM/Camera/a.jpg"]!!.size) // the other one stays in the trash
    }

    @Test
    fun `restore - offline changes nothing`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        nas.reachable = false

        val result = phone.engine.restore(nas, listOf(hash))

        assertTrue(result.offline)
        assertEquals(0, result.restored)
        nas.reachable = true
        assertTrue(nas.manifest.items.getValue(hash).isDeleted)
        assertTrue(nas.files.containsKey(".trash/DCIM/Camera/a.jpg"))
    }

    @Test
    fun `restore - an item that is already back is skipped quietly`() = runTest {
        val phone = phone()
        val hash = phone.uploadAndDelete("a.jpg", 500)
        phone.engine.restore(nas, listOf(hash))
        val movesBefore = nas.moves.size

        val again = phone.engine.restore(nas, listOf(hash))

        assertEquals(0, again.restored)
        assertTrue(again.failed.isEmpty())
        assertEquals(movesBefore, nas.moves.size)
    }

    @Test
    fun `restore - many at once are not held by the safety fuse`() = runTest {
        val phone = phone()
        val files = phone.library(40)
        phone.sync(nas)
        val hashes = files.take(20).map { fastHash(it.content) }
        now += 1_000
        phone.repository.deleteItems(hashes)
        now += 1_000
        phone.sync(nas)
        now += 1_000

        val result = phone.engine.restore(nas, hashes)
        now += 1_000
        val sync = completed(phone.sync(nas))

        assertEquals(20, result.restored)
        assertTrue(sync.heldDeletes.isEmpty())
        assertEquals(20, sync.summary.downloaded)
    }

    /** This phone has clip.jpg that the NAS does not; the NAS has a different clip.jpg from another device. */
    private suspend fun TestScope.clashing(): Triple<Phone, NameConflict, String> {
        val phone = phone()
        phone.addFile("clip.jpg", seed = 3)
        val theirs = remotePhoto("clip.jpg", seed = 9)
        phone.source.renameOnCreate = true // Android never lets a download take a name that is in use.
        phone.sync(nas)
        phone.source.renameOnCreate = false
        return Triple(phone, phone.engine.conflicts.conflicts.value.single(), theirs)
    }

    private suspend fun Phone.sides(conflict: NameConflict) =
        (engine.inspectConflict(nas, conflict) as ConflictLookup.Found).sides

    @Test
    fun `a name clash is listed once and its log lines point to it`() = runTest {
        val (phone, conflict, theirs) = clashing()

        assertEquals(NameConflict("DCIM/Camera/", "clip.jpg"), conflict)
        assertTrue(phone.log.entries.value.any { conflictFor(it.message, listOf(conflict)) == conflict })
        val sides = phone.sides(conflict)
        assertEquals(theirs, sides.nasHash)
        assertEquals("clip.jpg", sides.local!!.displayName)
    }

    @Test
    fun `keeping both renames this device's file and each side ends up with both`() = runTest {
        val (phone, conflict, _) = clashing()

        val result = phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_BOTH, phone.sides(conflict))
        phone.sync(nas)
        phone.sync(nas)

        assertTrue(result.message, result.done)
        assertEquals(2, phone.source.files.size)
        assertArrayEquals(bytes(9), nas.files["DCIM/Camera/clip.jpg"])
        assertEquals(2, nas.manifest.items.values.count { !it.isDeleted })
        assertTrue(phone.engine.conflicts.conflicts.value.isEmpty())
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `keeping this device's file trashes the NAS one and uploads ours`() = runTest {
        val (phone, conflict, theirs) = clashing()

        val result = phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_DEVICE, phone.sides(conflict))
        phone.sync(nas)

        assertTrue(result.message, result.done)
        assertArrayEquals(bytes(3), nas.files["DCIM/Camera/clip.jpg"])
        assertArrayEquals(bytes(9), nas.files[".trash/DCIM/Camera/clip.jpg"])
        assertTrue(nas.manifest.items.getValue(theirs).isDeleted)
        assertEquals(1, phone.source.files.size)
        assertTrue(phone.engine.conflicts.conflicts.value.isEmpty())
    }

    @Test
    fun `keeping the NAS file saves ours in the trash before removing it`() = runTest {
        val (phone, conflict, _) = clashing()

        val result = phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_NAS, phone.sides(conflict))
        phone.sync(nas)

        assertTrue(result.message, result.done)
        assertArrayEquals(bytes(3), nas.files[".trash/DCIM/Camera/clip.jpg"])
        assertArrayEquals(bytes(9), nas.files["DCIM/Camera/clip.jpg"])
        assertArrayEquals(bytes(9), phone.source.files.single().content)
        assertTrue(phone.engine.conflicts.conflicts.value.isEmpty())
    }

    @Test
    fun `nothing is removed when the copy cannot be saved on the NAS`() = runTest {
        val (phone, conflict, _) = clashing()
        val seen = phone.sides(conflict)
        nas.failMediaPutWith = NasError.InsufficientStorage

        val result = phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_NAS, seen)

        assertFalse(result.done)
        assertArrayEquals(bytes(3), phone.source.files.single().content)
    }

    @Test
    fun `nothing happens if a file changed since it was shown or the NAS is gone`() = runTest {
        val (phone, conflict, _) = clashing()
        val seen = phone.sides(conflict)
        nas.files["DCIM/Camera/clip.jpg"] = bytes(11, size = 3_000)

        assertFalse(phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_DEVICE, seen).done)
        nas.reachable = false
        assertFalse(phone.engine.resolveConflict(nas, conflict, ConflictChoice.KEEP_BOTH, seen).done)

        assertEquals("clip.jpg", phone.source.files.single().name)
        assertTrue(nas.trashes.isEmpty())
    }

    @Test
    fun `a name Android changes by itself is not reported as a conflict`() = runTest {
        val phone = phone()
        remotePhoto("clip.jpg", seed = 9)
        phone.source.renameOnCreate = true

        val outcome = completed(phone.sync(nas))

        assertTrue(outcome.summary.problems.single().contains("Android would not keep that name"))
        assertTrue(phone.engine.conflicts.conflicts.value.isEmpty())
        assertTrue(phone.source.files.isEmpty())
    }

    // ---- the move limit (issue #66) ----

    /** A synced library of [size] photos, [count] of which another device then moved on the NAS. */
    private suspend fun TestScope.movedOnNas(count: Int, size: Int = count): Phone {
        val phone = phone()
        val files = phone.library(size)
        phone.sync(nas)
        for (file in files.take(count)) {
            val hash = fastHash(file.content)
            val item = nas.manifest.items.getValue(hash)
            nas.files["Pictures/Trip/${file.name}"] = nas.files.remove("DCIM/Camera/${file.name}")!!
            nas.manifest = nas.manifest.copy(
                revision = nas.manifest.revision + 1,
                items = nas.manifest.items +
                    (hash to item.copy(relativePath = "Pictures/Trip/", updatedAtMillis = item.updatedAtMillis + 5_000)),
            )
        }
        now += 10_000
        return phone
    }

    @Test
    fun `ten moves run without asking and eleven are all held`() = runTest {
        val ten = completed(movedOnNas(10).sync(nas))
        assertEquals(10, ten.summary.movedLocally)
        assertTrue(ten.heldMoves.isEmpty())

        nas.files.clear()
        val phone = movedOnNas(11)
        val eleven = completed(phone.sync(nas))

        assertEquals(0, eleven.summary.movedLocally)
        assertEquals(11, eleven.heldMoves.size)
        assertTrue(phone.source.moves.isEmpty())
        val held = eleven.heldMoves.first { it.fromName == "IMG_1.jpg" }
        assertEquals(MoveSide.DEVICE, held.side)
        assertEquals("DCIM/Camera/", held.fromFolder)
        assertEquals("Pictures/Trip/", held.toFolder)
    }

    @Test
    fun `held moves leave uploads and downloads running and change nothing else`() = runTest {
        val phone = movedOnNas(11)
        phone.addFile("new.jpg", 90)
        remotePhoto("theirs.jpg", seed = 91)
        val moved = nas.manifest.items.filterValues { it.relativePath == "Pictures/Trip/" }

        val result = completed(phone.sync(nas))

        assertEquals(1, result.summary.uploaded)
        assertEquals(1, result.summary.downloaded)
        assertEquals(11, result.heldMoves.size)
        assertEquals(moved, nas.manifest.items.filterValues { it.relativePath == "Pictures/Trip/" })
        assertTrue(phone.source.files.none { it.path == "Pictures/Trip/" })
    }

    @Test
    fun `a first sync holds a large move too`() = runTest {
        val phone = phone()
        phone.library(11)
        for (i in 1..11) remotePhoto("IMG_$i.jpg", seed = i + 1, path = "Pictures/Trip/")

        val result = completed(phone.sync(nas, SyncOptions(allowDeletes = false)))

        assertEquals(11, result.heldMoves.size)
        assertTrue(phone.source.moves.isEmpty())
        assertTrue(nas.mediaPuts.isEmpty())
        assertTrue(nas.mediaGets.isEmpty())
    }

    @Test
    fun `confirming runs exactly the previewed moves without transferring the files`() = runTest {
        val phone = movedOnNas(11, size = 15)
        val held = completed(phone.sync(nas)).heldMoves
        val putsBefore = nas.mediaPuts.size

        phone.engine.approveMoves(held.map { it.key })
        val result = completed(phone.sync(nas))

        assertEquals(11, result.summary.movedLocally)
        assertTrue(result.heldMoves.isEmpty())
        assertEquals(putsBefore, nas.mediaPuts.size)
        assertTrue(nas.mediaGets.isEmpty())
        assertEquals(4, phone.source.files.count { it.path == "DCIM/Camera/" })
        assertTrue(phone.repository.moveApprovals.all().isEmpty())
    }

    @Test
    fun `without confirmation the same moves are offered again and nothing changes`() = runTest {
        val phone = movedOnNas(11)
        val first = completed(phone.sync(nas)).heldMoves
        val manifest = nas.manifest
        val rows = phone.rows()

        val second = completed(phone.sync(nas)).heldMoves

        assertEquals(first, second)
        assertEquals(manifest, nas.manifest)
        assertEquals(rows.toSet(), phone.rows().toSet())
        assertTrue(phone.source.moves.isEmpty())
    }

    @Test
    fun `an approval does not cover a destination that changed afterwards`() = runTest {
        val phone = movedOnNas(11)
        phone.engine.approveMoves(completed(phone.sync(nas)).heldMoves.map { it.key })
        // Before the approved run, the other device moves all of them again.
        for ((hash, item) in nas.manifest.items) {
            nas.files["Pictures/Other/${item.displayName}"] = nas.files.remove(item.remotePath)!!
            nas.manifest = nas.manifest.copy(
                revision = nas.manifest.revision + 1,
                items = nas.manifest.items +
                    (hash to item.copy(relativePath = "Pictures/Other/", updatedAtMillis = item.updatedAtMillis + 5_000)),
            )
        }
        now += 10_000

        val result = completed(phone.sync(nas))

        assertEquals(11, result.heldMoves.size)
        assertTrue(phone.source.moves.isEmpty())
    }

    @Test
    fun `moves made in the app reach the NAS without asking`() = runTest {
        val phone = phone()
        val files = phone.library(15)
        phone.sync(nas)
        now += 1_000
        phone.repository.moveItems(files.map { fastHash(it.content) }, "Pictures/Trip/")

        val result = completed(phone.sync(nas))

        assertEquals(15, result.summary.movedOnNas)
        assertTrue(result.heldMoves.isEmpty())
    }

    @Test
    fun `many moves made outside the app are held before they reach the NAS`() = runTest {
        val phone = phone()
        val files = phone.library(15)
        phone.sync(nas)
        now += 1_000
        files.forEach { it.path = "Pictures/Trip/" }

        val result = completed(phone.sync(nas))

        assertEquals(15, result.heldMoves.count { it.side == MoveSide.NAS })
        assertTrue(nas.moves.isEmpty())
        assertTrue(nas.manifest.items.values.all { it.relativePath == "DCIM/Camera/" })
    }

    @Test
    fun `an approved run that loses the NAS finishes later without asking again`() = runTest {
        val phone = phone()
        val files = phone.library(25)
        phone.sync(nas)
        now += 1_000
        files.forEach { it.path = "Pictures/Trip/" }
        phone.engine.approveMoves(completed(phone.sync(nas)).heldMoves.map { it.key })
        nas.dropAfterMoves = 3
        assertTrue(phone.sync(nas) is SyncOutcome.Interrupted)
        nas.dropAfterMoves = null
        nas.reachable = true

        val result = completed(phone.sync(nas))

        assertTrue(result.heldMoves.isEmpty())
        assertEquals(25, nas.moves.size)
    }

    @Test
    fun `held deletes and held moves are confirmed separately`() = runTest {
        val phone = movedOnNas(11, size = 30)
        val items = nas.manifest.items.filterValues { it.relativePath == "DCIM/Camera/" }.entries.take(11)
        nas.manifest = nas.manifest.copy(
            revision = nas.manifest.revision + 1,
            items = nas.manifest.items + items.associate { it.key to it.value.copy(isDeleted = true, updatedAtMillis = now) },
        )
        val both = completed(phone.sync(nas))
        assertEquals(11, both.heldDeletes.size)
        assertEquals(11, both.heldMoves.size)

        val deletesOnly = completed(
            phone.sync(nas, SyncOptions(approvedDeletes = both.heldDeletes.map { it.contentHash }.toSet())),
        )
        assertEquals(11, deletesOnly.summary.deletedLocally)
        assertEquals(11, deletesOnly.heldMoves.size)
        assertEquals(0, deletesOnly.summary.movedLocally)

        phone.engine.approveMoves(deletesOnly.heldMoves.map { it.key })
        assertEquals(11, completed(phone.sync(nas)).summary.movedLocally)
    }
}
