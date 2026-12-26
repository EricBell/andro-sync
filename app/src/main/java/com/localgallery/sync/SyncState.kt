package com.localgallery.sync

import com.localgallery.data.MoveKey
import com.localgallery.data.MoveSide
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.remote.ManifestItem

/** Which side a held-back delete would touch. */
enum class DeleteDirection {
    /** The file was deleted on the other device or NAS; the copy on this phone would be removed. */
    LOCAL,

    /** The file was deleted on this phone; the NAS copy would be moved to `.trash/`. */
    REMOTE,
}

/** A delete the safety fuse held back, shown to the user for confirmation. */
data class PendingDelete(
    val contentHash: String,
    val displayName: String,
    val relativePath: String,
    val direction: DeleteDirection,
)

/** A move held back until the user has seen it. Folders end in `/`. */
data class PendingMove(
    val contentHash: String,
    val side: MoveSide,
    val fromFolder: String,
    val fromName: String,
    val toFolder: String,
    val toName: String,
) {
    val key: MoveKey get() = MoveKey(contentHash, side, toFolder + toName)
}

/** Counts for the last sync, for the status line and the sync log. */
data class SyncSummary(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val movedOnNas: Int = 0,
    val movedLocally: Int = 0,
    val deletedLocally: Int = 0,
    val trashedOnNas: Int = 0,
    /** Human-readable reasons for items that were skipped this run; they are retried next sync. */
    val problems: List<String> = emptyList(),
    /** Check NAS only: files the NAS index lists but the NAS no longer has, and that this phone does not have either. */
    val missingEverywhere: List<String> = emptyList(),
    /** Check NAS only: files on the NAS that no index knows about. They are left alone. */
    val unknownOnNas: Int = 0,
) {
    val changes: Int get() = uploaded + downloaded + movedOnNas + movedLocally + deletedLocally + trashedOnNas
}

/** What the UI observes (CLAUDE.md: Idle, Checking, Syncing, Error, ...). */
sealed interface SyncState {
    data object Idle : SyncState

    /** No NAS has been set up yet. */
    data object NotConfigured : SyncState

    /** A NAS is set up but no folders are chosen, so there is nothing to sync. */
    data object NoFoldersSelected : SyncState

    data object Checking : SyncState

    /** [video] says whether a video is being worked on now, or only images; null when that is not known. */
    data class Syncing(val done: Int, val total: Int, val step: String, val video: Boolean? = null) : SyncState {
        /** "12 of 200 · video", as shown on the sync bar and in the notification. */
        val progress: String
            get() = "$done of $total" + when (video) {
                true -> " · video"
                false -> " · image"
                null -> ""
            }
    }

    /** The NAS is not reachable (not on the home network). Pending changes are kept for later. */
    data object Offline : SyncState

    /** The connection dropped mid-sync (for example the phone locked). Progress is saved; it resumes on Wi-Fi. */
    data class Paused(val done: Int, val total: Int) : SyncState

    data class Error(val message: String) : SyncState

    /** The user stopped the sync. It stays stopped until they ask for one. [done] of [total] actions had finished. */
    data class Stopped(val done: Int = 0, val total: Int = 0) : SyncState

    /**
     * The NAS ran out of space. [uploaded] files made it this run; [remaining] still need uploading.
     * Nothing was lost: the rest stays pending and uploads on a sync after space is freed.
     */
    data class NasFull(val uploaded: Int, val remaining: Int) : SyncState

    /** The safety fuse paused these deletes. Nothing was deleted; the rest of the sync completed. */
    data class AwaitingDeleteConfirmation(val items: List<PendingDelete>) : SyncState

    data class Completed(val summary: SyncSummary, val atMillis: Long) : SyncState
}

/** Local deletes Android wants the user to approve (no All Files Access). */
data class SystemDeleteItem(val contentHash: String, val mediaStoreId: Long, val isVideo: Boolean, val displayName: String)

/** The result of one engine run, before the controller turns it into a [SyncState]. */
sealed interface SyncOutcome {
    data class Completed(
        val summary: SyncSummary,
        val heldDeletes: List<PendingDelete>,
        val needsSystemDelete: List<SystemDeleteItem>,
        val heldMoves: List<PendingMove> = emptyList(),
    ) : SyncOutcome

    data object Offline : SyncOutcome

    /** The connection was lost part-way through. Finished work is saved; the rest is picked up by the next run. */
    data class Interrupted(val done: Int, val total: Int) : SyncOutcome

    data class Failed(val message: String) : SyncOutcome

    /** The NAS has no space left. Finished work is saved; [remaining] uploads wait for space to be freed. */
    data class NasFull(val uploaded: Int, val remaining: Int) : SyncOutcome
}

/** Options for one run. */
data class SyncOptions(
    /** False when the user shared only selected photos: the scan must not infer deletions. */
    val fullAccess: Boolean = true,
    /** False on the very first sync against a NAS: it only copies files, it never deletes anything. */
    val allowDeletes: Boolean = true,
    /** Hashes of held-back deletes the user explicitly confirmed; they bypass the safety fuse. */
    val approvedDeletes: Set<String> = emptySet(),
    /** Only files in these folders take part. */
    val scope: SyncScope = SyncScope.all(),
    /** "Check NAS": compare the index with what is really on the NAS and re-upload what is missing. */
    val verifyNas: Boolean = false,
)

internal fun MediaEntity.toManifestItem(updatedAt: Long, sha256: String?) = ManifestItem(
    relativePath = relativePath,
    displayName = displayName,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    dateTakenMillis = dateTakenMillis,
    updatedAtMillis = updatedAt,
    isDeleted = false,
    sha256 = sha256,
)
