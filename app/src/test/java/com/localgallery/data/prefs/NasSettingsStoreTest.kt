package com.localgallery.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Not secure; only proves the store hands the cipher the password and keeps nothing readable. */
class FakeCipher(var canDecrypt: Boolean = true) : SecretCipher {
    override fun encrypt(plain: String) = "enc:" + plain.reversed()
    override fun decrypt(token: String) = if (canDecrypt && token.startsWith("enc:")) token.removePrefix("enc:").reversed() else null
}

class NasSettingsStoreTest {
    private lateinit var scope: CoroutineScope
    private lateinit var file: File
    private lateinit var dataStore: DataStore<Preferences>
    private val cipher = FakeCipher()

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        file = File.createTempFile("nas", ".preferences_pb").apply { delete() }
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
    }

    @After
    fun tearDown() {
        scope.cancel()
        file.delete()
    }

    private fun store() = NasSettingsStore(dataStore, cipher)

    @Test
    fun `settings round trip including the password`() = runBlocking {
        val settings = NasSettings("https://nas:5001/Eric/", "eric", "p@ss w0rd!", allowCleartext = true, trustedFingerprint = "AB:CD")
        store().save(settings)

        val read = store().settings.first()

        assertEquals(settings, read)
        assertTrue(read.isConfigured)
        assertEquals("https://nas:5001/Eric/", read.toConfig()!!.baseUrl)
    }

    @Test
    fun `the password is stored only as ciphertext`() = runBlocking {
        store().save(NasSettings("https://nas/Eric/", "eric", "hunter2"))

        val stored = dataStore.data.first().asMap().mapKeys { it.key.name }
        assertFalse(stored.values.any { it.toString().contains("hunter2") })
        assertNotEquals("hunter2", stored["nas_password_enc"])
        assertEquals("enc:2retnuh", stored["nas_password_enc"])
    }

    @Test
    fun `last sync survives re-saving the same NAS but resets for a different NAS or user`() = runBlocking {
        val store = store()
        val settings = NasSettings("https://nas/Eric/", "eric", "pw")
        store.save(settings)
        store.setLastSync(1234)

        store.save(settings.copy(password = "changed"))
        assertEquals(1234L, store.settings.first().lastSyncMillis)

        store.save(settings.copy(baseUrl = "https://nas/Other/"))
        assertNull(store.settings.first().lastSyncMillis)

        store.setLastSync(99)
        store.save(settings.copy(baseUrl = "https://nas/Other/", username = "wife"))
        assertNull(store.settings.first().lastSyncMillis)
    }

    @Test
    fun `nothing saved means not configured`() = runBlocking {
        val read = store().settings.first()
        assertFalse(read.isConfigured)
        assertNull(read.toConfig())
        assertFalse(read.allowCleartext)
        assertNull(read.trustedFingerprint)
    }

    @Test
    fun `a password that cannot be decrypted counts as not set`() = runBlocking {
        store().save(NasSettings("https://nas/Eric/", "eric", "hunter2"))
        cipher.canDecrypt = false // e.g. the Keystore key was lost

        val read = store().settings.first()

        assertEquals("", read.password)
        assertFalse(read.isConfigured)
        assertEquals("eric", read.username)
    }

    @Test
    fun `clearing the trusted certificate and password removes them`() = runBlocking {
        store().save(NasSettings("https://nas/Eric/", "eric", "hunter2", trustedFingerprint = "AB:CD"))
        store().save(NasSettings("https://nas/Eric/", "eric", "", trustedFingerprint = null))

        val read = store().settings.first()

        assertNull(read.trustedFingerprint)
        assertEquals("", read.password)
        assertNull(dataStore.data.first()[stringPreferencesKey("nas_password_enc")])
    }

    @Test
    fun `toString hides the password`() {
        assertFalse(NasSettings("https://nas/", "eric", "hunter2").toString().contains("hunter2"))
    }

    @Test
    fun `chosen sync folders default to none and persist`() = runBlocking {
        val store = NasSettingsStore(dataStore, cipher)
        assertTrue(store.syncedFolders.first().isEmpty())
        store.setSyncedFolders(setOf("DCIM/Camera/"))
        assertEquals(setOf("DCIM/Camera/"), store.syncedFolders.first())
        store.setSyncedFolders(emptySet())
        assertTrue(store.syncedFolders.first().isEmpty())
    }

    @Test
    fun `changing the NAS keeps the folders chosen on this device`() = runBlocking {
        val store = NasSettingsStore(dataStore, cipher)
        store.setSyncedFolders(setOf("DCIM/Camera/"))
        store.save(NasSettings("https://a.example/x/", "eric", "pw", false))
        store.save(NasSettings("https://b.example/y/", "eric", "pw", false))
        assertEquals(setOf("DCIM/Camera/"), store.syncedFolders.first())
    }

    @Test
    fun `the last sync result persists and resets for a different NAS`() = runBlocking {
        val store = NasSettingsStore(dataStore, cipher)
        store.save(NasSettings("https://a.example/x/", "eric", "pw", false))
        store.setLastSync(5_000)
        store.setLastResult(skipped = 2, notBackedUp = 7)
        assertEquals(com.localgallery.sync.LastSync(5_000, 2, 7), store.lastSync.first())

        store.save(NasSettings("https://b.example/y/", "eric", "pw", false))
        assertEquals(com.localgallery.sync.LastSync(), store.lastSync.first())
    }
}
