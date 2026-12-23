package com.localgallery.di

import android.content.Context
import com.localgallery.data.GalleryRepository
import com.localgallery.data.local.ContentResolverMediaStoreSource
import com.localgallery.data.local.GalleryDatabase
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.sync.Hasher

/** Manual dependency graph (CLAUDE.md: keep it simple unless Hilt is already configured). */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: GalleryDatabase by lazy { GalleryDatabase.create(appContext) }
    val mediaStoreSource: MediaStoreSource by lazy { ContentResolverMediaStoreSource(appContext) }
    val hasher: Hasher by lazy { Hasher() }

    val repository: GalleryRepository by lazy {
        GalleryRepository(database.mediaDao(), mediaStoreSource, hasher)
    }
}
