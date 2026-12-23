package com.localgallery.data

import com.localgallery.data.local.MediaDao
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.local.ScannedMedia
import com.localgallery.sync.Hasher
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the UI works with. Built from [MediaEntity]; contains no Android framework types. */
data class MediaItem(
    val contentHash: String,
    val mediaStoreId: Long,
    /** `content://` URI for display, playback and sharing. */
    val uri: String,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateTakenMillis: Long,
    val durationMs: Long,
    val isVideo: Boolean,
    val syncState: MediaSyncState,
) {
    val folderName: String get() = folderNameOf(relativePath)
}

/** A folder ("bucket") of media, e.g. `DCIM/Camera/`. */
data class Album(
    val relativePath: String,
    val name: String,
    val itemCount: Int,
    val cover: MediaItem,
)

/** Outcome of one local scan, for logging and UI messages. */
data class ScanResult(
    val added: Int = 0,
    val updated: Int = 0,
    val tombstoned: Int = 0,
    /** Extra files whose content is identical to one already seen; identity is by content, so one row. */
    val duplicates: Int = 0,
    /** Human-readable reasons for files that could not be read this scan. */
    val errors: List<String> = emptyList(),
    /** True when the scan found nothing at all while rows exist, so deletions were not recorded. */
    val deletionsSkipped: Boolean = false,
    /** True when the scan ran with limited (selected-photos-only) access, so nothing was tombstoned. */
    val partialAccess: Boolean = false,
)

fun folderNameOf(relativePath: String): String =
    relativePath.trimEnd('/').substringAfterLast('/').ifEmpty { "Internal storage" }

/**
 * Single source of truth for the UI. Reads the system media index ([MediaStoreSource]), identifies files by
 * content hash, and mirrors them into Room. The UI only ever sees [MediaItem]s from here.
 */
