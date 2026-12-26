package com.localgallery.data

import com.localgallery.data.local.MediaDao
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaMetadata
import com.localgallery.data.local.DeleteResult
import com.localgallery.data.local.FingerprintStore
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.local.ScannedMedia
import android.content.IntentSender
import com.localgallery.sync.Hasher
import com.localgallery.sync.SystemDeleteItem
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
    /** Android has no dependable folder creation date, so this is when the oldest item in it was taken. */
    val createdMillis: Long = cover.dateTakenMillis,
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

/** What happened when the user deleted items in the app. */
data class DeleteOutcome(
    /** Items removed from the phone and queued for the NAS. */
    val deleted: Int = 0,
    /** Items Android wants the user to approve first (no All Files Access); nothing was changed for them yet. */
    val needsApproval: List<SystemDeleteItem> = emptyList(),
    /** One readable line per item that could not be deleted. */
    val failed: List<String> = emptyList(),
)

/** What happened when the user moved items to another folder. */
data class MoveOutcome(
    val moved: Int = 0,
    /** Items that got a different file name because the folder already had one with that name. */
    val renamed: Int = 0,
    /** Items already in the target folder; nothing to do. */
    val alreadyThere: Int = 0,
    val failed: List<String> = emptyList(),
    /** Where each moved item came from, so the move can be undone. */
    val movedFrom: List<FilePlace> = emptyList(),
)

