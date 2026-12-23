package com.localgallery.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.localgallery.data.prefs.FakeCipher
import com.localgallery.data.prefs.NasSettingsStore
import com.localgallery.data.remote.NasClient
import com.localgallery.data.remote.NasConfig
import com.localgallery.data.remote.NasEntry
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.NasResult
import com.localgallery.data.remote.NasUpload
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class RecordingClient(val result: NasResult<Unit>) : NasClient {
    var checks = 0
    override suspend fun checkConnection(): NasResult<Unit> { checks++; return result }
    override suspend fun ensureDirectory(relativeDir: String) = result
    override suspend fun putFile(relativePath: String, upload: NasUpload, overwrite: Boolean) = result
    override suspend fun getFile(relativePath: String, sink: OutputStream): NasResult<Long> = NasResult.Success(0)
    override suspend fun moveFile(from: String, to: String) = result
    override suspend fun trashFile(relativePath: String) = result
    override suspend fun listFiles(relativeDir: String): NasResult<List<NasEntry>> = NasResult.Success(emptyList())
}

class NasRepositoryTest {
    private lateinit var scope: CoroutineScope
    private lateinit var file: File
    private lateinit var store: NasSettingsStore
    private val configs = mutableListOf<NasConfig>()
    private var client = RecordingClient(NasResult.Success(Unit))

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        file = File.createTempFile("nasrepo", ".preferences_pb").apply { delete() }
        store = NasSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, FakeCipher())
    }

    @After
    fun tearDown() {
        scope.cancel()
        file.delete()
    }

    private fun repo() = NasRepository(store) { configs += it; client }

    private val good = NasDraft("https://nas:5001/Eric", " eric ", "secret")

    @Test
    fun `saving normalises the address and trims the user name`() = runBlocking {
        val result = repo().save(good.copy(allowCleartext = false, trustedFingerprint = "AB:CD"))

        assertEquals(SaveResult.Saved("https://nas:5001/Eric/"), result)
        val saved = repo().settings.first()
        assertEquals("https://nas:5001/Eric/", saved.baseUrl)
        assertEquals("eric", saved.username)
        assertEquals("secret", saved.password)
        assertEquals("AB:CD", saved.trustedFingerprint)
    }

    @Test
    fun `invalid input is rejected and nothing is saved`() = runBlocking {
        assertTrue(repo().save(good.copy(baseUrl = "nas")) is SaveResult.Invalid)
        assertTrue(repo().save(good.copy(username = "  ")) is SaveResult.Invalid)
        assertTrue(repo().save(good.copy(password = "")) is SaveResult.Invalid)
        assertFalse(repo().settings.first().isConfigured)
    }

    @Test
    fun `testing a connection does not save anything`() = runBlocking {
        val result = repo().testConnection(good)

        assertTrue(result is NasResult.Success)
        assertEquals(1, client.checks)
        assertFalse(repo().settings.first().isConfigured)
        assertEquals("https://nas:5001/Eric/", configs.single().baseUrl)
        assertEquals("eric", configs.single().username)
    }

    @Test
    fun `testing with missing fields reports a friendly error without contacting the NAS`() = runBlocking {
        val result = repo().testConnection(good.copy(password = ""))

        assertTrue(result is NasResult.Failure)
        assertEquals(0, client.checks)
        assertTrue(configs.isEmpty())
    }

    @Test
    fun `a failure from the client is passed through`() = runBlocking {
        client = RecordingClient(NasResult.Failure(NasError.Unauthorized(401)))
        assertEquals(NasResult.Failure(NasError.Unauthorized(401)), repo().testConnection(good))
    }

    @Test
    fun `no client until the NAS has been set up`() = runBlocking {
        val repo = repo()
        assertNull(repo.client(repo.settings.first()))
        repo.save(good)
        assertTrue(repo.client(repo.settings.first()) != null)
    }
}
