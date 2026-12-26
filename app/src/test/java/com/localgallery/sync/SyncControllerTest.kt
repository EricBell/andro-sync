package com.localgallery.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.localgallery.data.FakeFile
import com.localgallery.data.FakeMediaDao
import com.localgallery.data.FakeMediaStoreSource
import com.localgallery.data.GalleryRepository
import com.localgallery.data.NasDraft
import com.localgallery.data.NasRepository
import com.localgallery.data.prefs.FakeCipher
import com.localgallery.data.prefs.NasSettingsStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File.createTempFile("controller", ".preferences_pb").apply { delete() }
    private val store = NasSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, FakeCipher())
    private val nas = FakeNas()
    private val repository = NasRepository(store) { nas }
    private val dao = FakeMediaDao()
    private val source = FakeMediaStoreSource()
    private val log = SyncLog()
    private var backgroundCancels = 0

    /** A new controller over the same saved settings, as after an app restart. */
    private fun controller(): SyncController {
        val gallery = GalleryRepository(dao, source, Hasher(), System::currentTimeMillis, Dispatchers.IO, Dispatchers.IO)
        return SyncController(
            scope = scope,
            engine = SyncEngine(dao, gallery, source, Hasher(), log, System::currentTimeMillis, Dispatchers.IO),
            nasRepository = repository,
            mediaStore = source,
            log = log,
            fullAccess = { true },
            localNetworkAllowed = { true },
            cancelBackgroundSync = { backgroundCancels++ },
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        file.delete()
    }

    private suspend fun setUpLibrary() {
        repository.save(NasDraft("https://nas/share/", "user", "secret"))
        repository.setSyncedFolders(setOf("DCIM/"))
        source.files += FakeFile(1, "a.jpg", "DCIM/Camera/", ByteArray(2_000) { it.toByte() })
    }

    private suspend fun SyncController.startAndWaitUntilUploading() = scope.async { sync(userRequested = true) }.also {
        withTimeout(5_000) { while (state.value !is SyncState.Syncing) delay(10) }
    }

    @Test
    fun `stop ends the run, and only the user can start it again`() = runBlocking {
        setUpLibrary()
        val controller = controller()
        nas.hangOn = "DCIM/Camera/a.jpg"
        val run = controller.startAndWaitUntilUploading()

        controller.stop()

        assertTrue(withTimeout(5_000) { run.await() } is SyncState.Stopped)
        assertEquals(1, backgroundCancels)
        nas.hangOn = null
        // App open, the background worker and edits, before and after a restart.
        assertTrue(controller.sync(automatic = true) is SyncState.Stopped)
        assertTrue(controller().sync(automatic = false) is SyncState.Stopped)
        assertTrue(nas.mediaPuts.isEmpty())
        assertTrue(repository.lastSync.first().stopped)

        val resumed = controller.sync(userRequested = true)

        assertEquals(1, (resumed as SyncState.Completed).summary.uploaded)
        assertTrue(!repository.lastSync.first().stopped)
    }

    @Test
    fun `held moves wait for Move, and Not now moves nothing`() = runBlocking {
        setUpLibrary()
        source.files.clear()
        val files = (1..11).map { i -> FakeFile(i.toLong(), "$i.jpg", "DCIM/Camera/", ByteArray(2_000) { (it * i + i).toByte() }) }
        source.files += files
        val controller = controller()
        controller.sync(userRequested = true)
        files.forEach { it.path = "DCIM/Trip/" }

        controller.sync(userRequested = true)
        assertEquals(11, controller.heldMoves.value.size)
        assertTrue(controller.movePreview.value)

        controller.declineMoves()
        assertTrue(!controller.movePreview.value)
        assertTrue(nas.moves.isEmpty())
        controller.reviewMoves()
        assertTrue(controller.movePreview.value)

        controller.confirmMoves()
        withTimeout(5_000) { while (nas.moves.size < 11 || controller.isRunning) delay(10) }
        assertTrue(controller.heldMoves.value.isEmpty())
        assertTrue(!controller.movePreview.value)
    }

    @Test
    fun `stop with nothing running changes nothing`() = runBlocking {
        setUpLibrary()

        controller().stop()

        assertEquals(0, backgroundCancels)
        assertTrue(controller().sync() is SyncState.Completed)
    }
}
