package com.localgallery.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.localgallery.data.NasRepository
import com.localgallery.data.prefs.KeystoreSecretCipher
import com.localgallery.data.prefs.NasSettingsStore
import com.localgallery.data.GalleryRepository
import com.localgallery.data.local.ContentResolverMediaStoreSource
import com.localgallery.data.local.GalleryDatabase
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.sync.Hasher

private val Context.nasDataStore: DataStore<Preferences> by preferencesDataStore(name = "nas_settings")

/** Manual dependency graph (CLAUDE.md: keep it simple unless Hilt is already configured). */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: GalleryDatabase by lazy { GalleryDatabase.create(appContext) }
    val mediaStoreSource: MediaStoreSource by lazy { ContentResolverMediaStoreSource(appContext) }
    val hasher: Hasher by lazy { Hasher() }

    val repository: GalleryRepository by lazy {
        GalleryRepository(database.mediaDao(), mediaStoreSource, hasher)
    }

    val nasSettingsStore: NasSettingsStore by lazy { NasSettingsStore(appContext.nasDataStore, KeystoreSecretCipher()) }
    val nasRepository: NasRepository by lazy { NasRepository(nasSettingsStore) }
}
