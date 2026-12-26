package com.localgallery.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** How the Albums tab is ordered. */
enum class AlbumSort { NAME, CREATED }

/** How this device likes to see the gallery. Nothing here affects sync. */
class ViewPrefsStore(private val dataStore: DataStore<Preferences>) {
    val albumSort: Flow<AlbumSort> = dataStore.data.map { prefs ->
        AlbumSort.entries.firstOrNull { it.name == prefs[ALBUM_SORT] } ?: AlbumSort.NAME
    }

    suspend fun setAlbumSort(sort: AlbumSort) {
        dataStore.edit { it[ALBUM_SORT] = sort.name }
    }

    /** The album that "Move to" goes to until another is chosen, as its folder path; null if none yet. */
    val currentAlbum: Flow<String?> = dataStore.data.map { it[CURRENT_ALBUM] }

    suspend fun setCurrentAlbum(path: String?) {
        dataStore.edit { if (path == null) it.remove(CURRENT_ALBUM) else it[CURRENT_ALBUM] = path }
    }

    private companion object {
        val CURRENT_ALBUM = stringPreferencesKey("current_album")
        val ALBUM_SORT = stringPreferencesKey("album_sort")
    }
}
