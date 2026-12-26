package com.localgallery.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.localgallery.data.NasRepository
import com.localgallery.data.prefs.KeystoreSecretCipher
import com.localgallery.data.prefs.NasSettingsStore
import com.localgallery.data.prefs.ViewPrefsStore
import com.localgallery.data.AlbumEditor
import com.localgallery.data.GalleryRepository
import com.localgallery.data.MoveApprovals
import com.localgallery.data.local.ContentResolverMediaStoreSource
import com.localgallery.data.local.FingerprintStore
import com.localgallery.data.local.GalleryDatabase
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.sync.ConflictStore
import com.localgallery.sync.Hasher
import com.localgallery.sync.SyncController
import com.localgallery.sync.SyncForegroundService
import com.localgallery.sync.SyncEngine
import com.localgallery.sync.SyncLog
import com.localgallery.sync.SyncWorker
import com.localgallery.ui.onboarding.MediaAccess
import com.localgallery.ui.onboarding.Permissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private val Context.nasDataStore: DataStore<Preferences> by preferencesDataStore(name = "nas_settings")
private val Context.viewDataStore: DataStore<Preferences> by preferencesDataStore(name = "view_settings")

/** Manual dependency graph (CLAUDE.md: keep it simple unless Hilt is already configured). */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: GalleryDatabase by lazy { GalleryDatabase.create(appContext) }
    val mediaStoreSource: MediaStoreSource by lazy { ContentResolverMediaStoreSource(appContext) }
    val hasher: Hasher by lazy { Hasher() }

    val repository: GalleryRepository by lazy {
        GalleryRepository(
            database.mediaDao(),
            mediaStoreSource,
            hasher,
            fingerprints = FingerprintStore(java.io.File(appContext.filesDir, "fingerprints.txt")),
            moveApprovals = MoveApprovals(java.io.File(appContext.filesDir, "move-approvals.txt")),
        )
    }

    val nasSettingsStore: NasSettingsStore by lazy { NasSettingsStore(appContext.nasDataStore, KeystoreSecretCipher()) }
    val viewPrefsStore: ViewPrefsStore by lazy { ViewPrefsStore(appContext.viewDataStore) }
    val nasRepository: NasRepository by lazy { NasRepository(nasSettingsStore) }

    val albumEditor: AlbumEditor by lazy { AlbumEditor(repository, nasRepository) }

    val syncLog: SyncLog by lazy { SyncLog(file = java.io.File(appContext.filesDir, "sync-log.txt")) }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val syncEngine: SyncEngine by lazy {
        SyncEngine(
            database.mediaDao(),
            repository,
            mediaStoreSource,
            hasher,
            syncLog,
            conflicts = ConflictStore(java.io.File(appContext.filesDir, "conflicts.txt")),
        )
    }
    val syncController: SyncController by lazy {
        SyncController(
            scope = appScope,
            engine = syncEngine,
            nasRepository = nasRepository,
            mediaStore = mediaStoreSource,
            log = syncLog,
            fullAccess = { Permissions.mediaAccess(appContext) == MediaAccess.FULL },
            localNetworkAllowed = { Permissions.localNetworkGranted(appContext) },
            scheduleBackgroundSync = { SyncWorker.enqueue(appContext) },
            cancelBackgroundSync = { SyncWorker.cancel(appContext) },
            keepAlive = { SyncForegroundService.start(appContext) },
        )
    }
}
