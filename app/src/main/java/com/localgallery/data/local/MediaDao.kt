package com.localgallery.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {

    /**
     * Everything the gallery should display: rows backed by a real local file that are not deleted.
     * The literal codes below are [MediaSyncState.PENDING_DELETE] (3) and [MediaSyncState.DELETED_TOMBSTONE] (4).
     */
    @Query(
        "SELECT * FROM media " +
            "WHERE mediaStoreId IS NOT NULL AND syncState NOT IN (3, 4) " +
            "ORDER BY dateTakenMillis DESC, displayName ASC",
    )
    fun observeVisible(): Flow<List<MediaEntity>>

    /** Every row currently linked to a local file, including pending deletes. Used by the scan. */
    @Query("SELECT * FROM media WHERE mediaStoreId IS NOT NULL")
    suspend fun getAllLinked(): List<MediaEntity>

    /** Every row, including tombstones and rows only known from the NAS. Used by the sync engine. */
    @Query("SELECT * FROM media")
    suspend fun getAll(): List<MediaEntity>

    @Query("SELECT * FROM media WHERE contentHash = :hash")
    suspend fun get(hash: String): MediaEntity?

    /** Insert or replace by primary key. Rows are never hard-deleted (CLAUDE.md rule 3). */
    @Upsert
    suspend fun upsertAll(rows: List<MediaEntity>)
}
