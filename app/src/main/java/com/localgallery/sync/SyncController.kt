package com.localgallery.sync

import java.io.File
import android.content.IntentSender
import com.localgallery.data.NasRepository
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.data.prefs.NasSettings
import com.localgallery.data.remote.NasClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Android's own "allow this app to delete these files?" prompt for deletes it could not do silently. */
class SystemDeleteRequest(val items: List<SystemDeleteItem>, val intentSender: IntentSender)

/**
 * What the app talks to for sync: starts runs (app open, pull-to-refresh, WorkManager), applies the first-sync
 * rule, and exposes [state] for the UI. One run at a time.
 */
class SyncController(
    private val scope: CoroutineScope,
    private val engine: SyncEngine,
    private val nasRepository: NasRepository,
    private val mediaStore: MediaStoreSource,
    private val log: SyncLog,
    private val clock: () -> Long = System::currentTimeMillis,
    /** True when the app can see the whole library (not just selected photos). */
    private val fullAccess: () -> Boolean,
    /** False when Android is blocking this app from the home network (Android 17 local-network permission). */
    private val localNetworkAllowed: () -> Boolean,
    /** Queues a background sync (WorkManager) so an interrupted run can finish while the app is closed. */
    private val scheduleBackgroundSync: () -> Unit = {},
    /** Keeps the app alive (foreground service + notification) while a sync runs, even with the screen locked. */
    private val keepAlive: () -> Unit = {},
    /** Drops the queued or running background sync, so a stopped sync does not come back by itself. */
    private val cancelBackgroundSync: () -> Unit = {},
) {
    private val mutableState = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = mutableState

    private val mutableSystemDelete = MutableStateFlow<SystemDeleteRequest?>(null)
    val systemDelete: StateFlow<SystemDeleteRequest?> = mutableSystemDelete

    private val mutableHeldMoves = MutableStateFlow<List<PendingMove>>(emptyList())

    /** Moves the last finished sync held back. Separate from [state], so held deletes can wait at the same time. */
    val heldMoves: StateFlow<List<PendingMove>> = mutableHeldMoves

    private val mutableMovePreview = MutableStateFlow(false)

    /** Whether the preview of [heldMoves] should be on screen. */
    val movePreview: StateFlow<Boolean> = mutableMovePreview

    /** What the last sync ended with (survives restarts), for the status pill. */
    val lastSync: Flow<LastSync> = nasRepository.lastSync

    /** The sync log, for the Sync log screen. */
    val logEntries: StateFlow<List<LogEntry>> = log.entries

    private val running = AtomicBoolean(false)

    /** True while a sync is in progress. */
    val isRunning: Boolean get() = running.get()

    /** Suspends until no sync is running (used by [SyncWorker] so it does the work instead of skipping it). */
    suspend fun awaitIdle() {
        while (running.get()) delay(IDLE_POLL_MS)
    }
    private var lastFinishedMillis = 0L

    /** The engine run that [stop] cancels. */
    @Volatile private var runJob: Job? = null
    @Volatile private var stopRequested = false

    /**
     * Stops the running sync. Finished work is kept, and no sync starts again until the user asks for one
     * (pull to refresh, Resume, Check NAS). Does nothing when no sync is running.
     */
    fun stop() {
        if (!running.get()) return
        stopRequested = true
        runJob?.cancel()
        cancelBackgroundSync()
    }

    /** The user asked to carry on after a stop. */
    fun resume() = requestSync(automatic = false, userRequested = true)

    /** Starts a sync in the background. [automatic] runs (app open) are skipped if one just finished. */
    fun requestSync(automatic: Boolean, approvedDeletes: Set<String> = emptySet(), userRequested: Boolean = false) {
        scope.launch { sync(automatic, approvedDeletes, userRequested = userRequested) }
    }

    /** What the "Recently deleted" screen shows (needs the NAS). */
    suspend fun loadDeleted(): DeletedListing {
        val ready = restoreTarget()
        if (ready.error != null) return DeletedListing.Failed(ready.error)
        return engine.listDeleted(checkNotNull(ready.nas), ready.scope)
    }

    /** The folders the NAS has files in, for "Folders to sync". Works before any folder is selected. */
    suspend fun loadNasFolders(): NasFolderListing {
        val ready = nasTarget()
        if (ready.error != null) return NasFolderListing.Failed(ready.error)
        return engine.listFolders(checkNotNull(ready.nas))
    }

    /** Restores deleted items from the NAS trash, then syncs so this phone downloads them straight away. */
    suspend fun restore(hashes: Collection<String>): RestoreResult {
        val ready = restoreTarget()
        if (ready.error != null) return RestoreResult(error = ready.error)
        val result = engine.restore(checkNotNull(ready.nas), hashes)
        if (result.restored > 0) sync(automatic = false)
        return result
    }

    /** Open name conflicts, for the list and the sync log. */
    val conflicts: StateFlow<List<NameConflict>> = engine.conflicts.conflicts

    suspend fun inspectConflict(conflict: NameConflict): ConflictLookup {
        if (isRunning) return ConflictLookup.Failed(BUSY)
        val ready = nasTarget()
        if (ready.error != null) return ConflictLookup.Failed(ready.error)
        return engine.inspectConflict(checkNotNull(ready.nas), conflict, fullAccess())
    }

    /** Fetches the NAS file for viewing; returns why it failed, or null. */
    suspend fun fetchConflictCopy(path: String, into: File): String? {
        val ready = nasTarget()
        if (ready.error != null) return ready.error
        return engine.fetchConflictCopy(checkNotNull(ready.nas), path, into)
    }

    /** Settles a conflict as the user chose, then syncs to finish the job. */
    suspend fun resolveConflict(conflict: NameConflict, choice: ConflictChoice, seen: ConflictSides): ResolveResult {
        if (isRunning) return ResolveResult(false, BUSY)
        val ready = nasTarget()
        if (ready.error != null) return ResolveResult(false, ready.error)
        val result = engine.resolveConflict(checkNotNull(ready.nas), conflict, choice, seen, fullAccess())
        if (result.done) requestSync(automatic = false)
        return result
    }

    private class RestoreTarget(val nas: NasClient? = null, val scope: SyncScope = SyncScope.of(emptyList()), val error: String? = null)

    /** A client for the configured NAS, or why it cannot be used. */
    private suspend fun nasTarget(): RestoreTarget {
        val settings = nasRepository.settings.first()
        hideSecrets(settings)
        if (!settings.isConfigured) return RestoreTarget(error = "Set up your NAS in Menu first.")
        if (!localNetworkAllowed()) {
            return RestoreTarget(error = "Allow local network access for this app in its settings so it can reach your NAS.")
        }
        val nas = nasRepository.client(settings) ?: return RestoreTarget(error = "Set up your NAS in Menu first.")
        return RestoreTarget(nas = nas)
    }

    private suspend fun restoreTarget(): RestoreTarget {
        val target = nasTarget()
        if (target.error != null) return target
        val folders = nasRepository.syncedFolders.first()
        if (folders.isEmpty()) return RestoreTarget(error = "Choose which folders to sync in Menu first.")
        return RestoreTarget(nas = target.nas, scope = SyncScope.of(folders))
    }

    /** The log must never contain the NAS address or credentials, whatever an error message happens to quote. */
    private fun hideSecrets(settings: NasSettings) {
        val host = try { java.net.URI(settings.baseUrl.trim()).host } catch (_: Exception) { null }
        log.setSecrets(listOfNotNull(settings.baseUrl, host, settings.username, settings.password))
    }

    /** "Check NAS": re-uploads files the NAS index lists but the NAS no longer has. Never deletes. */
    suspend fun checkNas(): SyncState = sync(automatic = false, verifyNas = true, userRequested = true)

    /**
     * Runs a sync and returns where it ended up. Returns the current state if one is already running.
     * After a [stop], only a [userRequested] sync runs.
     */
    suspend fun sync(
        automatic: Boolean = false,
        approvedDeletes: Set<String> = emptySet(),
        verifyNas: Boolean = false,
        userRequested: Boolean = false,
    ): SyncState {
        if (!running.compareAndSet(false, true)) return mutableState.value
        stopRequested = false
        try {
            if (userRequested) {
                nasRepository.setSyncStopped(false)
            } else if (nasRepository.lastSync.first().stopped) {
                return mutableState.value as? SyncState.Stopped ?: set(SyncState.Stopped())
            }
            if (automatic && clock() - lastFinishedMillis < AUTO_SYNC_MIN_GAP_MS) return mutableState.value
            val settings = nasRepository.settings.first()
            hideSecrets(settings)
            if (!settings.isConfigured) {
                mutableHeldMoves.value = emptyList()
                return set(SyncState.NotConfigured)
            }
            if (!localNetworkAllowed()) {
                log.warn("Local network access is not allowed for this app, so the NAS cannot be reached.")
                return set(SyncState.Error("Allow local network access for this app in its settings so it can reach your NAS."))
            }
            val folders = nasRepository.syncedFolders.first()
            if (folders.isEmpty()) {
                log.info("No folders are selected for sync, so nothing was synced.")
                mutableHeldMoves.value = emptyList()
                return set(SyncState.NoFoldersSelected)
            }
            val nas = nasRepository.client(settings) ?: return set(SyncState.NotConfigured)

            // Until one sync has finished against this NAS, only copy files; never delete anything.
            val options = SyncOptions(
                fullAccess = fullAccess(),
                // "Check NAS" only ever adds to the NAS; it never deletes anything on either side.
                allowDeletes = settings.lastSyncMillis != null && !verifyNas,
                approvedDeletes = approvedDeletes,
                scope = SyncScope.of(folders),
                verifyNas = verifyNas,
            )
            if (!options.allowDeletes) log.info("First sync with this NAS: copying only, no deletes.")
            mutableMovePreview.value = false
            mutableState.value = SyncState.Checking
            keepAlive()
            val outcome = try {
                coroutineScope {
                    val run = async { engine.run(nas, options) { mutableState.value = it } }
                    runJob = run
                    if (stopRequested) run.cancel()
                    run.await()
                }
            } catch (e: CancellationException) {
                if (stopRequested) {
                    val stopped = recordStop()
                    currentCoroutineContext().ensureActive() // the caller itself was cancelled too (the worker)
                    return stopped
                }
                mutableState.value = SyncState.Idle
                throw e
            } catch (e: Exception) {
                val message = "Sync failed unexpectedly: ${e.message ?: e.javaClass.simpleName}"
                log.error(message)
                SyncOutcome.Failed(message)
            }
            lastFinishedMillis = clock()
            return set(finish(outcome))
        } finally {
            runJob = null
            running.set(false)
        }
    }

    private suspend fun recordStop(): SyncState {
        val at = mutableState.value as? SyncState.Syncing
        val stopped = SyncState.Stopped(at?.done ?: 0, at?.total ?: 0)
        withContext(NonCancellable) { nasRepository.setSyncStopped(true) }
        val progress = if (at == null) "" else " after ${at.done} of ${at.total}"
        log.info("Sync stopped by you$progress. It will not restart until you pull to refresh or tap Resume.")
        lastFinishedMillis = clock()
        return set(stopped)
    }

    private suspend fun finish(outcome: SyncOutcome): SyncState = when (outcome) {
        SyncOutcome.Offline -> SyncState.Offline
        is SyncOutcome.Interrupted -> {
            // Hand the rest to WorkManager: it resumes on an unmetered (Wi-Fi) network.
            scheduleBackgroundSync()
            SyncState.Paused(outcome.done, outcome.total)
        }
        is SyncOutcome.Failed -> SyncState.Error(outcome.message)
        is SyncOutcome.NasFull -> {
            nasRepository.recordNasFull(outcome.remaining)
            SyncState.NasFull(outcome.uploaded, outcome.remaining)
        }
        is SyncOutcome.Completed -> {
            nasRepository.recordSync(clock(), outcome.summary.problems.size)
            if (outcome.needsSystemDelete.isNotEmpty()) offerSystemDelete(outcome.needsSystemDelete)
            mutableHeldMoves.value = outcome.heldMoves
            mutableMovePreview.value = outcome.heldMoves.isNotEmpty()
            if (outcome.heldDeletes.isNotEmpty()) {
                SyncState.AwaitingDeleteConfirmation(outcome.heldDeletes)
            } else {
                SyncState.Completed(outcome.summary, clock())
            }
        }
    }

    private fun offerSystemDelete(items: List<SystemDeleteItem>) {
        val sender = mediaStore.deleteRequest(items.map { it.mediaStoreId to it.isVideo })
        if (sender == null) {
            log.warn("${items.size} files need your approval to delete, but Android cannot ask for it.")
        } else {
            mutableSystemDelete.value = SystemDeleteRequest(items, sender)
        }
    }

    /** The user approved Android's delete prompt (or declined it). */
    fun onSystemDeleteResult(approved: Boolean) {
        val request = mutableSystemDelete.value ?: return
        mutableSystemDelete.value = null
        if (approved) {
            scope.launch { engine.recordLocalDeletes(request.items.map { it.contentHash }) }
        } else {
            log.info("Delete of ${request.items.size} files was declined; it will be offered again next sync.")
        }
    }

    /** The app left the foreground. If a sync is mid-way, let WorkManager finish it on an unmetered network. */
    fun onAppBackgrounded() {
        val current = mutableState.value
        if (current is SyncState.Checking || current is SyncState.Syncing) scheduleBackgroundSync()
    }

    /** The user confirmed the deletes the safety fuse held back. */
    fun confirmDeletes() {
        val awaiting = mutableState.value as? SyncState.AwaitingDeleteConfirmation ?: return
        log.info("User confirmed ${awaiting.items.size} held deletes.")
        requestSync(automatic = false, approvedDeletes = awaiting.items.map { it.contentHash }.toSet(), userRequested = true)
    }

    /** The user said no. Nothing is deleted; the same deletes are offered again on the next sync. */
    fun dismissDeleteConfirmation() {
        if (mutableState.value is SyncState.AwaitingDeleteConfirmation) {
            log.info("User declined the held deletes; nothing was deleted.")
            mutableState.value = SyncState.Idle
        }
    }

    /** The user agreed to the previewed moves. They are saved, so an interrupted run does not ask again. */
    fun confirmMoves() {
        val held = mutableHeldMoves.value
        if (held.isEmpty()) return
        engine.approveMoves(held.map { it.key })
        mutableHeldMoves.value = emptyList()
        mutableMovePreview.value = false
        log.info("User confirmed ${held.size} held moves.")
        requestSync(automatic = false, userRequested = true)
    }

    /** "Not now". Nothing is moved; the next sync asks again. */
    fun declineMoves() {
        if (!mutableMovePreview.value) return
        mutableMovePreview.value = false
        log.info("User declined the ${mutableHeldMoves.value.size} held moves for now; nothing was moved.")
    }

    /** Shows the preview again, from the status pill. */
    fun reviewMoves() {
        if (mutableHeldMoves.value.isNotEmpty()) mutableMovePreview.value = true
    }

    private fun set(state: SyncState): SyncState {
        mutableState.value = state
        return state
    }

    private companion object {
        private const val BUSY = "A sync is running. Try again when it finishes, or tap Stop."
        const val IDLE_POLL_MS = 500L
        const val AUTO_SYNC_MIN_GAP_MS = 60_000L
    }
}
