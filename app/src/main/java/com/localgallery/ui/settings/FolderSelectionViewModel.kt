package com.localgallery.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.GalleryRepository
import com.localgallery.data.NasRepository
import com.localgallery.sync.SyncScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** "Folders to sync": which device folders take part in NAS sync. */
class FolderSelectionViewModel(
    private val gallery: GalleryRepository,
    private val nas: NasRepository,
) : ViewModel() {

    val options: StateFlow<List<FolderOption>> = combine(gallery.albums, nas.syncedFolders) { albums, selected ->
        FolderOptions.build(albums, selected)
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

    fun toggle(path: String) {
        viewModelScope.launch { nas.setSyncedFolders(FolderOptions.toggle(nas.syncedFolders.first(), path)) }
    }

    class Factory(private val gallery: GalleryRepository, private val nas: NasRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = FolderSelectionViewModel(gallery, nas) as T
    }
}
