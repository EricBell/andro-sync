package com.localgallery.ui.compare

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.ExtraCopy
import com.localgallery.data.GalleryRepository
import com.localgallery.data.Match
import com.localgallery.data.MediaItem
import com.localgallery.data.SelectionCheck
import com.localgallery.sync.SystemDeleteRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DuplicatesState(
    val checking: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val removing: Boolean = false,
    val extras: List<ExtraCopy> = emptyList(),
    val likely: List<Match<MediaItem>> = emptyList(),
    /** Progress through the videos being looked at; null when that is finished. */
    val looking: Pair<Int, Int>? = null,
    val errors: List<String> = emptyList(),
    val message: String? = null,
)

/** The result of "Check duplicates" on a selection; [result] is null while it is running. */
data class CheckState(val result: SelectionCheck? = null, val error: String? = null)

/** The "Remove duplicates" screen: exact copies to remove, and videos that only look alike. */
class DuplicatesViewModel(private val repository: GalleryRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(DuplicatesState())
    val state: StateFlow<DuplicatesState> = mutableState

    /** Android's own delete prompt, when extra copies cannot be removed silently. */
    private val approvalFlow = MutableStateFlow<SystemDeleteRequest?>(null)
    val approval: StateFlow<SystemDeleteRequest?> = approvalFlow

    private val selectionFlow = MutableStateFlow(CheckState())
    val selectionCheck: StateFlow<CheckState> = selectionFlow
    private var selectionJob: Job? = null
    private var selectionKeys: Set<String> = emptySet()

    /** Checks these items against each other. Calling again with the same ones (or fewer, after a delete) does nothing. */
    fun checkSelected(items: List<MediaItem>) {
        val keys = items.map { it.contentHash }.toSet()
        if (keys.isEmpty() || selectionKeys.containsAll(keys)) return
        selectionJob?.cancel()
        selectionKeys = keys
        selectionFlow.value = CheckState()
        selectionJob = viewModelScope.launch {
            selectionFlow.value = try {
                CheckState(repository.checkSelection(items))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DuplicatesViewModel", "Couldn't check the selection", e)
                CheckState(error = "Couldn't check: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun closeSelectionCheck() {
        selectionJob?.cancel()
        selectionKeys = emptySet()
        selectionFlow.value = CheckState()
    }

    private var check: Job? = null
    private var likely: Job? = null

    /** Starts looking, unless the screen is already open. */
    fun open() {
        if (check != null) return
        mutableState.value = DuplicatesState(checking = true)
        check = viewModelScope.launch {
            try {
                val scan = repository.findDuplicates { done, total -> mutableState.update { it.copy(done = done, total = total) } }
                mutableState.update {
                    it.copy(
                        checking = false,
                        extras = scan.extras,
                        errors = scan.errors,
                        message = if (scan.allowed) {
                            null
                        } else {
                            "To compare copies exactly, allow All files access or photo location for this app. " +
                                "Without it Android hides location data, and different files could look identical."
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't look for duplicates", e)
            }
        }
        likely = viewModelScope.launch {
            try {
                repository.items.collectLatest { items ->
                    val groups = repository.likelyDuplicates(items) { done, total ->
                        mutableState.update { it.copy(looking = done to total) }
                    }
                    mutableState.update { it.copy(likely = groups, looking = null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't compare videos", e)
            }
        }
    }

    fun close() {
        check?.cancel()
        likely?.cancel()
        check = null
        likely = null
        approvalFlow.value = null
        mutableState.value = DuplicatesState()
    }

    /** Permanently removes the listed extra copies; the user has confirmed this. */
    fun removeExtras() {
        val extras = mutableState.value.extras
        if (extras.isEmpty() || mutableState.value.removing) return
        mutableState.update { it.copy(removing = true, message = null) }
        viewModelScope.launch {
            try {
                val outcome = repository.removeDuplicates(extras)
                val waiting = outcome.needsApproval.map { it.mediaStoreId }.toSet()
                val sender = if (waiting.isEmpty()) null else repository.deleteRequest(outcome.needsApproval)
                if (sender != null) approvalFlow.value = SystemDeleteRequest(outcome.needsApproval, sender)
                val text = buildString {
                    append("Removed ${copies(outcome.removed)}.")
                    if (sender != null) {
                        append(" Android needs your approval for ${waiting.size} more.")
                    } else if (waiting.isNotEmpty()) {
                        append(" ${waiting.size} need All files access (in Menu) to be removed.")
                    }
                    if (outcome.skipped > 0) append(" ${outcome.skipped} changed since the check and were left alone.")
                    if (outcome.failed.isNotEmpty()) append(" ${outcome.failed.size} couldn't be removed: ${outcome.failed.first()}")
                }
                mutableState.update { s ->
                    s.copy(removing = false, extras = s.extras.filter { it.mediaStoreId in waiting }, message = text)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't remove the copies", e)
            }
        }
    }

    /** These were never separate photos in the database, so there is nothing to record either way. */
    fun onApprovalResult(approved: Boolean) {
        val request = approvalFlow.value ?: return
        approvalFlow.value = null
        mutableState.update {
            if (approved) {
                it.copy(extras = emptyList(), message = "Removed ${copies(request.items.size)} you approved.")
            } else {
                it.copy(message = "Those copies were not removed.")
            }
        }
    }

    private fun copies(count: Int) = if (count == 1) "1 extra copy" else "$count extra copies"

    private fun fail(what: String, e: Exception) {
        Log.w("DuplicatesViewModel", what, e)
        mutableState.update { it.copy(checking = false, removing = false, message = "$what: ${e.message ?: e.javaClass.simpleName}") }
    }

    class Factory(private val repository: GalleryRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = DuplicatesViewModel(repository) as T
    }
}
