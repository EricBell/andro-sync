package com.localgallery.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewPrefsStoreTest {
    @Test
    fun `albums sort by name until another order is chosen and the choice is kept`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File.createTempFile("view", ".preferences_pb").apply { delete() }
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
            assertEquals(AlbumSort.NAME, ViewPrefsStore(dataStore).albumSort.first())

            ViewPrefsStore(dataStore).setAlbumSort(AlbumSort.CREATED)

            assertEquals(AlbumSort.CREATED, ViewPrefsStore(dataStore).albumSort.first())
        } finally {
            scope.cancel()
            file.delete()
        }
    }
}
