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

    private companion object {
        val ALBUM_SORT = stringPreferencesKey("album_sort")
    }
}
