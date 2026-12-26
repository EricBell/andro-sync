package com.localgallery.data

import com.localgallery.data.local.DeleteResult
import com.localgallery.data.local.MediaDao
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaMetadata
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.local.ScannedMedia
import com.localgallery.sync.ByteArraySource
import com.localgallery.sync.Hasher
import com.localgallery.sync.RandomAccessSource
import android.content.IntentSender
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory stand-in for the Room DAO with the same visibility rules as the real query. */
class FakeMediaDao : MediaDao {
    val table = MutableStateFlow<Map<String, MediaEntity>>(emptyMap())

    override fun observeVisible(): Flow<List<MediaEntity>> = table.map { rows ->
        rows.values
            .filter { it.mediaStoreId != null && !it.syncState.isDeleted }
            .sortedWith(compareByDescending<MediaEntity> { it.dateTakenMillis }.thenBy { it.displayName })
    }

    override suspend fun getAllLinked() = table.value.values.filter { it.mediaStoreId != null }
    override suspend fun getAll() = table.value.values.toList()
    override suspend fun get(hash: String) = table.value[hash]
    override suspend fun upsertAll(rows: List<MediaEntity>) {
        table.value = table.value + rows.associateBy { it.contentHash }
    }
}

class FakeFile(
    val id: Long,
    var name: String,
    var path: String,
    var content: ByteArray,
    var lastModified: Long = 1_000L,
    var readable: Boolean = true,
    val isVideo: Boolean = false,
    var taken: Long = 5_000L,
) {
    fun toScanned() = ScannedMedia(
        mediaStoreId = id,
        displayName = name,
        relativePath = path,
        mimeType = if (isVideo) "video/mp4" else "image/jpeg",
        sizeBytes = content.size.toLong(),
        dateTakenMillis = taken,
        lastModifiedMillis = lastModified,
        durationMs = if (isVideo) 15_000 else 0,
        isVideo = isVideo,
    )
}

class FakeMediaStoreSource : MediaStoreSource {
    val files = mutableListOf<FakeFile>()
    var opens = 0
    private var nextId = 1_000L

    // What sync did to the "phone", for assertions.
    val created = mutableListOf<String>()
    val moves = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    var deleteResult: DeleteResult? = null
    /** When set, new items are renamed like Android does on a name clash. */
    var renameOnCreate = false
    /** When set, createItem rejects the folder like Android does for disallowed roots. */
    var rejectFolders = false
    /** When set, downloaded bytes are corrupted after being written. */
    var corruptOnCreate = false
    /** When set, move() throws like Android does for a file this app may not change. */
    var failMoves = false

    override suspend fun queryAll() = files.map { it.toScanned() }
    override fun uriFor(mediaStoreId: Long, isVideo: Boolean) = "content://fake/${if (isVideo) "v" else "i"}/$mediaStoreId"
    override fun changes(): Flow<Unit> = emptyFlow()

    override suspend fun readMetadata(mediaStoreId: Long, isVideo: Boolean) = MediaMetadata()

    /** Runs before every read for hashing, e.g. to keep changing a file. */
    var beforeHashing: (() -> Unit)? = null

    override fun openForHashing(mediaStoreId: Long, isVideo: Boolean): RandomAccessSource {
        beforeHashing?.invoke()
        opens++
        val file = files.firstOrNull { it.id == mediaStoreId } ?: throw IOException("gone")
        if (!file.readable) throw IOException("permission denied")
        return ByteArraySource(file.content)
    }

    override fun openForUpload(mediaStoreId: Long, isVideo: Boolean): InputStream {
        val file = files.firstOrNull { it.id == mediaStoreId } ?: throw IOException("gone")
        return ByteArrayInputStream(file.content)
    }

    /** What each file looks like, by MediaStore id; a missing one cannot be decoded. */
    val pictures = HashMap<Long, com.localgallery.data.Fingerprint>()
    var examined = 0
    override fun fingerprint(mediaStoreId: Long, isVideo: Boolean, durationMs: Long): com.localgallery.data.Fingerprint {
        examined++
        return pictures[mediaStoreId] ?: throw IOException("cannot decode")
    }

    override suspend fun readFileMetadata(file: java.io.File, isVideo: Boolean) = MediaMetadata()
    override fun fingerprintFile(file: java.io.File, isVideo: Boolean): Pair<com.localgallery.data.Fingerprint, Long> =
        throw IOException("cannot decode")

