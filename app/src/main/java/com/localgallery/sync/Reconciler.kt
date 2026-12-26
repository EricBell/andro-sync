package com.localgallery.sync

import com.localgallery.data.MoveKey
import com.localgallery.data.MoveSide
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.remote.ManifestItem

/** One thing sync has decided to do for one content hash. */
sealed interface SyncAction {
    val contentHash: String

    /** Local file the NAS does not have (or a local file newer than the NAS's delete): upload it. */
    data class Upload(val row: MediaEntity) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** NAS file this device does not have: download it into MediaStore. [existing] is a tombstone row, if any. */
    data class Download(override val contentHash: String, val item: ManifestItem, val existing: MediaEntity?) : SyncAction

    /** Same file, same place on both sides: nothing to transfer, just record it as synced. */
    data class MarkSynced(val row: MediaEntity, val item: ManifestItem) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** This device moved the file more recently: tell the NAS (a WebDAV MOVE, no bytes). */
    data class MoveRemote(val row: MediaEntity, val item: ManifestItem) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** The NAS has the newer location: move the local file there (a MediaStore update, no bytes). */
    data class MoveLocal(val row: MediaEntity, val item: ManifestItem) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** The file was deleted elsewhere: remove the local copy. A delete, so the safety fuse counts it. */
    data class DeleteLocal(val row: MediaEntity, val item: ManifestItem) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** The file was deleted here: soft-delete it on the NAS (MOVE to `.trash/`). A delete, so the fuse counts it. */
    data class TrashRemote(val row: MediaEntity, val item: ManifestItem) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    /** Deleted here and the NAS never knew the file: only the local row needs to become a tombstone. */
    data class Tombstone(val row: MediaEntity) : SyncAction {
        override val contentHash get() = row.contentHash
    }

    val isDelete: Boolean get() = this is DeleteLocal || this is TrashRemote

    /** What this moves and where to, or null if it is not a move. The move limit counts these. */
    val moveKey: MoveKey?
        get() = when (this) {
            is MoveLocal -> MoveKey(contentHash, MoveSide.DEVICE, item.relativePath + item.displayName)
            is MoveRemote -> MoveKey(contentHash, MoveSide.NAS, row.relativePath + row.displayName)
            else -> null
        }
}

/**
 * Pure decision logic: local rows + NAS manifest in, a list of actions out. It never touches Android, the
 * network or the database, so every rule in CLAUDE.md "Sync Algorithm Rules" is unit tested directly.
 *
 * Conflicts are last-write-wins on `updatedAtMillis`. Where only one side can have changed (a `SYNCED` row), the
 * NAS wins, because the local row cannot have newer information.
 */
object Reconciler {

    /**
     * @param allowDeletes false on a first sync: delete actions are then left out entirely (the rows stay as they
     * are), so a first run against an existing NAS can only ever copy files.
     */
    fun plan(
        rows: List<MediaEntity>,
        manifest: Map<String, ManifestItem>,
        allowDeletes: Boolean = true,
        scope: SyncScope = SyncScope.all(),
    ): List<SyncAction> {
        val byHash = rows.associateBy { it.contentHash }
        val actions = ArrayList<SyncAction>()
        for (hash in (byHash.keys + manifest.keys).sorted()) {
            decide(hash, byHash[hash], manifest[hash], allowDeletes, scope)?.let(actions::add)
        }
        return actions
    }

    private fun decide(hash: String, r: MediaEntity?, m: ManifestItem?, allowDeletes: Boolean, scope: SyncScope): SyncAction? {
        if (r == null) {
            // Only bring NAS items into folders the user chose to sync.
            return if (m != null && !m.isDeleted && scope.contains(m.relativePath)) SyncAction.Download(hash, m, null) else null
        }
        // A file outside the chosen folders is not sync's business, whatever the NAS says about it. This is also
        // what makes moving a file out of a synced folder harmless: it just stops being tracked, never "deleted".
        if (!scope.contains(r.relativePath)) return null

        return when (r.syncState) {
            MediaSyncState.PENDING_DELETE -> when {
                m == null || m.isDeleted -> SyncAction.Tombstone(r)
                allowDeletes -> SyncAction.TrashRemote(r, m)
                else -> null
            }

            MediaSyncState.DELETED_TOMBSTONE -> when {
                m == null || m.isDeleted -> null
                // Someone re-added it on another device after we deleted it.
                m.updatedAtMillis > (r.deletedAtMillis ?: r.updatedAtMillis) ->
                    if (scope.contains(m.relativePath)) SyncAction.Download(hash, m, r) else null
                // We deleted it but the NAS never heard (interrupted sync): finish the job.
                allowDeletes -> SyncAction.TrashRemote(r, m)
                else -> null
            }

            else -> decideLive(r, m, allowDeletes, scope)
        }
    }

