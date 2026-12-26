package com.localgallery.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.localgallery.data.prefs.FakeCipher
import com.localgallery.data.prefs.NasSettingsStore
import com.localgallery.sync.FakeNas
import com.localgallery.sync.Hasher
import com.localgallery.sync.SyncEngine
import com.localgallery.sync.SyncOutcome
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumEditsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File.createTempFile("albums", ".preferences_pb").apply { delete() }
    private val nas = NasRepository(NasSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, FakeCipher()))
    private val dao = FakeMediaDao()
    private val source = FakeMediaStoreSource()
    private val gallery = GalleryRepository(dao, source, Hasher(), System::currentTimeMillis, Dispatchers.IO, Dispatchers.IO)
    private val editor = AlbumEditor(gallery, nas)
    private val engine = SyncEngine(dao, gallery, source, ioDispatcher = Dispatchers.IO)
    private val server = FakeNas()

    @After
    fun tearDown() {
        scope.cancel()
        file.delete()
    }

    private fun add(id: Int, path: String) =
        FakeFile(id.toLong(), "$id.jpg", path, ByteArray(2_000) { (it * id + id).toByte() }).also { source.files += it }

    private suspend fun sync() = engine.run(server) as SyncOutcome.Completed

    @Test
    fun `renaming moves the subfolders too, stays selected and reaches the NAS without uploading`() = runBlocking {
        val top = add(1, "Pictures/Trip/")
        val inner = add(2, "Pictures/Trip/Day 1/")
        add(3, "Pictures/Other/")
        nas.setSyncedFolders(setOf("Pictures/Trip/"))
        gallery.refresh()
        engine.run(server)
        val uploads = server.mediaPuts.size

        val outcome = editor.move("Pictures/Trip/", "Pictures/Rome/")

        assertEquals(2, outcome.moved)
        assertEquals("Pictures/Rome/", top.path)
        assertEquals("Pictures/Rome/Day 1/", inner.path)
        assertEquals(setOf("Pictures/Rome/"), nas.syncedFolders.first())
        val result = sync()
        assertEquals(2, result.summary.movedOnNas)
        assertEquals(uploads, server.mediaPuts.size)
    }

    @Test
    fun `an album synced through its parent is ticked when it moves outside it`() = runBlocking {
        add(1, "DCIM/Trip/")
        nas.setSyncedFolders(setOf("DCIM/"))
        gallery.refresh()

        editor.move("DCIM/Trip/", "Pictures/Trip/")

        assertEquals(setOf("DCIM/", "Pictures/Trip/"), nas.syncedFolders.first())
    }

    @Test
    fun `the old folder stays selected while a delete from it still has to reach the NAS`() = runBlocking {
        val gone = add(1, "Pictures/Trip/")
        add(2, "Pictures/Trip/")
        nas.setSyncedFolders(setOf("Pictures/Trip/"))
        gallery.refresh()
        engine.run(server)
        // Deleted in the app while the NAS was away.
        gallery.deleteItems(gallery.items.first().filter { it.displayName == gone.name }.map { it.contentHash })

        editor.move("Pictures/Trip/", "Pictures/Rome/")

        assertEquals(setOf("Pictures/Trip/", "Pictures/Rome/"), nas.syncedFolders.first())
        val result = sync()
        assertEquals(1, result.summary.trashedOnNas)
        assertEquals(1, result.summary.movedOnNas)
    }

    @Test
    fun `an existing album is never merged into`() = runBlocking {
        add(1, "Pictures/Trip/")
        add(2, "Pictures/Rome/")
        gallery.refresh()

        val outcome = editor.move("Pictures/Trip/", "Pictures/rome/")

        assertEquals(0, outcome.moved)
        assertEquals(1, outcome.failed.size)
    }

    @Test
    fun `a new album is synced when a chosen photo was`() = runBlocking {
        add(1, "DCIM/Camera/")
        add(2, "Download/")
        nas.setSyncedFolders(setOf("DCIM/"))
        gallery.refresh()
        val items = gallery.items.first()

        editor.moveInto("Pictures/Best/", items.map { it.contentHash }.toSet())

        assertEquals(setOf("DCIM/", "Pictures/Best/"), nas.syncedFolders.first())
        assertTrue(source.files.all { it.path == "Pictures/Best/" })
    }

    @Test
    fun `an album of unsynced photos is not ticked`() = runBlocking {
        add(1, "Download/")
        nas.setSyncedFolders(setOf("DCIM/"))
        gallery.refresh()

        editor.moveInto("Pictures/Best/", gallery.items.first().map { it.contentHash }.toSet())

        assertEquals(setOf("DCIM/"), nas.syncedFolders.first())
    }

    @Test
    fun `an unsynced existing album is asked about, and synced only if chosen`() = runBlocking {
        add(1, "DCIM/Camera/")
        add(2, "Pictures/Old/")
        nas.setSyncedFolders(setOf("DCIM/"))
        gallery.refresh()
        val camera = setOf(gallery.items.first().single { it.relativePath == "DCIM/Camera/" }.contentHash)

        assertTrue(editor.leavesSync("Pictures/Old/", camera))
        assertFalse(editor.leavesSync("Pictures/New/", camera))
        editor.moveInto("Pictures/Old/", camera)
        assertEquals(setOf("DCIM/"), nas.syncedFolders.first())
    }

    @Test
    fun `undo puts files, names and folders back and the NAS ends up as before`() = runBlocking {
        val one = add(1, "DCIM/Camera/")
        add(2, "Pictures/Old/").name = "1.jpg"
        nas.setSyncedFolders(setOf("DCIM/"))
        gallery.refresh()
        engine.run(server)
        val camera = setOf(gallery.items.first().single { it.relativePath == "DCIM/Camera/" }.contentHash)
        val move = editor.moveInto("Pictures/Old/", camera, syncAlbum = true)
        assertEquals("1 (1).jpg", one.name)
        sync()

        editor.undo(move)
        sync()

        assertEquals("DCIM/Camera/", one.path)
        assertEquals("1.jpg", one.name)
        assertEquals(setOf("DCIM/"), nas.syncedFolders.first())
        assertNotNull(server.files["DCIM/Camera/1.jpg"])
    }

    @Test
    fun `top folders are left alone and folders outside them can only be deleted`() {
        assertFalse(AlbumEdits.canDelete("DCIM/"))
        assertFalse(AlbumEdits.canRename("Pictures/"))
        assertTrue(AlbumEdits.canDelete("Download/"))
        assertFalse(AlbumEdits.canRename("Download/"))
        assertTrue(AlbumEdits.canRename("DCIM/Camera/"))
    }

    @Test
    fun `a name is a single folder`() {
        assertEquals("Pictures/Rome/", AlbumEdits.child("Pictures/", " Rome "))
        assertNull(AlbumEdits.child("Pictures/", "a/b"))
        assertNull(AlbumEdits.child("Pictures/", ".."))
        assertEquals("Pictures/Trips/", AlbumEdits.parentOf("Pictures/Trips/Rome/"))
    }

    @Test
    fun `an album cannot move into itself or where Android will not have it`() = runBlocking {
        add(1, "Pictures/Trip/")
        gallery.refresh()
        val library = gallery.items.first()

        assertNotNull(AlbumEdits.problem(library, "Pictures/Trip/", "Pictures/Trip/Old/"))
        assertNotNull(AlbumEdits.problem(library, "Pictures/Trip/", "Movies/Trip/"))
        assertNull(AlbumEdits.problem(library, "Pictures/Trip/", "DCIM/Trip/"))
    }
}