class GalleryRepository(
    private val dao: MediaDao,
    private val mediaStore: MediaStoreSource,
    private val hasher: Hasher = Hasher(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scanMutex = Mutex()

    /** Visible (non-deleted, locally present) media, newest first. */
    val items: Flow<List<MediaItem>> = dao.observeVisible().map { rows ->
        withContext(defaultDispatcher) { rows.map(::toItem) }
    }

    val albums: Flow<List<Album>> = items.map { list -> withContext(defaultDispatcher) { buildAlbums(list) } }

    /** Emits when the system media index changes. Callers should debounce and then [refresh]. */
    fun deviceChanges(): Flow<Unit> = mediaStore.changes()

    /**
     * Re-reads the device library and updates Room:
     * - new files are hashed and inserted (`PENDING_UPLOAD`);
     * - unchanged files are not re-hashed (matched by MediaStore id + size + modified time);
     * - a changed path/name keeps the same row (identity is the hash, so nothing is re-uploaded) and a
     *   previously synced row becomes `PENDING_MOVE`;
     * - files that disappeared are tombstoned (`PENDING_DELETE` + `deletedAtMillis`), never hard-deleted.
     *
     * With [fullAccess] false (user shared only selected photos) the scan sees a partial library, which is not
     * evidence of deletion, so nothing is tombstoned.
     */
    suspend fun refresh(fullAccess: Boolean = true): ScanResult = scanMutex.withLock { scan(fullAccess) }

    private suspend fun scan(fullAccess: Boolean): ScanResult {
        val scanned = mediaStore.queryAll()
        val linked = dao.getAllLinked()
        val byMediaStoreId = linked.associateBy { it.mediaStoreId }
        val now = clock()

        val seenHashes = HashSet<String>()
        val pending = ArrayList<MediaEntity>()
        var added = 0
        var updated = 0
        var duplicates = 0
        val errors = ArrayList<String>()

        suspend fun flush(force: Boolean = false) {
            if (pending.isNotEmpty() && (force || pending.size >= BATCH_SIZE)) {
                dao.upsertAll(pending.toList())
                pending.clear()
            }
        }

        fun isUnchanged(s: ScannedMedia): Boolean {
            val known = byMediaStoreId[s.mediaStoreId] ?: return false
            return known.sizeBytes == s.sizeBytes && known.lastModifiedMillis == s.lastModifiedMillis
        }

        // Pass 1: files we already know. Doing these first keeps duplicate-content files deterministic.
        val (unchanged, fresh) = scanned.partition(::isUnchanged)
        for (s in unchanged) {
            val known = byMediaStoreId.getValue(s.mediaStoreId)
            seenHashes += known.contentHash
            val merged = known.merge(s, now)
            if (merged != known) {
                pending += merged
                updated++
                flush()
            }
        }

        // Pass 2: new or modified files need hashing.
        for (s in fresh) {
            val hash = try {
                hashOf(s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors += "${s.relativePath}${s.displayName}: ${e.message ?: e.javaClass.simpleName}"
                // Keep any existing row for this file alive; failing to read it is not a deletion.
                byMediaStoreId[s.mediaStoreId]?.let { seenHashes += it.contentHash }
                continue
            }
            if (!seenHashes.add(hash)) {
                duplicates++
                continue
            }
            val prior = dao.get(hash)
            if (prior == null) {
                pending += newEntity(hash, s, now)
                added++
            } else {
                pending += prior.merge(s, now)
                updated++
            }
            flush()
        }
        flush(force = true)

        // Tombstone whatever vanished. Refuse when the scan is completely empty but we have rows: that
        // looks like a revoked permission or unavailable storage, not a user deleting everything.
        val missing = linked.filter { it.contentHash !in seenHashes && !it.syncState.isDeleted }
        val deletionsSkipped = scanned.isEmpty() && linked.isNotEmpty()
        var tombstoned = 0
        if (fullAccess && !deletionsSkipped && missing.isNotEmpty()) {
            dao.upsertAll(
                missing.map {
                    it.copy(
                        syncState = MediaSyncState.PENDING_DELETE,
                        deletedAtMillis = now,
                        updatedAtMillis = now,
                    )
                },
            )
            tombstoned = missing.size
        }

        return ScanResult(added, updated, tombstoned, duplicates, errors, deletionsSkipped, partialAccess = !fullAccess)
    }

    private suspend fun hashOf(s: ScannedMedia): String = withContext(ioDispatcher) {
        mediaStore.openForHashing(s.mediaStoreId, s.isVideo).use { hasher.fastHash(it) }
    }

    private fun newEntity(hash: String, s: ScannedMedia, now: Long) = MediaEntity(
        contentHash = hash,
        displayName = s.displayName,
        relativePath = s.relativePath,
        mimeType = s.mimeType,
        sizeBytes = s.sizeBytes,
        dateTakenMillis = s.dateTakenMillis,
        lastModifiedMillis = s.lastModifiedMillis,
        mediaStoreId = s.mediaStoreId,
        syncState = MediaSyncState.PENDING_UPLOAD,
        updatedAtMillis = now,
        durationMs = s.durationMs,
    )

    /** Applies fresh device metadata to an existing row; returns `this` untouched if nothing changed. */
    private fun MediaEntity.merge(s: ScannedMedia, now: Long): MediaEntity {
        val moved = relativePath != s.relativePath || displayName != s.displayName
        val state = when {
            syncState.isDeleted -> MediaSyncState.PENDING_UPLOAD // the file is back
            moved && syncState == MediaSyncState.SYNCED -> MediaSyncState.PENDING_MOVE
            else -> syncState
        }
        val merged = copy(
            displayName = s.displayName,
            relativePath = s.relativePath,
            mimeType = s.mimeType,
            sizeBytes = s.sizeBytes,
            dateTakenMillis = s.dateTakenMillis,
            lastModifiedMillis = s.lastModifiedMillis,
            mediaStoreId = s.mediaStoreId,
            durationMs = s.durationMs,
            syncState = state,
            deletedAtMillis = if (syncState.isDeleted) null else deletedAtMillis,
        )
        return if (merged == this) this else merged.copy(updatedAtMillis = now)
    }

    private fun toItem(e: MediaEntity): MediaItem {
        val id = checkNotNull(e.mediaStoreId) { "Visible rows always have a mediaStoreId" }
        return MediaItem(
            contentHash = e.contentHash,
            mediaStoreId = id,
            uri = mediaStore.uriFor(id, e.isVideo),
            displayName = e.displayName,
            relativePath = e.relativePath,
            mimeType = e.mimeType,
            sizeBytes = e.sizeBytes,
            dateTakenMillis = e.dateTakenMillis,
            durationMs = e.durationMs,
            isVideo = e.isVideo,
            syncState = e.syncState,
        )
    }

    private fun buildAlbums(items: List<MediaItem>): List<Album> =
        items.groupBy { it.relativePath }
            .map { (path, list) ->
                // `items` is newest-first, so the first element is the cover.
                Album(path, folderNameOf(path), list.size, list.first())
            }
            .sortedByDescending { it.cover.dateTakenMillis }

    private companion object {
        const val BATCH_SIZE = 100
    }
}
