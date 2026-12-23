package com.localgallery.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.Album
import com.localgallery.data.GalleryRepository
import com.localgallery.data.MediaItem
import com.localgallery.data.ScanResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A folder filter chip. */
data class FolderChip(val relativePath: String, val name: String, val count: Int)

data class GalleryUiState(
    val sections: List<MonthSection> = emptyList(),
    val folders: List<FolderChip> = emptyList(),
    /** `relativePath` of the active folder filter, or null for "All". */
    val selectedFolder: String? = null,
    val totalCount: Int = 0,
    val selecting: Boolean = false,
    val selection: Set<String> = emptySet(),
    val isRefreshing: Boolean = false,
    /** False until the first device scan finishes, so we can tell "still loading" from "no media". */
    val loaded: Boolean = false,
    val message: String? = null,
) {
    /** Items currently shown, in display order. The viewer pages through exactly this list. */
    val visibleItems: List<MediaItem> by lazy(LazyThreadSafetyMode.NONE) { sections.flatMap { it.items } }
}

class GalleryViewModel(private val repository: GalleryRepository) : ViewModel() {

    private val selectedFolder = MutableStateFlow<String?>(null)
    private val selecting = MutableStateFlow(false)
    private val selection = MutableStateFlow<Set<String>>(emptySet())
    private val refreshing = MutableStateFlow(false)
    private val firstScanDone = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    private var started = false

    val albums: StateFlow<List<Album>> =
        repository.albums.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val allItems: StateFlow<List<MediaItem>> =
        repository.items.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private data class Browse(
        val sections: List<MonthSection>,
        val folders: List<FolderChip>,
        val folder: String?,
        val total: Int,
    )

    private val browse = combine(allItems, albums, selectedFolder) { items, albums, folder ->
        // A filter on a folder that no longer has any media quietly falls back to "All".
        val effective = folder?.takeIf { f -> albums.any { it.relativePath == f } }
        val filtered = if (effective == null) items else items.filter { it.relativePath == effective }
        Browse(
            sections = groupByMonth(filtered),
            folders = albums.map { FolderChip(it.relativePath, it.name, it.itemCount) },
            folder = effective,
            total = items.size,
        )
    }.flowOn(Dispatchers.Default)

    private data class Status(
        val selecting: Boolean,
        val selection: Set<String>,
        val refreshing: Boolean,
        val loaded: Boolean,
        val message: String?,
    )

    private val status = combine(selecting, selection, refreshing, firstScanDone, message) { sel, picked, ref, done, msg ->
        Status(sel, picked, ref, done, msg)
    }

    val uiState: StateFlow<GalleryUiState> = combine(browse, status) { b, s ->
        GalleryUiState(
            sections = b.sections,
            folders = b.folders,
            selectedFolder = b.folder,
            totalCount = b.total,
            selecting = s.selecting,
            selection = s.selection,
            isRefreshing = s.refreshing,
            loaded = s.loaded,
            message = s.message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GalleryUiState())

    /** Call once media permission is held: runs the first scan and keeps the library in step with the device. */
    @OptIn(FlowPreview::class)
    fun onMediaPermissionGranted() {
        if (started) return
        started = true
        refresh()
        viewModelScope.launch {
            repository.deviceChanges().debounce(CHANGE_DEBOUNCE_MS).collect { refresh() }
        }
    }

    /** Pull-to-refresh. In Milestone 1 this re-reads the device only; NAS sync arrives in Milestone 3. */
    fun refresh() {
        if (refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                message.value = summarize(repository.refresh())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't read your library: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                refreshing.value = false
                firstScanDone.value = true
            }
        }
    }

    fun dismissMessage() {
        message.value = null
    }

    fun selectFolder(relativePath: String?) {
        selectedFolder.value = relativePath
        exitSelection()
    }

    fun startSelecting() {
        selecting.value = true
        selection.value = emptySet()
    }

    fun enterSelection(contentHash: String) {
        selecting.value = true
        selection.value = setOf(contentHash)
    }

    fun toggleSelection(contentHash: String) {
        val current = selection.value
        selection.value = if (contentHash in current) current - contentHash else current + contentHash
    }

    fun selectAllVisible(hashes: Collection<String>) {
        selection.value = hashes.toSet()
    }

    /** Deselects everything but stays in selection mode. */
    fun clearSelection() {
        selection.value = emptySet()
    }

    fun exitSelection() {
        selecting.value = false
        selection.value = emptySet()
    }

    private fun summarize(result: ScanResult): String? = when {
        result.errors.isNotEmpty() ->
            "${result.errors.size} file(s) couldn't be read and were skipped. First: ${result.errors.first()}"
        result.deletionsSkipped -> "The device reported no media, so existing items were kept."
        else -> null
    }

    class Factory(private val repository: GalleryRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = GalleryViewModel(repository) as T
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 1_500L
    }
}