    private fun decideLive(r: MediaEntity, m: ManifestItem?, allowDeletes: Boolean, scope: SyncScope): SyncAction? {
        if (r.mediaStoreId == null) return m?.takeIf { !it.isDeleted }?.let { SyncAction.Download(r.contentHash, it, r) }
        if (m == null) return SyncAction.Upload(r)

        if (m.isDeleted) {
            // Deleted elsewhere. A file that changed here after that delete is newer, so it comes back.
            val localIsNewer = r.syncState != MediaSyncState.SYNCED && r.updatedAtMillis > m.updatedAtMillis
            return when {
                localIsNewer -> SyncAction.Upload(r)
                allowDeletes -> SyncAction.DeleteLocal(r, m)
                else -> null
            }
        }

        val samePlace = r.relativePath == m.relativePath && r.displayName == m.displayName
        // The NAS copy sits in a folder this device does not sync: never pull the local file out of its folder.
        if (!samePlace && !scope.contains(m.relativePath)) {
            return when (r.syncState) {
                MediaSyncState.PENDING_UPLOAD -> SyncAction.MarkSynced(r, m)
                MediaSyncState.PENDING_MOVE -> SyncAction.MoveRemote(r, m)
                else -> null
            }
        }
        return when (r.syncState) {
            MediaSyncState.PENDING_MOVE -> when {
                samePlace -> SyncAction.MarkSynced(r, m)
                r.updatedAtMillis > m.updatedAtMillis -> SyncAction.MoveRemote(r, m)
                else -> SyncAction.MoveLocal(r, m)
            }
            // PENDING_UPLOAD here means the NAS already has this content (e.g. the same photo on both devices).
            MediaSyncState.PENDING_UPLOAD -> if (samePlace) SyncAction.MarkSynced(r, m) else SyncAction.MoveLocal(r, m)
            else -> if (samePlace) null else SyncAction.MoveLocal(r, m)
        }
    }
}

/**
 * CLAUDE.md safety rule 4. If one run would delete more than [MAX_FILES] files or more than [MAX_FRACTION] of the
 * library, the whole delete batch is held back for the user instead of executed.
 */
object DeleteFuse {
    const val MAX_FILES = 10
    const val MAX_FRACTION = 0.10

    data class Result(val allowed: List<SyncAction>, val held: List<SyncAction>)

    /**
     * @param libraryCount number of distinct live items in the library (the larger of this device and the NAS).
     * @param approved hashes the user already confirmed; those run regardless and do not count towards the limit.
     */
    fun apply(deletes: List<SyncAction>, libraryCount: Int, approved: Set<String> = emptySet()): Result {
        val confirmed = deletes.filter { it.contentHash in approved }
        val unconfirmed = deletes.filter { it.contentHash !in approved }
        val tripped = unconfirmed.size > MAX_FILES || unconfirmed.size > libraryCount * MAX_FRACTION
        return if (tripped) Result(confirmed, unconfirmed) else Result(deletes, emptyList())
    }
}

/**
 * The same idea for moves: if one run would move more than [MAX_FILES] files that nobody has agreed to, all of
 * those are held for the user to preview. Unlike deletes there is no percentage limit.
 */
object MoveFuse {
    const val MAX_FILES = 10

    /** The moves to hold back, out of everything in [plan]. */
    fun held(plan: List<SyncAction>, approved: Set<MoveKey>): List<SyncAction> {
        val unapproved = plan.filter { action -> action.moveKey.let { it != null && it !in approved } }
        return if (unapproved.size > MAX_FILES) unapproved else emptyList()
    }
}
