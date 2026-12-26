package com.localgallery.ui.gallery

import android.util.Log
import androidx.lifecycle.ViewModel
import java.io.IOException
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.Album
import com.localgallery.data.AlbumEditor
import com.localgallery.data.AlbumMove
import com.localgallery.data.folderNameOf
import com.localgallery.data.prefs.AlbumSort
import com.localgallery.data.prefs.ViewPrefsStore
import com.localgallery.data.GalleryRepository
import com.localgallery.data.DeleteOutcome
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.data.MoveOutcome
import com.localgallery.data.ScanResult
import com.localgallery.sync.SyncController
import com.localgallery.sync.SyncPill
import com.localgallery.sync.SyncPills
import com.localgallery.sync.SyncState
import com.localgallery.sync.SystemDeleteRequest
import com.localgallery.ui.onboarding.MediaAccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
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
    /** True when the user shared only selected photos, so the grid is a partial view of the library. */
    val limitedAccess: Boolean = false,
    /** The one-line sync status at the top of the grid. */
    val pill: SyncPill? = null,
) {
    /** Items currently shown, in display order. The viewer pages through exactly this list. */
    val visibleItems: List<MediaItem> by lazy(LazyThreadSafetyMode.NONE) { sections.flatMap { it.items } }
}

/** The result of a move into an album. [move] is set when there is something to undo. */
data class MoveNotice(val text: String, val move: AlbumMove? = null, val previousAlbum: String? = null)

/** A move waiting for the user to say whether the album it goes into should be synced. */
data class SyncQuestion(val hashes: Set<String>, val path: String)