    override fun nameTaken(relativePath: String, displayName: String) =
        files.any { it.path.equals(relativePath, true) && it.name.equals(displayName, true) }

    var originalsReadable = true
    override fun canReadOriginals() = originalsReadable
    override fun openOriginal(mediaStoreId: Long, isVideo: Boolean): InputStream = openForUpload(mediaStoreId, isVideo)

    override suspend fun createItem(
        relativePath: String,
        displayName: String,
        mimeType: String,
        isVideo: Boolean,
        dateTakenMillis: Long,
        write: suspend (OutputStream) -> Unit,
    ): ScannedMedia {
        require(!rejectFolders) { "folder not allowed" }
        val out = ByteArrayOutputStream()
        write(out)
        val bytes = out.toByteArray().also { if (corruptOnCreate && it.isNotEmpty()) it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        val name = if (renameOnCreate) "(1) $displayName" else displayName
        val file = FakeFile(nextId++, name, relativePath, bytes, lastModified = 2_000L, isVideo = isVideo, taken = dateTakenMillis)
        files += file
        created += relativePath + name
        return file.toScanned()
    }

    override suspend fun move(mediaStoreId: Long, isVideo: Boolean, relativePath: String, displayName: String) {
        if (failMoves) throw SecurityException("not allowed to move")
        val file = files.first { it.id == mediaStoreId }
        moves += "${file.path}${file.name} -> $relativePath$displayName"
        file.path = relativePath
        file.name = displayName
    }

    override suspend fun delete(mediaStoreId: Long, isVideo: Boolean): DeleteResult {
        deleteResult?.let { return it }
        val file = files.firstOrNull { it.id == mediaStoreId } ?: return DeleteResult.AlreadyGone
        files.remove(file)
        deleted += file.path + file.name
        return DeleteResult.Deleted
    }

    override fun deleteRequest(items: List<Pair<Long, Boolean>>): IntentSender? = null
}

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryRepositoryTest {
    private val dao = FakeMediaDao()
    private val source = FakeMediaStoreSource()
    private var now = 10_000L

    private fun TestScope.repo() = GalleryRepository(
        dao = dao,
        mediaStore = source,
        hasher = Hasher(),
        clock = { now },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
    )

    private fun bytes(seed: Int, size: Int = 2_000) = ByteArray(size) { i -> (i * seed + seed).toByte() }

    private fun rows() = dao.table.value.values.toList()

    @Test
    fun `new files are hashed and stored as PENDING_UPLOAD with their metadata`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += FakeFile(2, "b.mp4", "DCIM/Camera/", bytes(5), isVideo = true)

        val result = repo().refresh()

        assertEquals(2, result.added)
        assertEquals(2, rows().size)
        val a = rows().single { it.displayName == "a.jpg" }
        assertEquals(64, a.contentHash.length)
        assertEquals(MediaSyncState.PENDING_UPLOAD, a.syncState)
        assertEquals("DCIM/Camera/", a.relativePath)
        assertEquals(1L, a.mediaStoreId)
        assertEquals(now, a.updatedAtMillis)
        val video = rows().single { it.displayName == "b.mp4" }
        assertTrue(video.isVideo)
        assertEquals(15_000L, video.durationMs)
    }

    @Test
    fun `an unchanged library is not re-hashed on the next scan`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        val repo = repo()
        repo.refresh()
        val before = rows()
        source.opens = 0

        val result = repo.refresh()