/** A folder and name an item had. */
data class FilePlace(val contentHash: String, val relativePath: String, val displayName: String)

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
    private val fingerprints: FingerprintStore = FingerprintStore(),
    /** Moves sync may make without asking; the ones made here are added as they happen. */
    val moveApprovals: MoveApprovals = MoveApprovals(),
) {
    private val scanMutex = Mutex()

    /** Visible (non-deleted, locally present) media, newest first. */
    val items: Flow<List<MediaItem>> = dao.observeVisible().map { rows ->
        withContext(defaultDispatcher) { rows.map(::toItem) }
    }

    val albums: Flow<List<Album>> = items.map { list -> withContext(defaultDispatcher) { buildAlbums(list) } }

    /** What the file itself records. Throws [java.io.IOException] if it cannot be read. */
    suspend fun metadata(item: MediaItem): MediaMetadata = mediaStore.readMetadata(item.mediaStoreId, item.isVideo)

    /** [metadata] for a fetched NAS copy. */
    suspend fun fileMetadata(file: java.io.File, isVideo: Boolean): MediaMetadata = mediaStore.readFileMetadata(file, isVideo)

    /** Whether a fetched NAS copy looks like [item]. */
    suspend fun compareWithFile(item: MediaItem, file: java.io.File, isVideo: Boolean): FileComparison = withContext(ioDispatcher) {
        val other = try {
            mediaStore.fingerprintFile(file, isVideo)
        } catch (e: java.io.IOException) {
            null
        }
        val mine = fingerprint(item)
        val noun = if (isVideo) "recording" else "picture"
        val text = when {
            item.isVideo != isVideo -> "Different: one is a photo and one a video."
            other == null || mine == null || !other.first.isUsable || !mine.isUsable -> "Couldn't compare the two."
            (!isVideo || abs(item.durationMs - other.second) <= 500) &&
                (mine.difference(other.first) ?: Double.MAX_VALUE) <= SAME_PICTURE_LIMIT -> "Looks like the same $noun."
            else -> "These look different."
        }
        FileComparison(text, other?.second ?: 0)
    }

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

    /**
     * Deletes items the user chose in the app. The file is removed from the phone and the row becomes a tombstone
     * (`PENDING_DELETE`, never hard-deleted) flagged as the user's own choice; the next sync moves the NAS copy to
     * `.trash/` and tells the other device. Items Android needs the user to approve are returned in
     * [DeleteOutcome.needsApproval] and left untouched until [confirmDeleted].
     */
    suspend fun deleteItems(hashes: Collection<String>): DeleteOutcome = scanMutex.withLock {
        val now = clock()
        val changed = ArrayList<MediaEntity>()
        val needsApproval = ArrayList<SystemDeleteItem>()
        val failed = ArrayList<String>()
        for (hash in hashes.distinct()) {
            val row = dao.get(hash) ?: continue
            val id = row.mediaStoreId
            if (id == null || row.syncState.isDeleted) continue
            when (val result = mediaStore.delete(id, row.isVideo)) {
                DeleteResult.Deleted, DeleteResult.AlreadyGone -> changed += row.asUserDeleted(now)
                DeleteResult.NeedsUserConfirmation -> needsApproval += SystemDeleteItem(hash, id, row.isVideo, row.displayName)
                is DeleteResult.Failed -> failed += "${row.displayName}: ${result.message}"
            }
        }
        if (changed.isNotEmpty()) dao.upsertAll(changed)
        DeleteOutcome(deleted = changed.size, needsApproval = needsApproval, failed = failed)
    }

    /** Android's own "allow this app to delete these files" prompt for [DeleteOutcome.needsApproval], or null. */
    fun deleteRequest(items: List<SystemDeleteItem>): IntentSender? =
        mediaStore.deleteRequest(items.map { it.mediaStoreId to it.isVideo })

    /** The user approved Android's prompt for [hashes]: Android has now deleted the files, so record it. */
    suspend fun confirmDeleted(hashes: Collection<String>): Int = scanMutex.withLock {
        val now = clock()
        // The system may already have told the scan the file is gone (PENDING_DELETE); the user's choice still counts.
        val rows = hashes.distinct().mapNotNull { dao.get(it) }
            .filter { it.syncState != MediaSyncState.DELETED_TOMBSTONE }
            .map { it.asUserDeleted(it.deletedAtMillis ?: now) }
        if (rows.isNotEmpty()) dao.upsertAll(rows)
        rows.size
    }

    /** True while the folder [prefix] still holds files, or deletes from it that the NAS has not heard of. */
    suspend fun stillUses(prefix: String): Boolean = dao.getAll().any {
        it.relativePath.startsWith(prefix) &&
            (it.syncState == MediaSyncState.PENDING_DELETE || it.mediaStoreId != null && !it.syncState.isDeleted)
    }

    /**
     * Moves items into [targetPath] (such as `Pictures/Trips/`) by changing their `MediaStore` location. The bytes
     * are never touched, so sync only tells the NAS to `MOVE` the file. A name already used in the target folder
     * gets a numeric suffix instead of overwriting anything.
     */
    suspend fun moveItems(hashes: Collection<String>, targetPath: String): MoveOutcome = scanMutex.withLock {
        val target = MoveTargets.normalize(targetPath)
            ?: return@withLock MoveOutcome(failed = listOf("That is not a valid folder name."))
        relocate(hashes.distinct().map { FilePlace(it, target, "") })
    }

    /** Puts moved items back in the folders, and under the names, they came from. */
    suspend fun moveBack(places: List<FilePlace>): MoveOutcome = scanMutex.withLock { relocate(places) }

    /** Moves each item to its place; an empty name keeps the one it has. The caller holds [scanMutex]. */
    private suspend fun relocate(places: List<FilePlace>): MoveOutcome {
        val now = clock()
        val taken = HashMap<String, MutableSet<String>>()
        val linked = dao.getAllLinked()
        val changed = ArrayList<MediaEntity>()
        val movedFrom = ArrayList<FilePlace>()
        val failed = ArrayList<String>()
        var renamed = 0
        var alreadyThere = 0
        for (place in places) {
            val hash = place.contentHash
            val target = place.relativePath
            val row = dao.get(hash) ?: continue
            val id = row.mediaStoreId
            if (id == null || row.syncState.isDeleted) continue
            if (row.relativePath == target) {
                alreadyThere++
                continue
            }
            val names = taken.getOrPut(target) {
                linked.filter { !it.syncState.isDeleted && it.relativePath == target }.mapTo(HashSet()) { it.displayName }
            }
            val wanted = place.displayName.ifEmpty { row.displayName }
            val name = MoveTargets.uniqueName(wanted, names)
            try {
                mediaStore.move(id, row.isVideo, target, name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += "${row.displayName}: ${e.message ?: e.javaClass.simpleName}"
                continue
            }
            names += name
            if (name != wanted) renamed++
            movedFrom += FilePlace(hash, row.relativePath, row.displayName)
            changed += row.copy(
                relativePath = target,
                displayName = name,
                syncState = if (row.syncState == MediaSyncState.SYNCED) MediaSyncState.PENDING_MOVE else row.syncState,
                updatedAtMillis = now,
            )
        }
        if (changed.isNotEmpty()) {
            dao.upsertAll(changed)
            // The user chose these, so the move limit does not hold them when sync repeats them on the NAS.
            moveApprovals.add(changed.map { MoveKey(it.contentHash, MoveSide.NAS, it.relativePath + it.displayName) })
        }
        return MoveOutcome(changed.size, renamed, alreadyThere, failed, movedFrom)
    }

    /**
     * Finds files that are byte-for-byte copies of one the app shows. The fast hash only narrows the search; a file
     * is listed only when its full SHA-256 equals that of the kept copy. Changes nothing.
     */
    suspend fun findDuplicates(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): DuplicateScan = withContext(ioDispatcher) {
        if (!mediaStore.canReadOriginals()) return@withContext DuplicateScan(allowed = false)
        val errors = ArrayList<String>()
        fun <T> attempt(s: ScannedMedia, read: () -> T): T? = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors += "${s.relativePath}${s.displayName}: ${e.message ?: e.javaClass.simpleName}"
            null
        }

        // Only files of equal size can be identical.
        val sameSize = mediaStore.queryAll().groupBy { it.sizeBytes to it.isVideo }.values.filter { it.size > 1 }.flatten()
        val alike = sameSize
            .mapNotNull { s ->
                ensureActive()
                attempt(s) { mediaStore.openForHashing(s.mediaStoreId, s.isVideo).use { hasher.fastHash(it) } }?.let { it to s }
            }
            .groupBy({ it.first }, { it.second })
            .filterValues { it.size > 1 }

        val total = alike.values.sumOf { it.size }
        var done = 0
        fun fullHashOf(s: ScannedMedia): String? {
            ensureActive()
            onProgress(done++, total)
            return attempt(s) { mediaStore.openOriginal(s.mediaStoreId, s.isVideo).use { hasher.fullHash(it) } }
        }

        val extras = ArrayList<ExtraCopy>()
        for ((hash, files) in alike) {
            val row = dao.get(hash)?.takeUnless { it.syncState.isDeleted } ?: continue
            val kept = files.firstOrNull { it.mediaStoreId == row.mediaStoreId } ?: continue
            val keptFull = fullHashOf(kept) ?: continue
            for (file in files) {
                // Two entries for one path would be one file on disk: removing "the other" would remove the kept one.
                if (file.mediaStoreId == kept.mediaStoreId) continue
                if (file.relativePath == kept.relativePath && file.displayName == kept.displayName) continue
                if (fullHashOf(file) != keptFull) continue
                extras += ExtraCopy(
                    hash, file.mediaStoreId, file.isVideo, file.displayName, file.relativePath, file.sizeBytes,
                    file.lastModifiedMillis, kept.mediaStoreId, kept.displayName, kept.relativePath, kept.lastModifiedMillis,
                )
            }
        }
        DuplicateScan(extras, errors)
    }

    /**
     * Removes extra copies found by [findDuplicates]. The photo or video itself is not deleted: its record still
     * points at the kept file, so there is no tombstone and the NAS and the other device never hear of this.
     * An extra is skipped if it or the kept copy changed since it was checked.
     */
    suspend fun removeDuplicates(extras: List<ExtraCopy>): RemovalOutcome = scanMutex.withLock {
        val files = mediaStore.queryAll().associateBy { it.mediaStoreId }
        var removed = 0
        var skipped = 0
        val needsApproval = ArrayList<SystemDeleteItem>()
        val failed = ArrayList<String>()
        for (extra in extras) {
            val row = dao.get(extra.contentHash)
            val kept = files[extra.keptMediaStoreId]
            val file = files[extra.mediaStoreId]
            val unchanged = row != null && !row.syncState.isDeleted && row.mediaStoreId == extra.keptMediaStoreId &&
                kept != null && kept.sizeBytes == extra.sizeBytes && kept.lastModifiedMillis == extra.keptLastModifiedMillis &&
                file != null && file.sizeBytes == extra.sizeBytes && file.lastModifiedMillis == extra.lastModifiedMillis
            if (!unchanged) {
                skipped++
                continue
            }
            when (val result = mediaStore.delete(extra.mediaStoreId, extra.isVideo)) {
                DeleteResult.Deleted, DeleteResult.AlreadyGone -> removed++
                DeleteResult.NeedsUserConfirmation ->
                    needsApproval += SystemDeleteItem(extra.contentHash, extra.mediaStoreId, extra.isVideo, extra.displayName)
                is DeleteResult.Failed -> failed += "${extra.displayName}: ${result.message}"
            }
        }
        RemovalOutcome(removed, skipped, needsApproval, failed)
    }

    /**
     * Videos that look the same: about the same length, then matching frames all the way through. Only ever a hint
     * for the user, never a reason to delete anything by itself.
     */
    suspend fun likelyDuplicates(
        items: List<MediaItem>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Match<MediaItem>> = withContext(ioDispatcher) {
        val candidates = sameLengthCandidates(items)
        val prints = HashMap<String, Fingerprint>()
        candidates.forEachIndexed { index, item ->
            ensureActive()
            onProgress(index, candidates.size)
            fingerprint(item)?.takeIf { it.isUsable }?.let { prints[item.contentHash] = it }
        }
        // Candidates are in order of length, so groups cannot mix videos of clearly different lengths.
        sortMatches(
            matchGroups(candidates.filter { it.contentHash in prints }) { a, b ->
                if (sameLength(a, b)) prints.getValue(a.contentHash).difference(prints.getValue(b.contentHash)) else null
            },
        )
    }

    /** Looks only at [items]: which of them are the same picture or recording as each other. */
    suspend fun checkSelection(items: List<MediaItem>): SelectionCheck = withContext(ioDispatcher) {
        val prints = HashMap<String, Fingerprint>()
        for (item in items) {
            ensureActive()
            fingerprint(item)?.takeIf { it.isUsable }?.let { prints[item.contentHash] = it }
        }
        val judged = items.filter { it.contentHash in prints }.sortedBy { it.durationMs }
        val groups = matchGroups(judged) { a, b ->
            if (a.isVideo == b.isVideo && (!a.isVideo || sameLength(a, b))) {
                prints.getValue(a.contentHash).difference(prints.getValue(b.contentHash))
            } else {
                null
            }
        }
        SelectionCheck(
            same = groups.map { group -> group.members.map { it.contentHash } },
            unknown = items.map { it.contentHash }.filterNot { it in prints }.toSet(),
        )
    }

    /** The stored fingerprint, or a new one. Null if the file could not be examined. */
    private fun fingerprint(item: MediaItem): Fingerprint? = fingerprints.get(item.contentHash) ?: try {
        mediaStore.fingerprint(item.mediaStoreId, item.isVideo, item.durationMs)
            .also { fingerprints.put(item.contentHash, it) }
    } catch (e: java.io.IOException) {
        null // Reported to the user as "couldn't compare".
    } catch (e: SecurityException) {
        null
    }

    private fun MediaEntity.asUserDeleted(now: Long) = copy(
        syncState = MediaSyncState.PENDING_DELETE,
        deletedAtMillis = now,
        updatedAtMillis = now,
        userDeleted = true,
    )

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
            userDeleted = if (syncState.isDeleted) false else userDeleted,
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
                Album(path, folderNameOf(path), list.size, list.first(), list.last().dateTakenMillis)
            }
            .sortedByDescending { it.cover.dateTakenMillis }

    private companion object {
        const val BATCH_SIZE = 100
    }
}
