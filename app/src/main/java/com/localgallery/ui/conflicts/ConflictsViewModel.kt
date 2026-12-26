package com.localgallery.ui.conflicts

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.GalleryRepository
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.data.local.MediaSyncState
import com.localgallery.sync.ConflictChoice
import com.localgallery.sync.ConflictLookup
import com.localgallery.sync.ConflictSides
import com.localgallery.sync.NameConflict
import com.localgallery.sync.SyncController
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The conflict being looked at. [busy] says what is in progress, if anything. */
data class OpenConflict(
    val conflict: NameConflict,
    val busy: String? = null,
    val sides: ConflictSides? = null,
    val local: MediaItem? = null,
    val localMetadata: MediaMetadata? = null,
    /** The NAS file, once fetched, as something the screen can show and play. */
    val nas: MediaItem? = null,
    val nasMetadata: MediaMetadata? = null,
    val verdict: String? = null,
    val message: String? = null,
    val done: Boolean = false,
)

class ConflictsViewModel(
    private val sync: SyncController,
    private val repository: GalleryRepository,
    /** Where NAS copies are kept while being looked at. */
    private val cacheDir: File,
) : ViewModel() {
    val conflicts: StateFlow<List<NameConflict>> = sync.conflicts

    private val mutableState = MutableStateFlow<OpenConflict?>(null)
    val open: StateFlow<OpenConflict?> = mutableState
    private var job: Job? = null

    fun open(conflict: NameConflict) {
        if (mutableState.value?.conflict == conflict) return
        close()
        mutableState.value = OpenConflict(conflict, busy = "Reading both files…")
        run("Couldn't open the conflict") {
            when (val found = sync.inspectConflict(conflict)) {
                is ConflictLookup.Failed -> update { it.copy(busy = null, message = found.message) }
                is ConflictLookup.Found -> {
                    val sides = found.sides
                    val item = sides.local?.let { row -> repository.items.first().firstOrNull { it.contentHash == row.contentHash } }
                    val metadata = item?.let { attempt { repository.metadata(it) } }
                    update {
                        it.copy(
                            busy = null,
                            sides = sides,
                            local = item,
                            localMetadata = metadata,
                            message = if (sides.isOpen) null else "This conflict is already settled.",
                            done = !sides.isOpen,
                        )
                    }
                }
            }
        }
    }

    /** Downloads the NAS file into temporary storage, to see it beside the device's. */
    fun fetchNasCopy() {
        val current = mutableState.value ?: return
        val path = current.sides?.nasPath ?: return
        if (current.busy != null) return
        update { it.copy(busy = "Fetching the NAS copy…", message = null) }
        run("Couldn't fetch the NAS copy") {
            val name = path.substringAfterLast('/')
            val file = File(cacheDir, name)
            val error = sync.fetchConflictCopy(path, file)
            if (error != null) {
                update { it.copy(busy = null, message = error) }
                return@run
            }
            val mime = current.sides.nasItem?.mimeType ?: current.local?.mimeType.orEmpty()
            val isVideo = mime.startsWith("video/")
            val metadata = attempt { repository.fileMetadata(file, isVideo) }
            val verdict = current.local?.let { repository.compareWithFile(it, file, isVideo) }
            val item = MediaItem(
                contentHash = "nas-copy",
                mediaStoreId = 0,
                uri = android.net.Uri.fromFile(file).toString(),
                displayName = name,
                relativePath = current.conflict.relativePath,
                mimeType = mime,
                sizeBytes = file.length(),
                dateTakenMillis = current.sides.nasItem?.dateTakenMillis ?: 0,
                durationMs = verdict?.fileDurationMs ?: 0,
                isVideo = isVideo,
                syncState = MediaSyncState.SYNCED,
            )
            update { it.copy(busy = null, nas = item, nasMetadata = metadata, verdict = verdict?.text) }
        }
    }

    fun resolve(choice: ConflictChoice) {
        val current = mutableState.value ?: return
        val sides = current.sides ?: return
        if (current.busy != null) return
        update { it.copy(busy = "Working…", message = null) }
        run("Couldn't settle the conflict") {
            val result = sync.resolveConflict(current.conflict, choice, sides)
            update { it.copy(busy = null, message = result.message, done = result.done) }
        }
    }

    fun close() {
        job?.cancel()
        job = null
        mutableState.value = null
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    private fun update(change: (OpenConflict) -> OpenConflict) = mutableState.update { it?.let(change) }

    private suspend fun <T> attempt(read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ConflictsViewModel", "Couldn't read file details", e)
        null
    }

    private fun run(what: String, block: suspend () -> Unit) {
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ConflictsViewModel", what, e)
                update { it.copy(busy = null, message = "$what: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    class Factory(private val sync: SyncController, private val repository: GalleryRepository, private val cacheDir: File) :
        ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ConflictsViewModel(sync, repository, cacheDir) as T
    }
}