        assertEquals(0, source.opens)
        assertEquals(ScanResult(), result)
        assertEquals(before, rows())
    }

    @Test
    fun `renaming or moving a file keeps the same row and does not re-hash it`() = runTest {
        val file = FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += file
        val repo = repo()
        repo.refresh()
        val original = rows().single()
        // Pretend it was synced, then the user moves it in another app (same MediaStore id).
        dao.upsertAll(listOf(original.copy(syncState = MediaSyncState.SYNCED)))
        source.opens = 0
        file.path = "Pictures/Vacation/"
        file.name = "beach.jpg"
        now = 20_000L

        repo.refresh()

        assertEquals(0, source.opens)
        val moved = rows().single()
        assertEquals(original.contentHash, moved.contentHash)
        assertEquals("Pictures/Vacation/", moved.relativePath)
        assertEquals("beach.jpg", moved.displayName)
        assertEquals(MediaSyncState.PENDING_MOVE, moved.syncState)
        assertEquals(20_000L, moved.updatedAtMillis)
    }

    @Test
    fun `a never-synced file that moves stays PENDING_UPLOAD`() = runTest {
        val file = FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += file
        val repo = repo()
        repo.refresh()
        file.path = "Pictures/Vacation/"

        repo.refresh()

        assertEquals(MediaSyncState.PENDING_UPLOAD, rows().single().syncState)
    }

    @Test
    fun `a move that gets a new MediaStore id is matched by content hash, not duplicated`() = runTest {
        val content = bytes(3)
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", content)
        val repo = repo()
        repo.refresh()
        val original = rows().single()
        dao.upsertAll(listOf(original.copy(syncState = MediaSyncState.SYNCED)))
        // A file manager moves it: the old row disappears and the same bytes show up with a new id.
        source.files.clear()
        source.files += FakeFile(99, "a.jpg", "Pictures/Vacation/", content)

        val result = repo.refresh()

        assertEquals(0, result.tombstoned)
        val row = rows().single()
        assertEquals(original.contentHash, row.contentHash)
        assertEquals(99L, row.mediaStoreId)
        assertEquals("Pictures/Vacation/", row.relativePath)
        assertEquals(MediaSyncState.PENDING_MOVE, row.syncState)
    }

    @Test
    fun `a file that disappears is tombstoned, never hard-deleted`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += FakeFile(2, "b.jpg", "DCIM/Camera/", bytes(4))
        val repo = repo()
        repo.refresh()
        source.files.removeAll { it.id == 2L }
        now = 30_000L

        val result = repo.refresh()

        assertEquals(1, result.tombstoned)
        assertEquals(2, rows().size) // the row is still there
        val gone = rows().single { it.displayName == "b.jpg" }
        assertEquals(MediaSyncState.PENDING_DELETE, gone.syncState)
        assertEquals(30_000L, gone.deletedAtMillis)
        assertEquals(listOf("a.jpg"), repo.items.first().map { it.displayName })

        // Scanning again must not touch it a second time.
        now = 40_000L
        assertEquals(0, repo.refresh().tombstoned)
        assertEquals(30_000L, rows().single { it.displayName == "b.jpg" }.deletedAtMillis)
    }

    @Test
    fun `an empty scan never tombstones existing rows`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        val repo = repo()
        repo.refresh()
        source.files.clear() // e.g. permission revoked or storage unavailable

        val result = repo.refresh()

        assertTrue(result.deletionsSkipped)
        assertEquals(0, result.tombstoned)
        assertEquals(MediaSyncState.PENDING_UPLOAD, rows().single().syncState)
    }

    @Test
    fun `a limited-access scan never tombstones files it cannot see`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += FakeFile(2, "b.jpg", "DCIM/Camera/", bytes(4))
        val repo = repo()
        repo.refresh()
        // The user later shares only photo A: B is hidden from us, not deleted.
        source.files.removeAll { it.id == 2L }

        val result = repo.refresh(fullAccess = false)

        assertTrue(result.partialAccess)
        assertEquals(0, result.tombstoned)
        assertTrue(rows().all { it.syncState == MediaSyncState.PENDING_UPLOAD })
        assertEquals(2, rows().size)

        // Once full access is back and B is genuinely gone, it is tombstoned as usual.
        assertEquals(1, repo.refresh(fullAccess = true).tombstoned)
    }

    @Test
    fun `a limited-access scan still adds the files it can see`() = runTest {
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))

        val result = repo().refresh(fullAccess = false)

        assertEquals(1, result.added)
        assertEquals(1, rows().size)
    }

    @Test
    fun `identical content in two places is one row and stays stable across scans`() = runTest {
        val content = bytes(7)
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", content)
        source.files += FakeFile(2, "copy.jpg", "Download/", content)
        val repo = repo()

        val first = repo.refresh()
        val rowAfterFirst = rows().single()
        val second = repo.refresh()
        val third = repo.refresh()

        assertEquals(1, first.added)
        assertEquals(1, first.duplicates)
        assertEquals(1, rows().size)
        // The duplicate is re-checked each scan but must not make the row flip between files.
        assertEquals(1, second.duplicates)
        assertEquals(1, third.duplicates)
        assertEquals(rowAfterFirst.mediaStoreId, rows().single().mediaStoreId)
        assertEquals(rowAfterFirst.relativePath, rows().single().relativePath)
    }

    @Test
    fun `an unreadable file is reported and does not stop the others or delete its row`() = runTest {
        val bad = FakeFile(1, "bad.jpg", "DCIM/Camera/", bytes(3))
        source.files += bad
        source.files += FakeFile(2, "ok.jpg", "DCIM/Camera/", bytes(4))
        val repo = repo()
        repo.refresh()
        assertEquals(2, rows().size)
        // The first file is edited (so it needs re-hashing) and becomes unreadable at the same time.
        bad.content = bytes(9)
        bad.lastModified = 2_000L
        bad.readable = false

        val result = repo.refresh()

        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single().contains("bad.jpg"))
        assertEquals(0, result.tombstoned)
        assertEquals(2, rows().size)
        assertTrue(rows().none { it.syncState.isDeleted })
    }

    @Test
    fun `a deleted file that comes back is restored with its tombstone cleared`() = runTest {
        val content = bytes(3)
        val file = FakeFile(1, "a.jpg", "DCIM/Camera/", content)
        source.files += file
        source.files += FakeFile(2, "keep.jpg", "DCIM/Camera/", bytes(4))
        val repo = repo()
        repo.refresh()
        source.files.remove(file)
        repo.refresh()
        assertEquals(MediaSyncState.PENDING_DELETE, rows().single { it.displayName == "a.jpg" }.syncState)

        source.files += FakeFile(5, "a.jpg", "DCIM/Camera/", content)
        repo.refresh()

        val restored = rows().single { it.displayName == "a.jpg" }
        assertEquals(MediaSyncState.PENDING_UPLOAD, restored.syncState)
        assertNull(restored.deletedAtMillis)
        assertEquals(5L, restored.mediaStoreId)
    }

    @Test
    fun `editing a file produces a new identity and tombstones the old content`() = runTest {
        val file = FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        source.files += file
        val repo = repo()
        repo.refresh()
        val oldHash = rows().single().contentHash
        file.content = bytes(8, size = 2_500)
        file.lastModified = 9_000L

        val result = repo.refresh()

        assertEquals(1, result.added)
        assertEquals(1, result.tombstoned)
        assertEquals(MediaSyncState.PENDING_DELETE, dao.table.value.getValue(oldHash).syncState)
        assertEquals(1, repo.items.first().size)
    }

    @Test
    fun `items and albums are exposed newest first with content URIs`() = runTest {
        source.files += FakeFile(1, "old.jpg", "DCIM/Camera/", bytes(3), taken = 1_000L)
        source.files += FakeFile(2, "new.jpg", "DCIM/Camera/", bytes(4), taken = 9_000L)
        source.files += FakeFile(3, "shot.png", "Pictures/Screenshots/", bytes(5), taken = 5_000L)
        val repo = repo()
        repo.refresh()

        val items = repo.items.first()
        assertEquals(listOf("new.jpg", "shot.png", "old.jpg"), items.map { it.displayName })
        assertEquals("content://fake/i/2", items.first().uri)
        assertEquals("Camera", items.first().folderName)

        val albums = repo.albums.first()
        assertEquals(listOf("Camera", "Screenshots"), albums.map { it.name })
        assertEquals(2, albums.first().itemCount)
        assertEquals("new.jpg", albums.first().cover.displayName)
        assertEquals(repo.items.first().filter { it.relativePath == albums.first().relativePath }.minOf { it.dateTakenMillis }, albums.first().createdMillis)
        assertNotNull(albums.single { it.name == "Screenshots" })
    }

    // ---- Milestone 4: edits made in the app ----

    private suspend fun GalleryRepository.scanned(vararg files: FakeFile): List<String> {
        source.files += files
        refresh()
        return files.map { f -> rows().single { it.mediaStoreId == f.id }.contentHash }
    }

    @Test
    fun `deleting in the app removes the file and keeps a flagged tombstone row`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))
        now += 500

        val outcome = repo.deleteItems(listOf(hash))

        assertEquals(1, outcome.deleted)
        assertTrue(source.files.isEmpty())
        val row = rows().single()
        assertEquals(MediaSyncState.PENDING_DELETE, row.syncState)
        assertTrue(row.userDeleted)
        assertEquals(now, row.deletedAtMillis)
        assertTrue(repo.items.first().isEmpty())
    }

    @Test
    fun `a failed delete leaves the row untouched and says why`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))
        source.deleteResult = DeleteResult.Failed("disk error")

        val outcome = repo.deleteItems(listOf(hash))

        assertEquals(0, outcome.deleted)
        assertEquals(1, outcome.failed.size)
        assertTrue(outcome.failed.single().contains("disk error"))
        assertEquals(MediaSyncState.PENDING_UPLOAD, rows().single().syncState)
    }

    @Test
    fun `a deleted file that comes back is no longer a deliberate delete`() = runTest {
        val repo = repo()
        val file = FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3))
        val (hash) = repo.scanned(file)
        repo.deleteItems(listOf(hash))
        source.files += file // restored from somewhere

        repo.refresh()

        val row = rows().single()
        assertEquals(MediaSyncState.PENDING_UPLOAD, row.syncState)
        assertFalse(row.userDeleted)
        assertNull(row.deletedAtMillis)
    }

    @Test
    fun `moving in the app changes the location and queues a move for a synced file`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))
        dao.upsertAll(listOf(dao.get(hash)!!.copy(syncState = MediaSyncState.SYNCED)))
        now += 500

        val outcome = repo.moveItems(listOf(hash), "Pictures/Trips")

        assertEquals(1, outcome.moved)
        val row = rows().single()
        assertEquals("Pictures/Trips/", row.relativePath)
        assertEquals(MediaSyncState.PENDING_MOVE, row.syncState)
        assertEquals(now, row.updatedAtMillis)
        assertEquals(listOf("DCIM/Camera/a.jpg -> Pictures/Trips/a.jpg"), source.moves)
        // The next scan must see this as already done, not as a second move.
        repo.refresh()
        assertEquals(1, source.moves.size)
        assertEquals(MediaSyncState.PENDING_MOVE, rows().single().syncState)
    }

    @Test
    fun `a never-synced file stays PENDING_UPLOAD after a move`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))

        repo.moveItems(listOf(hash), "Pictures/")

        assertEquals(MediaSyncState.PENDING_UPLOAD, rows().single().syncState)
    }

    @Test
    fun `moving into a folder that already has that name adds a suffix instead of overwriting`() = runTest {
        val repo = repo()
        val (a, b) = repo.scanned(
            FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)),
            FakeFile(2, "a.jpg", "Pictures/Trips/", bytes(5)),
        )

        val outcome = repo.moveItems(listOf(a), "Pictures/Trips/")

        assertEquals(1, outcome.moved)
        assertEquals(1, outcome.renamed)
        assertEquals("a (1).jpg", dao.get(a)!!.displayName)
        assertEquals("a.jpg", dao.get(b)!!.displayName)
    }

    @Test
    fun `moving several files with the same name keeps them all`() = runTest {
        val repo = repo()
        val (a, b) = repo.scanned(
            FakeFile(1, "x.jpg", "DCIM/One/", bytes(3)),
            FakeFile(2, "x.jpg", "DCIM/Two/", bytes(5)),
        )

        val outcome = repo.moveItems(listOf(a, b), "Pictures/")

        assertEquals(2, outcome.moved)
        assertEquals(setOf("x.jpg", "x (1).jpg"), listOf(a, b).map { dao.get(it)!!.displayName }.toSet())
    }

    @Test
    fun `moving into the folder a file is already in does nothing`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))

        val outcome = repo.moveItems(listOf(hash), "DCIM/Camera/")

        assertEquals(0, outcome.moved)
        assertEquals(1, outcome.alreadyThere)
        assertTrue(source.moves.isEmpty())
    }

    @Test
    fun `an invalid folder name moves nothing`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))

        val outcome = repo.moveItems(listOf(hash), "Pictures/../x")

        assertEquals(0, outcome.moved)
        assertEquals(1, outcome.failed.size)
        assertTrue(source.moves.isEmpty())
    }

    @Test
    fun `a move Android refuses is reported and the row stays where it was`() = runTest {
        val repo = repo()
        val (hash) = repo.scanned(FakeFile(1, "a.jpg", "DCIM/Camera/", bytes(3)))
        source.failMoves = true

        val outcome = repo.moveItems(listOf(hash), "Pictures/")

        assertEquals(0, outcome.moved)
        assertEquals(1, outcome.failed.size)
        assertEquals("DCIM/Camera/", rows().single().relativePath)
    }
}
