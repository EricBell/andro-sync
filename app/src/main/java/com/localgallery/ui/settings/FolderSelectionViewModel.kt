package com.localgallery.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.GalleryRepository
import com.localgallery.data.NasRepository
import com.localgallery.sync.NasFolderListing
import com.localgallery.sync.SyncController
import com.localgallery.sync.SyncScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the folder screen knows about the NAS. */
data class NasFolderState(
    val loading: Boolean = false,
    /** Null until the list has been read, or when it could not be. */
    val folders: Map<String, Int>? = null,
    /** Why the NAS folders are missing. */
    val note: String? = null,
)

/** "Folders to sync": which device and NAS folders take part in NAS sync. */
class FolderSelectionViewModel(
    private val gallery: GalleryRepository,
    private val nas: NasRepository,
    private val sync: SyncController,
) : ViewModel() {

    private val mutableNasState = MutableStateFlow(NasFolderState())
    val nasState: StateFlow<NasFolderState> = mutableNasState
    private var loadJob: Job? = null

    val options: StateFlow<List<FolderOption>> = combine(gallery.albums, nas.syncedFolders, mutableNasState) { albums, selected, onNas ->
        FolderOptions.build(albums, selected, onNas.folders)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** One line for the Menu row. */
    val summary: StateFlow<String> = combine(gallery.albums, nas.syncedFolders) { albums, selected ->
        if (selected.isEmpty()) {
            "None selected. Nothing will sync."
        } else {
            val scope = SyncScope.of(selected)
            val items = albums.filter { scope.contains(it.relativePath) }.sumOf { it.itemCount }
            "$items photos and videos in the chosen folders"
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** The folders chosen for sync, so other screens can tell which photos sync touches. */
    val syncScope: StateFlow<SyncScope> = nas.syncedFolders.map { SyncScope.of(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SyncScope.of(emptyList()))

    /** Reads the NAS folder list; called each time the screen opens. */
    fun loadNasFolders() {
        if (loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            mutableNasState.value = mutableNasState.value.copy(loading = true, note = null)
            mutableNasState.value = when (val listing = sync.loadNasFolders()) {
                is NasFolderListing.Folders -> NasFolderState(folders = listing.counts)
                NasFolderListing.Offline -> NasFolderState(note = "Your NAS is not reachable, so its folders are not listed.")
                is NasFolderListing.Failed -> NasFolderState(note = "NAS folders are not listed. ${listing.message}")
            }
        }
    }

    /** Ticks every listed folder, from the device and the NAS. */
    fun selectAll() {
        val listed = options.value.map { it.path }
        viewModelScope.launch { nas.setSyncedFolders(FolderOptions.selectAll(nas.syncedFolders.first(), listed)) }
    }

    /** Unticks everything. Stops syncing only; no file is deleted. */
    fun clearAll() {
        viewModelScope.launch { nas.setSyncedFolders(emptySet()) }
    }

    fun toggle(path: String) {
        viewModelScope.launch { nas.setSyncedFolders(FolderOptions.toggle(nas.syncedFolders.first(), path)) }
    }

    class Factory(
        private val gallery: GalleryRepository,
        private val nas: NasRepository,
        private val sync: SyncController,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = FolderSelectionViewModel(gallery, nas, sync) as T
    }
}
