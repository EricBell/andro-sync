package com.localgallery.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.localgallery.data.remote.NasConfig
import com.localgallery.sync.LastSync
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** What is saved for the NAS. [config] is null until a URL, user name and password have all been saved. */
data class NasSettings(
    val baseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val allowCleartext: Boolean = false,
    val trustedFingerprint: String? = null,
    val lastSyncMillis: Long? = null,
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank() && username.isNotBlank() && password.isNotEmpty()

    fun toConfig(): NasConfig? = if (!isConfigured) null else NasConfig(baseUrl, username, password, allowCleartext, trustedFingerprint)

    override fun toString() = "NasSettings(baseUrl=$baseUrl, username=$username, password=***, " +
        "allowCleartext=$allowCleartext, trustedFingerprint=$trustedFingerprint, lastSyncMillis=$lastSyncMillis)"
}

/**
 * NAS URL, credentials and trust choices. Everything is in Preferences DataStore; the password is stored only
 * as ciphertext from [SecretCipher] (Android Keystore) and is decrypted on read.
 */
class NasSettingsStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {
    val settings: Flow<NasSettings> = dataStore.data.map { prefs ->
        NasSettings(
            baseUrl = prefs[URL].orEmpty(),
            username = prefs[USER].orEmpty(),
            password = prefs[PASSWORD]?.let(cipher::decrypt).orEmpty(),
            allowCleartext = prefs[ALLOW_CLEARTEXT] ?: false,
            trustedFingerprint = prefs[TRUSTED_FINGERPRINT],
            lastSyncMillis = prefs[LAST_SYNC],
        )
    }

    suspend fun save(settings: NasSettings) {
        dataStore.edit { prefs ->
            // A different NAS or user is a new sync target: forget the last sync so the first run against it is
            // again copy-only (it never deletes).
            if (prefs[URL] != settings.baseUrl || prefs[USER] != settings.username) {
                prefs.remove(LAST_SYNC)
                prefs.remove(LAST_SKIPPED)
                prefs.remove(LAST_NOT_BACKED_UP)
            }
            prefs[URL] = settings.baseUrl
            prefs[USER] = settings.username
            if (settings.password.isEmpty()) prefs.remove(PASSWORD) else prefs[PASSWORD] = cipher.encrypt(settings.password)
            prefs[ALLOW_CLEARTEXT] = settings.allowCleartext
            settings.trustedFingerprint?.let { prefs[TRUSTED_FINGERPRINT] = it } ?: prefs.remove(TRUSTED_FINGERPRINT)
        }
    }

    /**
     * Device folders chosen for sync (`relativePath` values such as `DCIM/Camera/`). Kept apart from [NasSettings]
     * because it describes this device, not the NAS: changing NAS or user does not reset it. Empty means nothing syncs.
     */
    val syncedFolders: Flow<Set<String>> = dataStore.data.map { it[SYNCED_FOLDERS] ?: emptySet() }

    suspend fun setSyncedFolders(folders: Set<String>) {
        dataStore.edit { if (folders.isEmpty()) it.remove(SYNCED_FOLDERS) else it[SYNCED_FOLDERS] = folders }
    }

    /** What the last sync ended with, for the status pill; [LastSync.atMillis] is the same value as [NasSettings.lastSyncMillis]. */
    val lastSync: Flow<LastSync> = dataStore.data.map {
        LastSync(it[LAST_SYNC], it[LAST_SKIPPED] ?: 0, it[LAST_NOT_BACKED_UP] ?: 0, it[STOPPED] ?: false)
    }

    /** Whether the user stopped syncing and has not asked for it again. */
    suspend fun setSyncStopped(stopped: Boolean) {
        dataStore.edit { if (stopped) it[STOPPED] = true else it.remove(STOPPED) }
    }

    /** A finished sync: how many items it skipped, and how many are still not on the NAS (0 unless it was full). */
    suspend fun setLastResult(skipped: Int, notBackedUp: Int) {
        dataStore.edit {
            it[LAST_SKIPPED] = skipped
            it[LAST_NOT_BACKED_UP] = notBackedUp
        }
    }

    suspend fun setLastSync(millis: Long) {
        dataStore.edit { it[LAST_SYNC] = millis }
    }

    private companion object {
        val URL = stringPreferencesKey("nas_url")
        val USER = stringPreferencesKey("nas_user")
        val PASSWORD = stringPreferencesKey("nas_password_enc")
        val ALLOW_CLEARTEXT = booleanPreferencesKey("nas_allow_cleartext")
        val TRUSTED_FINGERPRINT = stringPreferencesKey("nas_trusted_fingerprint")
        val LAST_SYNC = longPreferencesKey("nas_last_sync")
        val LAST_SKIPPED = intPreferencesKey("nas_last_skipped")
        val LAST_NOT_BACKED_UP = intPreferencesKey("nas_last_not_backed_up")
        val STOPPED = booleanPreferencesKey("sync_stopped")
        val SYNCED_FOLDERS = stringSetPreferencesKey("sync_folders")
    }
}