class GalleryViewModel(
    private val repository: GalleryRepository,
    private val sync: SyncController,
    private val viewPrefs: ViewPrefsStore,
    private val albumEditor: AlbumEditor,
) : ViewModel() {

    /** The order of the Albums tab, remembered between runs. */
    val albumSort: StateFlow<AlbumSort> =
        viewPrefs.albumSort.stateIn(viewModelScope, SharingStarted.Eagerly, AlbumSort.NAME)

    private val modeFlow = MutableStateFlow(GalleryMode.MANAGE)

    /** The Pictures tab's mode. Deliberately not saved, so every start of the app is in Manage. */
    val mode: StateFlow<GalleryMode> = modeFlow

    fun setMode(mode: GalleryMode) {
        modeFlow.value = mode
    }

    fun setAlbumSort(sort: AlbumSort) {
        viewModelScope.launch { viewPrefs.setAlbumSort(sort) }
    }

    /** NAS sync progress and results; the shell shows the delete confirmation from this. */
    val syncState: StateFlow<SyncState> = sync.state

    /** For the Details sheet. Null if the file could not be read. */
    suspend fun metadata(item: MediaItem): MediaMetadata? = try {
        repository.metadata(item)
    } catch (e: IOException) {
        Log.w("GalleryViewModel", "Couldn't read details of ${item.displayName}", e)
        null
    } catch (e: SecurityException) {
        Log.w("GalleryViewModel", "Not allowed to read details of ${item.displayName}", e)
        null
    }

    /** For the Sync log screen. */
    val logEntries = sync.logEntries

    private val checkResultFlow = MutableStateFlow<String?>(null)

    /** The outcome of the last "Check NAS", for the Menu screen. */
    val checkResult: StateFlow<String?> = checkResultFlow

    /** Compares the NAS with the index and re-uploads what is missing. Never deletes anything. */
    fun checkNas() {
        if (mediaAccess.value == MediaAccess.DENIED) return
        viewModelScope.launch {
            checkResultFlow.value = "Checking the NAS..."
            checkResultFlow.value = try {
                repository.refresh(fullAccess = mediaAccess.value == MediaAccess.FULL)
                describeCheck(sync.checkNas())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't check the NAS: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun describeCheck(state: SyncState): String = when (state) {
        is SyncState.Completed -> {
            val s = state.summary
            buildList {
                add(
                    if (s.uploaded == 0) "Everything in your chosen folders is on the NAS."
                    else "${s.uploaded} file(s) were copied to the NAS.",
                )
                val waiting = sync.heldMoves.value.size
                if (waiting > 0) add("$waiting move(s) are waiting for your OK.")
                if (s.missingEverywhere.isNotEmpty()) {
                    add(
                        "${s.missingEverywhere.size} file(s) are missing from the NAS and are not on this phone, " +
                            "so they can't be restored from here. First: ${s.missingEverywhere.first()}",
                    )
                }
                if (s.unknownOnNas > 0) add("${s.unknownOnNas} other file(s) on the NAS were left alone.")
                if (s.problems.isNotEmpty()) add("${s.problems.size} item(s) were skipped. First: ${s.problems.first()}")
            }.joinToString(" ")
        }
        else -> syncMessage(state) ?: "The check didn't run."
    }

    /** Android's own delete prompt, when deletes could not be done silently. */
    val systemDelete: StateFlow<SystemDeleteRequest?> = sync.systemDelete


    private val selectedFolder = MutableStateFlow<String?>(null)
    private val selecting = MutableStateFlow(false)
    private val selection = MutableStateFlow<Set<String>>(emptySet())
    private val refreshing = MutableStateFlow(false)
    private val firstScanDone = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)
    private val mediaAccess = MutableStateFlow(MediaAccess.DENIED)

    private var started = false

    val albums: StateFlow<List<Album>> =
        repository.albums.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val allItems: StateFlow<List<MediaItem>> =
        repository.items.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Everything in the library, whatever folder the grid is showing. */
    val library: StateFlow<List<MediaItem>> get() = allItems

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
        val limitedAccess: Boolean,
    )

    private val status = combine(
        combine(selecting, selection, refreshing) { sel, picked, ref -> Triple(sel, picked, ref) },
        combine(firstScanDone, message, mediaAccess) { done, msg, access -> Triple(done, msg, access) },
    ) { (sel, picked, ref), (done, msg, access) ->
        Status(sel, picked, ref, done, msg, limitedAccess = access == MediaAccess.LIMITED)
    }

    /** Re-evaluates "Synced 5 min ago" as time passes. */
    private val minuteTicker = flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }

    private val pill = combine(sync.state, sync.lastSync, sync.heldMoves, minuteTicker) { syncState, last, held, _ ->
        SyncPills.of(syncState, last, System.currentTimeMillis(), held.size)
    }

    val uiState: StateFlow<GalleryUiState> = combine(browse, status, pill) { b, s, syncPill ->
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
            limitedAccess = s.limitedAccess,
            pill = syncPill,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GalleryUiState())

    /**
     * Call whenever the media access level is (re)read. The first time access is not [MediaAccess.DENIED] this
     * runs the first scan and starts following device changes. Any later change of level (for example limited
     * to full after the user opens Settings) rescans automatically, so no manual refresh is needed.
     */
    @OptIn(FlowPreview::class)
    fun onMediaAccessChanged(access: MediaAccess) {
        val previous = mediaAccess.value
        mediaAccess.value = access
        if (access == MediaAccess.DENIED) return
        if (!started) {
            started = true
            refresh()
            // Opening the app syncs too. This can run before the screen's own start trigger knows the access level.
            sync.requestSync(automatic = true)
            viewModelScope.launch {
                repository.deviceChanges().debounce(CHANGE_DEBOUNCE_MS).collect { refresh() }
            }
        } else if (access != previous) {
            refresh()
        }
    }

    /** Pull-to-refresh: re-read the device, then sync with the NAS (if one is set up) and report the result. */
    fun pullToRefresh() {
        if (refreshing.value) return
        if (mediaAccess.value == MediaAccess.DENIED) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                val scanMessage = summarize(repository.refresh(fullAccess = mediaAccess.value == MediaAccess.FULL))
                // The status pill reports how the sync went; only the device scan's own notice is worth a banner.
                sync.sync(automatic = false, userRequested = true)
                message.value = scanMessage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't refresh: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                refreshing.value = false
                firstScanDone.value = true
            }
        }
    }

    /** The app came to the foreground: sync quietly in the background (skipped if one just finished). */
    fun onAppStart() {
        if (mediaAccess.value == MediaAccess.DENIED) return
        sync.requestSync(automatic = true)
    }

    fun onAppStop() = sync.onAppBackgrounded()

    fun stopSync() = sync.stop()

    fun resumeSync() = sync.resume()

    fun confirmHeldDeletes() = sync.confirmDeletes()

    fun dismissHeldDeletes() = sync.dismissDeleteConfirmation()

    val heldMoves = sync.heldMoves
    val movePreview = sync.movePreview

    fun confirmHeldMoves() = sync.confirmMoves()

    fun declineHeldMoves() = sync.declineMoves()

    fun reviewHeldMoves() = sync.reviewMoves()

    fun onSystemDeleteResult(approved: Boolean) = sync.onSystemDeleteResult(approved)

    /** Android's own approval prompt for files the user chose to delete here (no All Files Access). */
    private val userDeleteApprovalFlow = MutableStateFlow<SystemDeleteRequest?>(null)
    val userDeleteApproval: StateFlow<SystemDeleteRequest?> = userDeleteApprovalFlow

    /**
     * Deletes photos the user picked: gone from the phone now, tombstoned in the database, and moved to the NAS
     * trash by the next sync (which starts straight away; offline it waits).
     */
    fun deleteItems(hashes: Set<String>) {
        if (hashes.isEmpty()) return
        exitSelection()
        viewModelScope.launch {
            try {
                val outcome = repository.deleteItems(hashes)
                if (outcome.needsApproval.isNotEmpty()) requestUserDeleteApproval(outcome)
                reportEdit(deleteSummary(outcome), changed = outcome.deleted > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't delete: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun requestUserDeleteApproval(outcome: DeleteOutcome) {
        val sender = repository.deleteRequest(outcome.needsApproval)
        if (sender == null) {
            message.value = "Android needs your approval to delete these photos but cannot ask for it. " +
                "Allow All files access in Menu to delete them here."
        } else {
            userDeleteApprovalFlow.value = SystemDeleteRequest(outcome.needsApproval, sender)
        }
    }

    /** The user answered Android's delete prompt for photos they chose to delete. */
    fun onUserDeleteResult(approved: Boolean) {
        val request = userDeleteApprovalFlow.value ?: return
        userDeleteApprovalFlow.value = null
        if (!approved) {
            message.value = "Nothing was deleted."
            return
        }
        viewModelScope.launch {
            try {
                val count = repository.confirmDeleted(request.items.map { it.contentHash })
                reportEdit(if (count == 1) "Deleted 1 item." else "Deleted $count items.", changed = count > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't record the delete: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Shows [summary], then flushes the edit to the NAS now if it can be reached (otherwise it stays queued). */
    private suspend fun reportEdit(summary: String, changed: Boolean) {
        message.value = summary
        if (!changed) return
        message.value = when (val state = sync.sync(automatic = false)) {
            SyncState.Offline -> "$summary It will sync when your NAS is reachable."
            is SyncState.Paused -> "$summary Sync paused; it will continue on Wi-Fi."
            is SyncState.Error -> "$summary Sync problem: ${state.message}"
            is SyncState.NasFull -> "$summary ${nasFullText(state)}"
            else -> summary
        }
    }

    private fun deleteSummary(o: DeleteOutcome): String = buildString {
        if (o.deleted > 0) append(if (o.deleted == 1) "Deleted 1 item." else "Deleted ${o.deleted} items.")
        if (o.needsApproval.isNotEmpty()) append(" Waiting for your approval to delete ${o.needsApproval.size}.")
        if (o.failed.isNotEmpty()) append(" ${o.failed.size} couldn't be deleted: ${o.failed.first()}")
    }.trim().ifEmpty { "Nothing to delete." }

    private fun moveSummary(o: MoveOutcome): String = buildString {
        if (o.moved > 0) append(if (o.moved == 1) "Moved 1 item." else "Moved ${o.moved} items.")
        if (o.renamed > 0) append(" ${o.renamed} renamed because the folder already had that name.")
        if (o.alreadyThere > 0 && o.moved == 0 && o.failed.isEmpty()) append("Already in that folder.")
        if (o.failed.isNotEmpty()) {
            append(" ${o.failed.size} couldn't be moved: ${o.failed.first()}")
            append(" (Moving files other apps created needs All files access in Menu.)")
        }
    }.trim().ifEmpty { "Nothing to move." }

    /** The album "Move to" goes to, remembered between runs. */
    val currentAlbum: StateFlow<String?> = viewPrefs.currentAlbum.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val moveNoticeFlow = MutableStateFlow<MoveNotice?>(null)

    /** What the last move into an album did, with Undo. */
    val moveNotice: StateFlow<MoveNotice?> = moveNoticeFlow

    private val syncQuestionFlow = MutableStateFlow<SyncQuestion?>(null)

    /** Asked before a move that would stop syncing the items. */
    val syncQuestion: StateFlow<SyncQuestion?> = syncQuestionFlow

    /** Moves the items into the album [path] and makes it the current one. */
    fun moveToAlbum(hashes: Set<String>, path: String) {
        if (hashes.isEmpty()) return
        editing {
            if (albumEditor.leavesSync(path, hashes)) {
                syncQuestionFlow.value = SyncQuestion(hashes, path)
            } else {
                moveInto(hashes, path, syncAlbum = false)
            }
        }
    }

    fun answerSyncQuestion(syncAlbum: Boolean) {
        val question = syncQuestionFlow.value ?: return
        syncQuestionFlow.value = null
        editing { moveInto(question.hashes, question.path, syncAlbum) }
    }

    fun cancelSyncQuestion() {
        syncQuestionFlow.value = null
    }

    private suspend fun moveInto(hashes: Set<String>, path: String, syncAlbum: Boolean) {
        exitSelection()
        val previous = currentAlbum.value
        val move = albumEditor.moveInto(path, hashes, syncAlbum)
        val outcome = move.outcome
        // Choosing an album makes it current even if everything was already in it.
        if (outcome.failed.isEmpty() || outcome.moved > 0) viewPrefs.setCurrentAlbum(path)
        val name = folderNameOf(path)
        val text = buildString {
            if (outcome.moved > 0) append("Moved ${outcome.moved} to \"$name\".")
            if (outcome.renamed > 0) append(" ${outcome.renamed} renamed because that name was taken.")
            if (outcome.moved == 0 && outcome.failed.isEmpty()) append("Already in \"$name\".")
            if (outcome.failed.isNotEmpty()) {
                append(" ${outcome.failed.size} couldn't be moved: ${outcome.failed.first()}")
                append(" (Moving files other apps created needs All files access in Menu.)")
            }
        }.trim()
        moveNoticeFlow.value = MoveNotice(text, move.takeIf { outcome.moved > 0 }, previous)
        if (outcome.moved > 0) flushEdit()
    }

    fun undoMove() {
        val notice = moveNoticeFlow.value ?: return
        val move = notice.move ?: return
        moveNoticeFlow.value = null
        editing {
            val outcome = albumEditor.undo(move)
            viewPrefs.setCurrentAlbum(notice.previousAlbum)
            moveNoticeFlow.value = MoveNotice(
                if (outcome.failed.isEmpty()) "Move undone." else "Couldn't undo all of it: ${outcome.failed.first()}",
            )
            if (outcome.moved > 0) flushEdit()
        }
    }

    fun dismissMoveNotice() {
        moveNoticeFlow.value = null
    }

    /** A deleted album is no longer the current one. */
    fun forgetAlbum(path: String) {
        if (currentAlbum.value?.startsWith(path) == true) viewModelScope.launch { viewPrefs.setCurrentAlbum(null) }
    }

    /** Sends an edit to the NAS now; only trouble is worth a message. */
    private suspend fun flushEdit() {
        when (val state = sync.sync(automatic = false)) {
            is SyncState.Error -> message.value = "Sync problem: ${state.message}"
            is SyncState.NasFull -> message.value = nasFullText(state)
            else -> Unit
        }
    }

    /** Renames or moves an album with everything under it. */
    fun moveAlbum(from: String, to: String) = editing {
        val outcome = albumEditor.move(from, to)
        val current = currentAlbum.value
        if (outcome.moved > 0 && current != null && current.startsWith(from)) {
            viewPrefs.setCurrentAlbum(to + current.removePrefix(from))
        }
        reportEdit(moveSummary(outcome), changed = outcome.moved > 0)
    }

    private fun editing(edit: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                edit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't move: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Re-reads the device only (used for device-change notifications and when access changes). */
    fun refresh() {
        if (refreshing.value) return
        if (mediaAccess.value == MediaAccess.DENIED) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                message.value = summarize(repository.refresh(fullAccess = mediaAccess.value == MediaAccess.FULL))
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

    private fun nasFullText(state: SyncState.NasFull) =
        "Your NAS is full. ${state.remaining} photo(s) are not backed up yet. Free up space on the NAS, then pull to refresh."

    /** Text for the Check NAS result; null when there is nothing worth saying. */
    private fun syncMessage(state: SyncState): String? = when (state) {
        SyncState.NoFoldersSelected -> "Choose which folders to sync in Menu > Folders to sync."
        is SyncState.Paused ->
            "Sync paused after ${state.done} of ${state.total}. It will continue when your phone is on Wi-Fi."
        SyncState.Offline -> "Your NAS isn't reachable right now. Changes will sync when you're back on your home network."
        is SyncState.Error -> "Sync problem: ${state.message}"
        is SyncState.NasFull -> nasFullText(state)
        is SyncState.Stopped -> "Sync stopped. Tap Resume on the Pictures tab to carry on."
        is SyncState.Completed ->
            state.summary.problems.firstOrNull()?.let { "${state.summary.problems.size} item(s) were skipped. First: $it" }
        else -> null
    }

    private fun summarize(result: ScanResult): String? = when {
        result.partialAccess -> null // the limited-access banner already explains this
        result.errors.isNotEmpty() ->
            "${result.errors.size} file(s) couldn't be read and were skipped. First: ${result.errors.first()}"
        result.deletionsSkipped -> "The device reported no media, so existing items were kept."
        else -> null
    }

    class Factory(
        private val repository: GalleryRepository,
        private val sync: SyncController,
        private val viewPrefs: ViewPrefsStore,
        private val albumEditor: AlbumEditor,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = GalleryViewModel(repository, sync, viewPrefs, albumEditor) as T
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 1_500L
    }
}
