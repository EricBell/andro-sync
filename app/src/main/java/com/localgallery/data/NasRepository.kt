package com.localgallery.data

import com.localgallery.data.prefs.NasSettings
import com.localgallery.data.prefs.NasSettingsStore
import com.localgallery.data.remote.NasClient
import com.localgallery.data.remote.NasConfig
import com.localgallery.sync.LastSync
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.NasResult
import com.localgallery.data.remote.NasUrl
import com.localgallery.data.remote.NasUrlCheck
import com.localgallery.data.remote.WebDavNasClient
import kotlinx.coroutines.flow.Flow

/** What the user has typed on the settings screen, saved or not. */
data class NasDraft(
    val baseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val allowCleartext: Boolean = false,
    val trustedFingerprint: String? = null,
)

/**
 * The UI's only door to NAS settings and connection testing. The sync engine (Milestone 3) will obtain its
 * [NasClient] from [client] and so never needs to know which protocol sits behind it.
 */
class NasRepository(
    private val store: NasSettingsStore,
    private val clientFactory: (NasConfig) -> NasClient = { WebDavNasClient(it) },
) {
    val settings: Flow<NasSettings> = store.settings

    suspend fun save(draft: NasDraft): SaveResult {
        val url = when (val check = NasUrl.check(draft.baseUrl)) {
            is NasUrlCheck.Invalid -> return SaveResult.Invalid(check.reason)
            is NasUrlCheck.Valid -> check.url.toString()
        }
        if (draft.username.isBlank()) return SaveResult.Invalid("Enter the NAS user name.")
        if (draft.password.isEmpty()) return SaveResult.Invalid("Enter the NAS password.")
        store.save(
            NasSettings(
                baseUrl = url,
                username = draft.username.trim(),
                password = draft.password,
                allowCleartext = draft.allowCleartext,
                trustedFingerprint = draft.trustedFingerprint,
            ),
        )
        return SaveResult.Saved(url)
    }

    /** Tests [draft] without saving it. Read-only on the NAS. */
    suspend fun testConnection(draft: NasDraft): NasResult<Unit> {
        val url = when (val check = NasUrl.check(draft.baseUrl)) {
            is NasUrlCheck.Invalid -> return NasResult.Failure(NasError.Other(check.reason))
            is NasUrlCheck.Valid -> check.url.toString()
        }
        if (draft.username.isBlank() || draft.password.isEmpty()) {
            return NasResult.Failure(NasError.Other("Enter the user name and password first."))
        }
        return clientFactory(NasConfig(url, draft.username.trim(), draft.password, draft.allowCleartext, draft.trustedFingerprint))
            .checkConnection()
    }

    /** Device folders chosen for sync. Empty (the default) means nothing syncs. */
    val syncedFolders: Flow<Set<String>> = store.syncedFolders

    suspend fun setSyncedFolders(folders: Set<String>) = store.setSyncedFolders(folders)

    /** Remembers that a sync finished; until then every sync against this NAS is copy-only (never deletes). */
    suspend fun recordSync(millis: Long, skipped: Int = 0) {
        store.setLastSync(millis)
        store.setLastResult(skipped, notBackedUp = 0)
    }

    /** Remembers that the NAS ran out of space, so the status pill still says so after a restart. */
    suspend fun recordNasFull(notBackedUp: Int) = store.setLastResult(skipped = 0, notBackedUp = notBackedUp)

    val lastSync: Flow<LastSync> = store.lastSync

    suspend fun setSyncStopped(stopped: Boolean) = store.setSyncStopped(stopped)

    /** A client for the saved settings, or null if the NAS has not been set up. */
    fun client(settings: NasSettings): NasClient? = settings.toConfig()?.let(clientFactory)
}

sealed interface SaveResult {
    data class Saved(val normalizedUrl: String) : SaveResult
    data class Invalid(val reason: String) : SaveResult
}
