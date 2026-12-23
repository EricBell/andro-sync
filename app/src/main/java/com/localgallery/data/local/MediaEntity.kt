package com.localgallery.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

/** Per-row sync lifecycle (CLAUDE.md "Database & Manifest Contract"). Stored as [code]. */
enum class MediaSyncState(val code: Int) {
    SYNCED(0),
    PENDING_UPLOAD(1),
    PENDING_MOVE(2),
    PENDING_DELETE(3),
    DELETED_TOMBSTONE(4);

    /** True once the row represents a deleted item, which the gallery must not show. */
    val isDeleted: Boolean get() = this == PENDING_DELETE || this == DELETED_TOMBSTONE

    companion object {
        fun fromCode(code: Int): MediaSyncState = entries.firstOrNull { it.code == code } ?: PENDING_UPLOAD
    }
}

class MediaConverters {
    @TypeConverter
    fun fromState(state: MediaSyncState): Int = state.code

    @TypeConverter
    fun toState(code: Int): MediaSyncState = MediaSyncState.fromCode(code)
}

/**
 * One row per unique file *content*, keyed by [contentHash] (never by path).
 *
 * Columns follow the CLAUDE.md contract, plus two additions the contract implies but does not list:
 * - [deletedAtMillis]: rule 3 says deletions record `deletedAt` while the row stays as a tombstone.
 * - [durationMs]: needed to show video durations without re-querying MediaStore.
 *
 * Until Milestone 3 upgrades items to a verified full hash, [contentHash] is the fast-path hash
 * (see [com.localgallery.sync.Hasher.fastHash]).
 */
@Entity(tableName = "media", indices = [Index("mediaStoreId")])
data class MediaEntity(
    @PrimaryKey val contentHash: String,
    val displayName: String,
    /** Path relative to the storage root with a trailing slash, e.g. `DCIM/Camera/`. */
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateTakenMillis: Long,
    val lastModifiedMillis: Long,
    /** Android MediaStore row id; null if the item is only known from a remote tombstone. */
    val mediaStoreId: Long?,
    val syncState: MediaSyncState,
    val updatedAtMillis: Long,
    val durationMs: Long = 0,
    val deletedAtMillis: Long? = null,
    /**
     * True when the user deleted this item inside the app and confirmed it there. Such a delete is deliberate, so the
     * sync safety fuse does not hold it back a second time. Deletes from the other device, or files that vanished
     * outside the app, are never flagged and still go through the fuse.
     */
    val userDeleted: Boolean = false,
) {
    val isVideo: Boolean get() = mimeType.startsWith("video/")
}
