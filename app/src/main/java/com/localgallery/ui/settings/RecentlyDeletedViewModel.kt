package com.localgallery.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.sync.DeletedItem
import com.localgallery.sync.DeletedListing
import com.localgallery.sync.RestoreResult
import com.localgallery.sync.SyncController
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class RecentlyDeletedUiState(
    val loading: Boolean = false,
    val items: List<DeletedItem> = emptyList(),
    val selection: Set<String> = emptySet(),
    /** The NAS could not be reached, so the list is unknown (not empty). */
    val offline: Boolean = false,
    val restoring: Boolean = false,
    /** A problem or result for the user to read. */
    val message: String? = null,
)

/** "Recently deleted": photos in the NAS trash that can be brought back. Everything here needs the NAS. */
class RecentlyDeletedViewModel(private val sync: SyncController) : ViewModel() {
    private val mutableState = MutableStateFlow(RecentlyDeletedUiState())
    val state: StateFlow<RecentlyDeletedUiState> = mutableState

    fun load() {
        if (mutableState.value.loading || mutableState.value.restoring) return
        mutableState.value = mutableState.value.copy(loading = true, message = null)
        viewModelScope.launch {
            val next = try {
                when (val listing = sync.loadDeleted()) {
                    is DeletedListing.Items -> mutableState.value.copy(
                        loading = false,
                        items = listing.items,
                        selection = mutableState.value.selection.intersect(listing.items.map { it.contentHash }.toSet()),
                        offline = false,
                    )
                    DeletedListing.Offline -> mutableState.value.copy(loading = false, offline = true)
                    is DeletedListing.Failed -> mutableState.value.copy(loading = false, offline = false, message = listing.message)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value.copy(loading = false, message = "Couldn't load the list: ${e.message ?: e.javaClass.simpleName}")
            }
            mutableState.value = next
        }
    }

    fun toggle(hash: String) {
        val current = mutableState.value.selection
        mutableState.value = mutableState.value.copy(selection = if (hash in current) current - hash else current + hash)
    }

    fun selectAll() {
        val all = mutableState.value.items.map { it.contentHash }.toSet()
        mutableState.value = mutableState.value.copy(selection = if (mutableState.value.selection == all) emptySet() else all)
    }

    fun restoreSelected() {
        val picked = mutableState.value.selection
        if (picked.isEmpty() || mutableState.value.restoring) return
        mutableState.value = mutableState.value.copy(restoring = true, message = null)
        viewModelScope.launch {
            val result = try {
                sync.restore(picked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RestoreResult(error = "Couldn't restore: ${e.message ?: e.javaClass.simpleName}")
            }
            mutableState.value = mutableState.value.copy(restoring = false, selection = emptySet(), message = describe(result))
            load()
        }
    }

    fun dismissMessage() {
        mutableState.value = mutableState.value.copy(message = null)
    }

    private fun describe(r: RestoreResult): String = when {
        r.error != null -> r.error
        r.offline && r.restored == 0 -> "Your NAS isn't reachable right now. Try again when you're on your home network."
        else -> buildString {
            if (r.restored > 0) append(if (r.restored == 1) "Restored 1 item." else "Restored ${r.restored} items.")
            if (r.renamed > 0) append(" ${r.renamed} renamed because the name is now used by another file.")
            if (r.offline) append(" The NAS went offline; the rest was not restored.")
            if (r.notInTrash.isNotEmpty()) append(" Not in the NAS trash any more: ${r.notInTrash.joinToString()}.")
            if (r.failed.isNotEmpty()) append(" Couldn't restore: ${r.failed.first()}")
        }.trim().ifEmpty { "Nothing to restore." }
    }

    class Factory(private val sync: SyncController) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RecentlyDeletedViewModel(sync) as T
    }
}
