package com.localgallery.sync

import java.io.IOException
import java.io.File
import com.localgallery.data.GalleryRepository
import com.localgallery.data.MoveKey
import com.localgallery.data.MoveSide
import com.localgallery.data.MoveTargets
import com.localgallery.data.local.DeleteResult
import com.localgallery.data.local.MediaDao
import com.localgallery.data.local.MediaEntity
import com.localgallery.data.local.MediaStoreSource
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.remote.ManifestCodec
import com.localgallery.data.remote.ManifestDto
import com.localgallery.data.remote.ManifestItem
import com.localgallery.data.remote.NasClient
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.NasResult
import com.localgallery.data.remote.NasUpload
import com.localgallery.data.remote.userMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The folders that hold files in the NAS index, for "Folders to sync". */
sealed interface NasFolderListing {
    /** [counts] maps a folder (`DCIM/Camera/`) to the number of files directly in it. */
    data class Folders(val counts: Map<String, Int>) : NasFolderListing
    data object Offline : NasFolderListing
    data class Failed(val message: String) : NasFolderListing
}

/** A NAS call inside a sync step failed; carries the typed reason so the loop can decide what it means. */
private class NasStepFailure(val error: NasError) : Exception(error.userMessage())

/**
 * The two-way delta sync (CLAUDE.md "Sync Algorithm Rules"): reachability, local scan, fetch the NAS manifest,
 * reconcile each content hash, apply the delete and move limits, execute, commit the manifest.
 *
 * Decisions live in [Reconciler] and [DeleteFuse] (pure, unit tested). This class only runs them against the
 * [NasClient], [MediaStoreSource] and Room, and persists the result of every step as it goes, so a sync that is
 * interrupted (app killed, Wi-Fi lost) simply resumes on the next run.
 */
class SyncEngine(
    private val dao: MediaDao,
    private val repository: GalleryRepository,
    private val mediaStore: MediaStoreSource,
    private val hasher: Hasher = Hasher(),
    private val log: SyncLog = SyncLog(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val conflicts: ConflictStore = ConflictStore(),
) {
    /** Only one sync at a time, whether it was started by the UI or by WorkManager. */
    private val runLock = Mutex()

    suspend fun run(nas: NasClient, options: SyncOptions = SyncOptions(), onProgress: (SyncState) -> Unit = {}): SyncOutcome =
        runLock.withLock { execute(nas, options, onProgress) }

    /** The user agreed to these moves in the preview. */
    fun approveMoves(keys: Collection<MoveKey>) = repository.moveApprovals.add(keys)

    /**
     * Folders with live files in the NAS index, whatever is selected for sync. Read-only. A missing index is an
     * empty NAS. Files copied to the NAS by hand are not in the index, so sync could not download them anyway.
     */
    suspend fun listFolders(nas: NasClient): NasFolderListing {
        when (val reach = nas.checkConnection()) {
            is NasResult.Failure ->
                return if (reach.error.isConnectivity()) NasFolderListing.Offline else NasFolderListing.Failed(reach.error.userMessage())
            is NasResult.Success -> Unit
        }
        val manifest = when (val fetched = fetchManifest(nas)) {
            is Fetched.Ok -> fetched.manifest
            is Fetched.Fail -> return when (val outcome = fetched.outcome) {
                SyncOutcome.Offline -> NasFolderListing.Offline
                else -> NasFolderListing.Failed((outcome as? SyncOutcome.Failed)?.message ?: "Could not read the NAS index.")
            }
        }
        val counts = manifest.items.values
            .filter { !it.isDeleted }
            .groupingBy { SyncScope.normalize(it.relativePath) }
            .eachCount()
        return NasFolderListing.Folders(counts.filterKeys { it.isNotEmpty() })
    }

    /**
     * Deleted items the NAS index knows, inside [scope], newest deletion first. Read-only. Needs the NAS because
     * the trash lives there; items deleted from folders that were never synced are not in it.
     */
    suspend fun listDeleted(nas: NasClient, scope: SyncScope): DeletedListing {
        when (val reach = nas.checkConnection()) {
            is NasResult.Failure ->
                return if (reach.error.isConnectivity()) DeletedListing.Offline else DeletedListing.Failed(reach.error.userMessage())
            is NasResult.Success -> Unit
        }
        val manifest = when (val fetched = fetchManifest(nas)) {
            is Fetched.Ok -> fetched.manifest
            is Fetched.Fail -> return DeletedListing.Failed((fetched.outcome as? SyncOutcome.Failed)?.message ?: "Could not read the NAS index.")
        }
        val items = manifest.items
            .filter { (_, item) -> item.isDeleted && scope.contains(item.relativePath) }
            .map { (hash, item) ->
                DeletedItem(hash, item.displayName, item.relativePath, item.mimeType, item.sizeBytes, item.updatedAtMillis)
            }
            .sortedWith(compareByDescending<DeletedItem> { it.deletedAtMillis }.thenBy { it.displayName })
        return DeletedListing.Items(items)
    }

    /**
     * Brings deleted items back: each file is moved out of `.trash/` to where it was (a WebDAV MOVE, no bytes) and
     * its index entry is marked live again, newer than the delete, so the next sync downloads it to every device.
     * If another file now has the original name the restored one gets a numeric suffix; nothing is overwritten.
     */
    suspend fun restore(nas: NasClient, hashes: Collection<String>): RestoreResult = runLock.withLock {
        when (val reach = nas.checkConnection()) {
            is NasResult.Failure ->
                return@withLock if (reach.error.isConnectivity()) RestoreResult(offline = true) else RestoreResult(error = reach.error.userMessage())
            is NasResult.Success -> Unit
        }
        val manifest = when (val fetched = fetchManifest(nas)) {
            is Fetched.Ok -> fetched.manifest
            is Fetched.Fail -> return@withLock RestoreResult(error = (fetched.outcome as? SyncOutcome.Failed)?.message ?: "Could not read the NAS index.")
        }
        val run = Run(nas, manifest)
        // Names in use per folder, so a restored file never takes the name of one that is live now.
        val taken = HashMap<String, MutableSet<String>>()
        for (item in manifest.items.values) if (!item.isDeleted) taken.getOrPut(item.relativePath) { HashSet() } += item.displayName

        var restored = 0
        var renamed = 0
        var offline = false
        val notInTrash = ArrayList<String>()
        val failed = ArrayList<String>()
        loop@ for (hash in hashes.distinct()) {
            val item = manifest.items[hash]
            if (item == null) {
                failed += "An item is no longer in the NAS index."
                continue
            }
            if (!item.isDeleted) continue // already back (restored on another device meanwhile)
            val trashPath = when (val found = findInTrash(nas, item)) {
                is TrashLookup.Found -> found.path
                TrashLookup.Missing -> {
                    notInTrash += item.displayName
                    continue@loop
                }
                is TrashLookup.Error -> {
                    if (found.error.isConnectivity()) {
                        offline = true
                        break@loop
                    }
                    failed += "${item.displayName}: ${found.error.userMessage()}"
                    continue@loop
                }
            }
            val names = taken.getOrPut(item.relativePath) { HashSet() }
            var name = MoveTargets.uniqueName(item.displayName, names)
            var attempts = 0
            while (true) {
                when (val moved = nas.moveFile(trashPath, item.relativePath + name)) {
                    is NasResult.Success -> {
                        names += name
                        run.recordRestore(hash, item.copy(displayName = name, isDeleted = false, updatedAtMillis = clock()))
                        restored++
                        if (name != item.displayName) renamed++
                        log.info("Restored from NAS trash: ${item.remotePath}" + if (name != item.displayName) " as $name" else "")
                        break
                    }
                    is NasResult.Failure -> {
                        val error = moved.error
                        if (error is NasError.Other && error.httpCode == 412 && ++attempts < MAX_NAME_TRIES) {
                            // A file the index does not know already uses that name: try the next suffix.
                            names += name
                            name = MoveTargets.uniqueName(item.displayName, names)
                            continue
                        }
                        if (error.isConnectivity()) {
                            offline = true
                            break@loop
                        }
                        failed += "${item.displayName}: ${error.userMessage()}"
                        break
                    }
                }
            }
        }
        run.commit()?.let { failed += it }
        RestoreResult(restored, renamed, notInTrash, failed, offline)
    }

    /** Both sides of [conflict] as they are now. Read-only apart from re-reading this device. */
    suspend fun inspectConflict(nas: NasClient, conflict: NameConflict, fullAccess: Boolean = true): ConflictLookup =
        runLock.withLock {
            when (val state = readConflict(nas, conflict, fullAccess)) {
                is ConflictState.Fail -> ConflictLookup.Failed(state.message)
                is ConflictState.Ok -> {
                    // Settled elsewhere (another device, or by hand): drop it from the list.
                    if (!state.sides.isOpen) conflicts.remove(conflict)
                    ConflictLookup.Found(state.sides)
                }
            }
        }

    /** Copies the NAS file of a conflict into [into], so it can be looked at. */
    suspend fun fetchConflictCopy(nas: NasClient, path: String, into: File): String? = withContext(ioDispatcher) {
        into.parentFile?.mkdirs()
        val result = into.outputStream().use { nas.getFile(path, it) }
        if (result is NasResult.Failure) {
            into.delete()
            result.error.userMessage()
        } else {
            null
        }
    }

    /**
     * Settles a name conflict the way the user chose. [seen] is what they were shown; if either side has changed
     * since, nothing is done. Nothing on the NAS is overwritten or hard-deleted.
     */
    suspend fun resolveConflict(
        nas: NasClient,
        conflict: NameConflict,
        choice: ConflictChoice,
        seen: ConflictSides,
        fullAccess: Boolean = true,
    ): ResolveResult = runLock.withLock {
        val state = when (val read = readConflict(nas, conflict, fullAccess)) {
            is ConflictState.Fail -> return@withLock ResolveResult(false, read.message)
            is ConflictState.Ok -> read
        }
        val sides = state.sides
        val changed = ResolveResult(false, "The files changed while you were looking. Open the conflict again.")
        if (!sides.isOpen || sides.local?.contentHash != seen.local?.contentHash || sides.nasPath != seen.nasPath ||
            sides.nasHash != seen.nasHash || sides.nasSize != seen.nasSize
        ) {
            return@withLock changed
        }
        val local = sides.local
        if (local != null) {
            val current = try {
                withContext(ioDispatcher) {
                    mediaStore.openForHashing(checkNotNull(local.mediaStoreId), local.isVideo).use { hasher.fastHash(it) }
                }
            } catch (e: IOException) {
                null
            }
            if (current != local.contentHash) return@withLock changed
        }
        // Once started, a choice is carried through or undone, even if the screen is closed.
        val result = withContext(NonCancellable) {
            when (choice) {
                ConflictChoice.KEEP_BOTH -> keepBoth(state)
                ConflictChoice.KEEP_DEVICE -> keepDevice(nas, state)
                ConflictChoice.KEEP_NAS -> keepNas(nas, state)
            }
        }
        if (result.done) {
            conflicts.remove(conflict)
            log.info("Name conflict settled for ${conflict.path}: ${result.message}")
        } else {
            log.warn("Name conflict not settled for ${conflict.path}: ${result.message}")
        }
        result
    }

    private sealed interface ConflictState {
        class Ok(val sides: ConflictSides, val manifest: ManifestDto, val rows: List<MediaEntity>, val folderNames: List<String>) :
            ConflictState

        class Fail(val message: String) : ConflictState
    }

    private suspend fun readConflict(nas: NasClient, conflict: NameConflict, fullAccess: Boolean): ConflictState {
        (nas.checkConnection() as? NasResult.Failure)?.let { return ConflictState.Fail(it.error.userMessage()) }
        try {
            repository.refresh(fullAccess)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ConflictState.Fail("Could not read this device's photos: ${e.message ?: e.javaClass.simpleName}")
        }
        val manifest = when (val fetched = fetchManifest(nas)) {
            is Fetched.Ok -> fetched.manifest
            is Fetched.Fail -> return ConflictState.Fail(
                (fetched.outcome as? SyncOutcome.Failed)?.message ?: "Your NAS isn't reachable right now.",
            )
        }
        val entries = when (val listed = nas.listFiles(conflict.relativePath)) {
            is NasResult.Success -> listed.value.filter { !it.isDirectory }
            is NasResult.Failure ->
                if (listed.error is NasError.NotFound) emptyList() else return ConflictState.Fail(listed.error.userMessage())
        }
        val rows = dao.getAll()
        val local = rows.firstOrNull {
            it.mediaStoreId != null && !it.syncState.isDeleted && it.relativePath.equals(conflict.relativePath, true) &&
                it.displayName.equals(conflict.displayName, true)
        }
        val indexed = manifest.items.entries.filter { (_, item) -> !item.isDeleted && item.remotePath.lowercase() == conflict.key }
        // Prefer an index entry that is not this device's own file.
        val entry = indexed.firstOrNull { it.key != local?.contentHash } ?: indexed.firstOrNull()
        val file = entries.firstOrNull { it.name == (entry?.value?.displayName ?: conflict.displayName) }
            ?: entries.firstOrNull { it.name.equals(conflict.displayName, ignoreCase = true) }
        val sides = ConflictSides(
            local = local,
            nasHash = entry?.key,
            nasItem = entry?.value,
            nasPath = file?.let { conflict.relativePath + it.name },
            nasSize = file?.sizeBytes ?: 0,
        )
        return ConflictState.Ok(sides, manifest, rows, entries.map { it.name })
    }

    /** Renames this device's file. Nothing is removed; the next sync uploads it and downloads the NAS one. */
    private suspend fun keepBoth(state: ConflictState.Ok): ResolveResult {
        val local = state.sides.local
            ?: return ResolveResult(false, "The app can't see a file of that name on this device, so it can't rename it.")
        val taken = java.util.TreeSet(String.CASE_INSENSITIVE_ORDER)
        taken += state.folderNames
        taken += state.rows.filter { !it.syncState.isDeleted && it.relativePath.equals(local.relativePath, true) }.map { it.displayName }
        taken += state.manifest.items.values
            .filter { !it.isDeleted && it.relativePath.equals(local.relativePath, true) }
            .map { it.displayName }
        val name = MoveTargets.uniqueName(local.displayName, taken)
        try {
            mediaStore.move(checkNotNull(local.mediaStoreId), local.isVideo, local.relativePath, name)
        } catch (e: SecurityException) {
            return ResolveResult(false, "Android didn't allow the rename. Allow All files access in Menu, then try again.")
        } catch (e: Exception) {
            return ResolveResult(false, "Couldn't rename it: ${e.message ?: e.javaClass.simpleName}")
        }
        val syncState = if (local.syncState == MediaSyncState.SYNCED) MediaSyncState.PENDING_MOVE else local.syncState
        dao.upsertAll(listOf(local.copy(displayName = name, syncState = syncState, updatedAtMillis = clock())))
        repository.moveApprovals.add(listOf(MoveKey(local.contentHash, MoveSide.NAS, local.relativePath + name)))
        return ResolveResult(true, "Kept both. This device's file is now $name.")
    }

    /** Puts the NAS file in the NAS trash, so this device's file can be uploaded. */
    private suspend fun keepDevice(nas: NasClient, state: ConflictState.Ok): ResolveResult {
        val sides = state.sides
        if (sides.local == null) return ResolveResult(false, "The app can't see a file of that name on this device.")
        val path = checkNotNull(sides.nasPath)
        val hash = sides.nasHash
        val item = sides.nasItem
        if (hash != null && state.rows.any { it.contentHash == hash && it.mediaStoreId != null && !it.syncState.isDeleted }) {
            return ResolveResult(false, "The NAS file is also on this device under another name. Use Keep both.")
        }
        if (hash == null || item == null) {
            (nas.trashFile(path) as? NasResult.Failure)?.let { return ResolveResult(false, it.error.userMessage()) }
            return ResolveResult(true, "The NAS file is in the NAS trash; this device's file will be uploaded.")
        }
        // Index first: if the move then fails, the file is still in place and the entry is put back.
        val run = Run(nas, state.manifest)
        val deletedAt = maxOf(clock(), item.updatedAtMillis + 1)
        run.recordRestore(hash, item.copy(isDeleted = true, updatedAtMillis = deletedAt))
        run.commit()?.let { return ResolveResult(false, it) }
        val moved = nas.trashFile(path)
        if (moved is NasResult.Failure) {
            run.recordRestore(hash, item.copy(updatedAtMillis = deletedAt + 1))
            val undone = run.commit()
            return ResolveResult(false, moved.error.userMessage() + (undone?.let { " The NAS index could not be put back: $it" } ?: ""))
        }
        return ResolveResult(true, "The NAS file is in Recently deleted; this device's file will be uploaded.")
    }

    /** Saves this device's file in the NAS trash, then removes it, so the NAS one can be downloaded. */
    private suspend fun keepNas(nas: NasClient, state: ConflictState.Ok): ResolveResult {
        val sides = state.sides
        val local = sides.local
        if (local == null || !sides.canKeepNas) return ResolveResult(false, "There is no indexed NAS file to replace it with.")
        if (state.manifest.items[local.contentHash]?.isDeleted == false) {
            return ResolveResult(false, "This device's file is also on the NAS under another name. Use Keep both.")
        }
        val id = checkNotNull(local.mediaStoreId)
        val upload = NasUpload(local.sizeBytes, local.mimeType) { mediaStore.openForUpload(id, local.isVideo) }
        val folder = ".trash/" + local.relativePath
        var name = local.displayName
        var attempts = 0
        while (true) {
            val put = nas.putFile(folder + name, upload) as? NasResult.Failure ?: break
            val error = put.error
            if (error is NasError.Other && error.httpCode == 412 && ++attempts < MAX_NAME_TRIES) {
                val dot = local.displayName.lastIndexOf('.').takeIf { it > 0 } ?: local.displayName.length
                name = local.displayName.substring(0, dot) + " (conflict ${clock() + attempts})" + local.displayName.substring(dot)
                continue
            }
            return ResolveResult(false, "Couldn't save a copy on the NAS, so nothing was removed. ${error.userMessage()}")
        }
        val saved = (nas.listFiles(folder) as? NasResult.Success)?.value?.firstOrNull { it.name == name }
        if (saved?.sizeBytes != local.sizeBytes) {
            return ResolveResult(false, "The copy saved on the NAS is incomplete, so nothing was removed.")
        }
        return when (val removed = mediaStore.delete(id, local.isVideo)) {
            DeleteResult.Deleted, DeleteResult.AlreadyGone -> {
                dao.upsertAll(
                    listOf(local.copy(syncState = MediaSyncState.DELETED_TOMBSTONE, mediaStoreId = null, deletedAtMillis = clock())),
                )
                ResolveResult(true, "Removed from this device (a copy is at $folder$name on the NAS); the NAS file will be downloaded.")
            }
            DeleteResult.NeedsUserConfirmation ->
                ResolveResult(false, "Nothing was removed. Allow All files access in Menu, then try again.")
            is DeleteResult.Failed -> ResolveResult(false, "Nothing was removed: ${removed.message}")
        }
    }

    private sealed interface TrashLookup {
        data class Found(val path: String) : TrashLookup
        data object Missing : TrashLookup
        data class Error(val error: NasError) : TrashLookup
    }

    /**
     * Where the trashed copy of [item] is. Normally `.trash/{path}`, but when an older file with the same name was
     * already in the trash the NAS client keeps both by renaming the newer one (`name (trashed 123).jpg`). So list the
     * trash folder, keep names that fit and have the right size, and when several fit compare checksums.
     */
    private suspend fun findInTrash(nas: NasClient, item: ManifestItem): TrashLookup {
        val dir = ".trash/" + item.relativePath
        val entries = when (val listed = nas.listFiles(dir)) {
            is NasResult.Success -> listed.value
            is NasResult.Failure -> return if (listed.error is NasError.NotFound) TrashLookup.Missing else TrashLookup.Error(listed.error)
        }
        val dot = item.displayName.lastIndexOf('.')
        val stem = if (dot > 0) item.displayName.substring(0, dot) else item.displayName
        val ext = if (dot > 0) item.displayName.substring(dot) else ""
        val candidates = entries.filter { e ->
            !e.isDirectory && e.sizeBytes == item.sizeBytes &&
                (e.name == item.displayName || (e.name.startsWith("$stem (trashed ") && e.name.endsWith(")$ext")))
        }
        val chosen = when {
            candidates.isEmpty() -> null
            candidates.size == 1 || item.sha256 == null -> candidates.first()
            else -> candidates.firstOrNull { remoteSha256Of(nas, dir + it.name) == item.sha256 }
        }
        return chosen?.let { TrashLookup.Found(dir + it.name) } ?: TrashLookup.Missing
    }

    private suspend fun remoteSha256Of(nas: NasClient, path: String): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        return when (nas.getFile(path, DigestOutputStream(DiscardingOutputStream, digest))) {
            is NasResult.Success -> digest.digest().toHex()
            is NasResult.Failure -> null
        }
    }

    private suspend fun execute(nas: NasClient, options: SyncOptions, onProgress: (SyncState) -> Unit): SyncOutcome {
        onProgress(SyncState.Checking)
        when (val reach = nas.checkConnection()) {
            is NasResult.Failure -> {
                val error = reach.error
                if (error.isConnectivity()) {
                    log.info("NAS not reachable; keeping pending changes for later.")
                    return SyncOutcome.Offline
                }
                log.error("Cannot start sync: ${error.userMessage()}")
                return SyncOutcome.Failed(error.userMessage())
            }
            is NasResult.Success -> Unit
        }

        val scan = try {
            repository.refresh(options.fullAccess)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = "Could not read this device's photos: ${e.message ?: e.javaClass.simpleName}"
            log.error(message)
            return SyncOutcome.Failed(message)
        }
        scan.errors.forEach { log.warn("Skipped while scanning: $it") }

        val manifest = when (val fetched = fetchManifest(nas)) {
            is Fetched.Ok -> fetched.manifest
            is Fetched.Fail -> return fetched.outcome
        }

        // Read before the rows, so an approval added while this run plans is never mistaken for a stale one.
        val approvedBefore = repository.moveApprovals.all()
        val rows = dao.getAll()
        var planItems = manifest.items
        var check = CheckInfo()
        if (options.verifyNas) {
            when (val listed = listNas(nas, options.scope)) {
                is Listed.Fail -> return listed.outcome
                is Listed.Ok -> {
                    val verdict = compareWithNas(rows, manifest.items, listed.paths, options.scope)
                    // Forget index entries for files that are gone from the NAS but still on this phone: the plan then
                    // sees them as new and uploads them again, through the normal verified upload path.
                    // Items missing everywhere are left out too: there is nothing here to upload and nothing to download.
                    planItems = manifest.items - verdict.reupload - verdict.missingHashes
                    check = CheckInfo(verdict.missingEverywhere, verdict.unknown)
                    log.info(
                        "Check NAS: ${verdict.reupload.size} to re-upload, ${verdict.missingEverywhere.size} missing everywhere, " +
                            "${verdict.unknown} unknown files left alone.",
                    )
                }
            }
        }
        // Check NAS only ever adds files to the NAS: it never deletes or trashes anything, whatever else is pending.
        val allowDeletes = options.allowDeletes && !options.verifyNas
        val plan = Reconciler.plan(rows, planItems, allowDeletes, options.scope)
        val deletes = plan.filter { it.isDelete }
        // "10 % of the library" means the part being synced, not photos in folders the user left out.
        val libraryCount = maxOf(
            rows.count { it.mediaStoreId != null && !it.syncState.isDeleted && options.scope.contains(it.relativePath) },
            manifest.items.values.count { !it.isDeleted && options.scope.contains(it.relativePath) },
        )
        // Deletes the user chose and confirmed inside the app are already approved; the fuse guards everything else.
        val userChosen = deletes.filter { it is SyncAction.TrashRemote && it.row.userDeleted }.map { it.contentHash }
        val fuse = DeleteFuse.apply(deletes, libraryCount, options.approvedDeletes + userChosen)
        if (fuse.held.isNotEmpty()) {
            log.warn(
                "Safety fuse: ${fuse.held.size} deletes held back (limit: ${DeleteFuse.MAX_FILES} files or " +
                    "${(DeleteFuse.MAX_FRACTION * 100).toInt()}% of $libraryCount). Nothing was deleted.",
            )
        }
        // Approvals for moves that are no longer planned are finished with.
        repository.moveApprovals.remove(approvedBefore - plan.mapNotNull { it.moveKey }.toSet())
        val heldMoves = MoveFuse.held(plan, repository.moveApprovals.all())
        if (heldMoves.isNotEmpty()) {
            log.warn(
                "Move limit: ${heldMoves.size} moves held back (limit: ${MoveFuse.MAX_FILES} files). " +
                    "Nothing was moved; they are waiting for your OK.",
            )
        }
        val heldKeys = heldMoves.mapTo(HashSet()) { it.contentHash }
        val actions = plan.filter { !it.isDelete && it.contentHash !in heldKeys } + fuse.allowed
        log.info("Sync plan: ${actions.size} actions, ${fuse.held.size} deletes and ${heldMoves.size} moves held, library $libraryCount.")

        val run = Run(nas, manifest, check)
        try {
            return perform(nas, run, actions, fuse.held, heldMoves, onProgress)
        } catch (e: CancellationException) {
            // Stopped part-way: record what finished, so it is neither lost nor transferred again.
            withContext(NonCancellable) { run.commitQuietly() }
            throw e
        }
    }

    /** Why a run stopped before the end of its plan. The first reason wins. */
    private sealed interface Halt {
        data object ConnectionLost : Halt
        data object NasFull : Halt
        data class IndexNotSaved(val message: String) : Halt
    }

    /**
     * Runs the plan: everything except uploads and deletes one at a time, then uploads [PARALLEL_UPLOADS] at a time,
     * then deletes. Once something halts the run nothing new is started; uploads already running finish.
     */
    private suspend fun perform(
        nas: NasClient,
        run: Run,
        actions: List<SyncAction>,
        held: List<SyncAction>,
        heldMoves: List<SyncAction>,
        onProgress: (SyncState) -> Unit,
    ): SyncOutcome {
        val halt = AtomicReference<Halt?>(null)
        val lock = Any()
        var done = 0
        var uploadsHandled = 0
        val inProgress = InProgress()
        fun report(action: SyncAction) = synchronized(lock) {
            onProgress(SyncState.Syncing(done, actions.size, describe(action), inProgress.video))
        }

        suspend fun saveIndexIfDue() {
            if (run.saveDue()) run.commit()?.let { halt.compareAndSet(null, Halt.IndexNotSaved(it)) }
        }

        suspend fun step(action: SyncAction) {
            currentCoroutineContext().ensureActive()
            val video = isVideo(action)
            synchronized(lock) { inProgress.start(video) }
            report(action)
            try {
                run.apply(action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NasStepFailure) {
                if (e.error.isConnectivity()) {
                    halt.compareAndSet(null, Halt.ConnectionLost)
                    return
                }
                if (e.error is NasError.InsufficientStorage) {
                    halt.compareAndSet(null, Halt.NasFull)
                    return
                }
                run.problem("${nameOf(action)}: ${e.message}")
                if (connectionLost(nas)) {
                    halt.compareAndSet(null, Halt.ConnectionLost)
                    return
                }
            } catch (e: Exception) {
                run.problem("${nameOf(action)}: ${e.message ?: e.javaClass.simpleName}")
                if (connectionLost(nas)) {
                    halt.compareAndSet(null, Halt.ConnectionLost)
                    return
                }
            } finally {
                synchronized(lock) { inProgress.finish(video) }
            }
            synchronized(lock) {
                done++
                if (action is SyncAction.Upload) {
                    uploadsHandled++
                    report(action)
                }
            }
            saveIndexIfDue()
        }

        val uploads = actions.filterIsInstance<SyncAction.Upload>()
        val (deletes, others) = actions.filter { it !is SyncAction.Upload }.partition { it.isDelete }
        coroutineScope {
            // Saves on time even while a large file is still uploading.
            val timer = launch {
                while (true) {
                    delay(COMMIT_INTERVAL_MS)
                    saveIndexIfDue()
                }
            }
            for (action in others) {
                if (halt.get() != null) break
                step(action)
            }
            val queue = ConcurrentLinkedQueue<SyncAction>(uploads)
            coroutineScope {
                repeat(minOf(PARALLEL_UPLOADS, uploads.size)) {
                    launch {
                        while (halt.get() == null) step(queue.poll() ?: break)
                    }
                }
            }
            for (action in deletes) {
                if (halt.get() != null) break
                step(action)
            }
            timer.cancel()
        }

        val waiting = uploads.size - uploadsHandled
        if (halt.get() == null) conflicts.replace(run.clashes) else conflicts.add(run.clashes)
        return when (val reason = halt.get()) {
            Halt.ConnectionLost -> interrupted(run, done, actions.size)
            Halt.NasFull -> nasFull(run, done, actions.size, waiting)
            is Halt.IndexNotSaved -> commitFailed(run, reason.message, waiting)
            null -> {
                val failed = run.commit()
                if (failed != null) {
                    commitFailed(run, failed, waiting)
                } else {
                    log.info("Sync finished: ${run.summary().changes} changes, ${run.problems.size} problems.")
                    SyncOutcome.Completed(
                        run.summary(),
                        held.map { it.toPending() },
                        run.needsSystemDelete.toList(),
                        heldMoves.map { it.toPendingMove() },
                    )
                }
            }
        }
    }

    /** Stops uploading: the NAS is full, so every further upload would fail the same way. Keeps what finished. */
    private suspend fun nasFull(run: Run, done: Int, total: Int, remaining: Int): SyncOutcome {
        log.error("The NAS is out of storage space after $done of $total actions; $remaining uploads are waiting.")
        run.commitQuietly()
        return SyncOutcome.NasFull(run.summary().uploaded, remaining)
    }

    /** The index could not be written: say "NAS full" when that is why, otherwise report the failure as it is. */
    private fun commitFailed(run: Run, message: String, remaining: Int): SyncOutcome {
        if (!run.storageFull) return SyncOutcome.Failed(message)
        log.error("The NAS is out of storage space; the sync index could not be saved. $message")
        return SyncOutcome.NasFull(run.summary().uploaded, remaining)
    }

    /** Keeps what finished and reports the run as cut short, so it can be resumed rather than shown as a failure. */
    private suspend fun interrupted(run: Run, done: Int, total: Int): SyncOutcome {
        log.warn("Lost the NAS connection after $done of $total actions; progress is saved and the rest will resume.")
        run.commitQuietly()
        return SyncOutcome.Interrupted(done, total)
    }

    /**
     * After an unexplained step failure, ask the NAS whether it is still reachable. A phone that was locked often
     * fails with an odd error rather than a clean "unreachable"; if the NAS is gone, the run was interrupted.
     */
    private suspend fun connectionLost(nas: NasClient): Boolean =
        (nas.checkConnection() as? NasResult.Failure)?.error?.isConnectivity() == true

    /** After the user approved Android's own delete prompt for [hashes]: record them as deleted. */
    suspend fun recordLocalDeletes(hashes: Collection<String>) {
        val now = clock()
        val rows = hashes.mapNotNull { dao.get(it) }.map {
            it.copy(syncState = MediaSyncState.DELETED_TOMBSTONE, mediaStoreId = null, deletedAtMillis = it.deletedAtMillis ?: now)
        }
        if (rows.isNotEmpty()) dao.upsertAll(rows)
    }

    private data class RemoteContent(val sha256: String, val length: Long)

    private data class CheckInfo(val missingEverywhere: List<String> = emptyList(), val unknownOnNas: Int = 0)

    private data class Verdict(
        val reupload: Set<String>,
        val missingHashes: Set<String>,
        val missingEverywhere: List<String>,
        val unknown: Int,
    )

    private sealed interface Listed {
        data class Ok(val paths: Set<String>) : Listed
        data class Fail(val outcome: SyncOutcome) : Listed
    }

    /** Every file really on the NAS inside the synced folders. A folder that no longer exists is simply empty. */
    private suspend fun listNas(nas: NasClient, scope: SyncScope): Listed {
        val found = HashSet<String>()
        val seen = HashSet<String>()
        val queue = ArrayDeque(scope.roots())
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (!seen.add(dir)) continue
            when (val result = nas.listFiles(dir)) {
                is NasResult.Success -> for (entry in result.value) {
                    when {
                        !entry.isDirectory -> found += entry.path
                        !entry.name.startsWith(".") -> queue += entry.path // never walk .trash or .gallery_index
                    }
                }
                is NasResult.Failure -> when {
                    result.error is NasError.NotFound -> Unit
                    result.error.isConnectivity() -> return Listed.Fail(SyncOutcome.Offline)
                    else -> {
                        val message = "Could not list the NAS folder ${dir.ifEmpty { "(root)" }}: ${result.error.userMessage()}"
                        log.error(message)
                        return Listed.Fail(SyncOutcome.Failed(message))
                    }
                }
            }
        }
        return Listed.Ok(found)
    }

    private fun compareWithNas(
        rows: List<MediaEntity>,
        manifest: Map<String, ManifestItem>,
        onNas: Set<String>,
        scope: SyncScope,
    ): Verdict {
        val liveRows = rows.filter { it.mediaStoreId != null && !it.syncState.isDeleted }.associateBy { it.contentHash }
        val ghosts = manifest.filter { (_, item) -> !item.isDeleted && scope.contains(item.relativePath) && item.remotePath !in onNas }
        val reupload = ghosts.keys.filter { hash -> liveRows[hash]?.let { scope.contains(it.relativePath) } == true }.toSet()
        val missing = ghosts.filterKeys { it !in liveRows }
        val missingEverywhere = missing.values.map { it.remotePath }.sorted()
        val knownPaths = manifest.values.filter { !it.isDeleted }.map { it.remotePath }.toSet() +
            liveRows.values.map { it.relativePath + it.displayName }
        return Verdict(reupload, missing.keys, missingEverywhere, onNas.count { it !in knownPaths })
    }

    private sealed interface Fetched {
        data class Ok(val manifest: ManifestDto) : Fetched
        data class Fail(val outcome: SyncOutcome) : Fetched
    }

    /** A missing manifest is a new, empty NAS. An unreadable one stops the sync: guessing could overwrite it. */
    private suspend fun fetchManifest(nas: NasClient): Fetched {
        val buffer = ByteArrayOutputStream()
        return when (val result = nas.getFile(ManifestCodec.PATH, buffer)) {
            is NasResult.Success -> try {
                Fetched.Ok(ManifestCodec.decode(buffer.toByteArray()))
            } catch (e: SerializationException) {
                val message = "The NAS sync index is unreadable, so nothing was changed. (${e.message})"
                log.error(message)
                Fetched.Fail(SyncOutcome.Failed(message))
            } catch (e: IllegalArgumentException) {
                val message = "The NAS sync index is unreadable, so nothing was changed. (${e.message})"
                log.error(message)
                Fetched.Fail(SyncOutcome.Failed(message))
            }
            is NasResult.Failure -> when {
                result.error is NasError.NotFound -> Fetched.Ok(ManifestDto())
                result.error.isConnectivity() -> Fetched.Fail(SyncOutcome.Offline)
                else -> {
                    log.error("Could not read the NAS sync index: ${result.error.userMessage()}")
                    Fetched.Fail(SyncOutcome.Failed(result.error.userMessage()))
                }
            }
        }
    }

    /** State for one execution: the manifest changes still to be written, counters and problems. */
    private inner class Run(private val nas: NasClient, private var base: ManifestDto, private val check: CheckInfo = CheckInfo()) {
        private val changes = LinkedHashMap<String, ManifestItem>()
        val problems = ArrayList<String>()
        val clashes = ArrayList<NameConflict>()

        fun clash(relativePath: String, displayName: String) {
            synchronized(clashes) { clashes += NameConflict(relativePath, displayName) }
        }

        /** True once a write to the NAS was refused for lack of space. */
        var storageFull = false
            private set
        val needsSystemDelete = ArrayList<SystemDeleteItem>()
        private var uploaded = 0
        private var downloaded = 0
        private var movedOnNas = 0
        private var movedLocally = 0
        private var deletedLocally = 0
        private var trashedOnNas = 0

        private var lastSaveMillis = clock()

        /** One index write at a time. */
        private val saving = Mutex()

        /** Enough has finished, or waited long enough, that the index should be written. */
        fun saveDue(): Boolean = synchronized(changes) {
            changes.isNotEmpty() && (changes.size >= COMMIT_EVERY || clock() - lastSaveMillis >= COMMIT_INTERVAL_MS)
        }

        private fun record(hash: String, item: ManifestItem) = synchronized(changes) { changes[hash] = item }

        fun summary() = SyncSummary(
            uploaded, downloaded, movedOnNas, movedLocally, deletedLocally, trashedOnNas, problems.toList(),
            check.missingEverywhere, check.unknownOnNas,
        )

        /** Queues the index entry for a restored file; written by [commit]. */
        fun recordRestore(hash: String, item: ManifestItem) {
            record(hash, item)
        }

        fun problem(message: String) {
            synchronized(problems) { problems += message }
            log.warn(message)
        }

        /** Only transfers can be cut off by a stop. The short steps always finish what they started. */
        suspend fun apply(action: SyncAction) {
            if (action is SyncAction.Upload || action is SyncAction.Download) {
                dispatch(action)
            } else {
                withContext(NonCancellable) { dispatch(action) }
            }
        }

        private suspend fun dispatch(action: SyncAction) {
            when (action) {
                is SyncAction.Upload -> upload(action.row)
                is SyncAction.Download -> download(action.contentHash, action.item)
                is SyncAction.MarkSynced -> save(action.row.copy(syncState = MediaSyncState.SYNCED, updatedAtMillis = action.item.updatedAtMillis))
                is SyncAction.MoveRemote -> {
                    moveRemote(action.row, action.item)
                    repository.moveApprovals.remove(listOfNotNull(action.moveKey))
                }
                is SyncAction.MoveLocal -> {
                    moveLocal(action.row, action.item)
                    repository.moveApprovals.remove(listOfNotNull(action.moveKey))
                }
                is SyncAction.TrashRemote -> trashRemote(action.row, action.item)
                is SyncAction.DeleteLocal -> deleteLocal(action.row, action.item)
                is SyncAction.Tombstone -> save(action.row.toTombstone(action.row.deletedAtMillis ?: clock()))
            }
        }

        /** Hashes claimed by repaired records this run, so two identical stale files are not both uploaded. */
        private val repaired = HashSet<String>()

        private suspend fun upload(row: MediaEntity, mayRepair: Boolean = true) {
            val id = checkNotNull(row.mediaStoreId)
            // The file must still be the one we scanned, or its hash (its identity) would be wrong on the NAS.
            val (current, size) = fingerprint(id, row.isVideo)
            if (current != row.contentHash) {
                // A record the NAS has never seen can simply be read again; any other is left as it is.
                val neverOnNas = row.syncState == MediaSyncState.PENDING_UPLOAD && row.contentHash !in base.items
                if (mayRepair && neverOnNas && fingerprint(id, row.isVideo).first == current) {
                    repair(row, current, size)
                } else {
                    problem("${row.displayName} changed while syncing, so it was not backed up; it will be tried again next sync.")
                }
                return
            }
            val fullHash = withContext(ioDispatcher) { mediaStore.openForUpload(id, row.isVideo).use { hasher.fullHash(it) } }
            val path = row.relativePath + row.displayName
            val upload = NasUpload(row.sizeBytes, row.mimeType) { mediaStore.openForUpload(id, row.isVideo) }
            when (val put = nas.putFile(path, upload)) {
                is NasResult.Success -> Unit
                is NasResult.Failure -> {
                    val error = put.error
                    if (error is NasError.Other && error.httpCode == 412) {
                        // Already there: fine if it is this very file (an interrupted earlier sync), otherwise a clash.
                        val there = remoteContent(path)
                        if (there?.sha256 != fullHash) {
                            if (there == null || !isCutOffCopy(row, there)) {
                                problem("${row.displayName}: a different file with that name already exists in $path's folder on the NAS; skipped.")
                                clash(row.relativePath, row.displayName)
                                return
                            }
                            // An upload that was cut off left the start of this file behind. Keep it in the trash, then retry.
                            nas.trashFile(path).orThrow()
                            log.warn("Moved an incomplete upload to NAS .trash: $path")
                            nas.putFile(path, upload).orThrow()
                        }
                    } else {
                        throw NasStepFailure(error)
                    }
                }
            }
            record(row.contentHash, row.toManifestItem(row.updatedAtMillis, fullHash))
            save(row.copy(syncState = MediaSyncState.SYNCED))
            synchronized(changes) { uploaded++ }
            log.info("Uploaded $path")
        }

        private suspend fun fingerprint(id: Long, isVideo: Boolean): Pair<String, Long> = withContext(ioDispatcher) {
            mediaStore.openForHashing(id, isVideo).use { hasher.fastHash(it) to it.size }
        }

        /**
         * The record no longer describes the file, although its size and date gave the scan no reason to read it
         * again (for example it was first read with its location data hidden). Replace the record and upload. The old
         * one is kept as a tombstone the NAS never knew, so nothing is deleted anywhere.
         */
        private suspend fun repair(stale: MediaEntity, hash: String, size: Long) {
            val retired = stale.toTombstone(clock()).copy(syncState = MediaSyncState.DELETED_TOMBSTONE)
            // Content already known (another copy, or claimed just now): keep that record and only retire this one.
            val first = synchronized(repaired) { repaired.add(hash) }
            if (!first || dao.get(hash) != null) {
                save(retired)
                log.info("Re-read ${stale.displayName}: its record was out of date, and this content is already known.")
                return
            }
            val fresh = stale.copy(contentHash = hash, sizeBytes = size)
            withContext(NonCancellable) { dao.upsertAll(listOf(retired, fresh)) }
            log.info("Re-read ${stale.displayName}: its record was out of date.")
            // If the NAS index already lists this content, the next sync matches them up without uploading.
            if (base.items[hash]?.isDeleted != false) upload(fresh, mayRepair = false)
        }

        private suspend fun remoteContent(path: String): RemoteContent? {
            val digest = MessageDigest.getInstance("SHA-256")
            return when (val got = nas.getFile(path, DigestOutputStream(DiscardingOutputStream, digest))) {
                is NasResult.Success -> RemoteContent(digest.digest().toHex(), got.value)
                is NasResult.Failure -> null
            }
        }

        /** True when the NAS file is shorter than the local one and matches its beginning byte for byte. */
        private suspend fun isCutOffCopy(row: MediaEntity, there: RemoteContent): Boolean {
            if (there.length >= row.sizeBytes) return false
            val digest = MessageDigest.getInstance("SHA-256")
            withContext(ioDispatcher) {
                mediaStore.openForUpload(checkNotNull(row.mediaStoreId), row.isVideo).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var left = there.length
                    while (left > 0) {
                        val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        left -= read
                    }
                }
            }
            return digest.digest().toHex() == there.sha256
        }

        private suspend fun download(hash: String, item: ManifestItem) {
            val isVideo = item.mimeType.startsWith("video/")
            val digest = MessageDigest.getInstance("SHA-256")
            val created = try {
                mediaStore.createItem(item.relativePath, item.displayName, item.mimeType, isVideo, item.dateTakenMillis) { out ->
                    when (val got = nas.getFile(item.remotePath, DigestOutputStream(out, digest))) {
                        is NasResult.Success -> Unit
                        is NasResult.Failure -> throw NasStepFailure(got.error)
                    }
                }
            } catch (e: IllegalArgumentException) {
                problem("${item.displayName}: Android does not allow saving ${if (isVideo) "videos" else "photos"} in ${item.relativePath}; skipped.")
                return
            }

            suspend fun discard(reason: String) {
                mediaStore.delete(created.mediaStoreId, isVideo)
                problem("${item.displayName}: $reason")
            }
            if (created.displayName != item.displayName) {
                // Look only after removing our own copy, which may hold the name in another capitalisation.
                mediaStore.delete(created.mediaStoreId, isVideo)
                if (mediaStore.nameTaken(item.relativePath, item.displayName)) {
                    problem("${item.displayName}: a different file already has that name in ${item.relativePath}; skipped.")
                    clash(item.relativePath, item.displayName)
                } else {
                    problem(
                        "${item.displayName}: Android would not keep that name in ${item.relativePath} " +
                            "(it offered ${created.displayName}); skipped.",
                    )
                }
                return
            }
            if (item.sha256 != null && digest.digest().toHex() != item.sha256) {
                discard("the download did not match the NAS copy (checksum); discarded and will retry.")
                return
            }
            val stored = withContext(ioDispatcher) { mediaStore.openForHashing(created.mediaStoreId, isVideo).use { hasher.fastHash(it) } }
            if (stored != hash) {
                discard("the downloaded file did not match its identity; discarded and will retry.")
                return
            }
            save(
                MediaEntity(
                    contentHash = hash,
                    displayName = item.displayName,
                    relativePath = item.relativePath,
                    mimeType = created.mimeType,
                    sizeBytes = created.sizeBytes,
                    dateTakenMillis = item.dateTakenMillis,
                    lastModifiedMillis = created.lastModifiedMillis,
                    mediaStoreId = created.mediaStoreId,
                    syncState = MediaSyncState.SYNCED,
                    updatedAtMillis = item.updatedAtMillis,
                    durationMs = created.durationMs,
                ),
            )
            downloaded++
            log.info("Downloaded ${item.remotePath}")
        }

        private suspend fun moveRemote(row: MediaEntity, item: ManifestItem) {
            val to = row.relativePath + row.displayName
            nas.moveFile(item.remotePath, to).orThrow()
            record(row.contentHash, item.copy(relativePath = row.relativePath, displayName = row.displayName, updatedAtMillis = row.updatedAtMillis))
            save(row.copy(syncState = MediaSyncState.SYNCED))
            movedOnNas++
            log.info("Moved on NAS: ${item.remotePath} -> $to")
        }

        private suspend fun moveLocal(row: MediaEntity, item: ManifestItem) {
            mediaStore.move(checkNotNull(row.mediaStoreId), row.isVideo, item.relativePath, item.displayName)
            save(
                row.copy(
                    relativePath = item.relativePath,
                    displayName = item.displayName,
                    syncState = MediaSyncState.SYNCED,
                    updatedAtMillis = item.updatedAtMillis,
                ),
            )
            movedLocally++
            log.info("Moved locally: ${row.relativePath}${row.displayName} -> ${item.remotePath}")
        }

        private suspend fun trashRemote(row: MediaEntity, item: ManifestItem) {
            when (val result = nas.trashFile(item.remotePath)) {
                is NasResult.Success -> Unit
                is NasResult.Failure -> if (result.error !is NasError.NotFound) throw NasStepFailure(result.error)
            }
            val deletedAt = row.deletedAtMillis ?: clock()
            record(row.contentHash, item.copy(isDeleted = true, updatedAtMillis = deletedAt))
            save(row.toTombstone(deletedAt))
            trashedOnNas++
            log.info("Moved to NAS .trash: ${item.remotePath}")
        }

        private suspend fun deleteLocal(row: MediaEntity, item: ManifestItem) {
            val id = checkNotNull(row.mediaStoreId)
            // Never delete a file that is not the one the NAS says was deleted (the path may hold something new).
            val current = withContext(ioDispatcher) {
                try {
                    mediaStore.openForHashing(id, row.isVideo).use { hasher.fastHash(it) }
                } catch (e: java.io.IOException) {
                    null // already gone
                }
            }
            if (current != null && current != row.contentHash) {
                problem("${row.displayName}: the local file no longer matches what was deleted on the NAS; kept.")
                return
            }
            when (val result = mediaStore.delete(id, row.isVideo)) {
                DeleteResult.Deleted, DeleteResult.AlreadyGone -> {
                    save(row.toTombstone(item.updatedAtMillis))
                    deletedLocally++
                    log.info("Deleted locally: ${row.relativePath}${row.displayName}")
                }
                DeleteResult.NeedsUserConfirmation ->
                    needsSystemDelete += SystemDeleteItem(row.contentHash, id, row.isVideo, row.displayName)
                is DeleteResult.Failed -> problem("${row.displayName}: could not delete locally (${result.message}).")
            }
        }

        private suspend fun save(row: MediaEntity) = withContext(NonCancellable) { dao.upsertAll(listOf(row)) }

        private fun MediaEntity.toTombstone(deletedAt: Long) =
            copy(syncState = MediaSyncState.DELETED_TOMBSTONE, mediaStoreId = null, deletedAtMillis = deletedAt)

        private fun <T> NasResult<T>.orThrow(): T = when (this) {
            is NasResult.Success -> value
            is NasResult.Failure -> throw NasStepFailure(error)
        }

        /** Writes the pending manifest changes. Returns an error message, or null on success (or nothing to write). */
        suspend fun commit(): String? = withContext(NonCancellable) { saving.withLock { writeIndex() } }

        private suspend fun writeIndex(): String? {
            // Uploads can finish while the index is being written; those stay queued for the next write.
            val batch = synchronized(changes) { LinkedHashMap(changes) }
            if (batch.isEmpty()) return null
            repeat(2) { attempt ->
                // Re-read right before writing so a change another device just made is merged, not overwritten.
                val fresh = when (val fetched = fetchManifest(nas)) {
                    is Fetched.Ok -> fetched.manifest
                    is Fetched.Fail -> return (fetched.outcome as? SyncOutcome.Failed)?.message ?: "Could not reach the NAS to save the sync index."
                }
                val merged = LinkedHashMap(fresh.items)
                for ((hash, item) in batch) {
                    val current = merged[hash]
                    if (current == null || item.updatedAtMillis >= current.updatedAtMillis) merged[hash] = item
                }
                val next = ManifestDto(fresh.revision + 1, clock(), merged)
                val bytes = ManifestCodec.encode(next)
                nas.ensureDirectory(ManifestCodec.DIRECTORY)
                when (val put = nas.putFile(ManifestCodec.PATH, NasUpload(bytes.size.toLong(), "application/json") { ByteArrayInputStream(bytes) }, overwrite = true)) {
                    is NasResult.Failure -> {
                        if (put.error is NasError.InsufficientStorage) storageFull = true
                        return "Could not save the sync index to the NAS: ${put.error.userMessage()}"
                    }
                    is NasResult.Success -> Unit
                }
                // Confirm our write survived (another device may have written at the same moment).
                val check = (fetchManifest(nas) as? Fetched.Ok)?.manifest
                if (check != null && check.revision == next.revision) {
                    base = next
                    synchronized(changes) {
                        for ((hash, item) in batch) if (changes[hash] == item) changes.remove(hash)
                        lastSaveMillis = clock()
                    }
                    return null
                }
                log.warn("The NAS sync index changed while saving (attempt ${attempt + 1}); retrying.")
            }
            return "The NAS sync index kept changing while saving. Your files are safe; it will be retried next sync."
        }

        suspend fun commitQuietly() {
            commit()?.let { log.warn(it) }
        }
    }

    private fun NasError.isConnectivity() = this is NasError.Unreachable || this is NasError.Timeout

    private fun SyncAction.toPending(): PendingDelete = when (this) {
        is SyncAction.DeleteLocal -> PendingDelete(row.contentHash, row.displayName, row.relativePath, DeleteDirection.LOCAL)
        is SyncAction.TrashRemote -> PendingDelete(row.contentHash, row.displayName, row.relativePath, DeleteDirection.REMOTE)
        else -> error("Only deletes can be held back")
    }

    private fun SyncAction.toPendingMove(): PendingMove = when (this) {
        is SyncAction.MoveLocal -> PendingMove(
            contentHash, MoveSide.DEVICE, row.relativePath, row.displayName, item.relativePath, item.displayName,
        )
        is SyncAction.MoveRemote -> PendingMove(
            contentHash, MoveSide.NAS, item.relativePath, item.displayName, row.relativePath, row.displayName,
        )
        else -> error("Only moves can be held as moves")
    }

    private fun nameOf(action: SyncAction): String = when (action) {
        is SyncAction.Upload -> action.row.displayName
        is SyncAction.Download -> action.item.displayName
        is SyncAction.MarkSynced -> action.row.displayName
        is SyncAction.MoveRemote -> action.row.displayName
        is SyncAction.MoveLocal -> action.row.displayName
        is SyncAction.DeleteLocal -> action.row.displayName
        is SyncAction.TrashRemote -> action.row.displayName
        is SyncAction.Tombstone -> action.row.displayName
    }

    private fun isVideo(action: SyncAction): Boolean = when (action) {
        is SyncAction.Upload -> action.row.isVideo
        is SyncAction.Download -> action.item.mimeType.startsWith("video/")
        is SyncAction.MarkSynced -> action.row.isVideo
        is SyncAction.MoveRemote -> action.row.isVideo
        is SyncAction.MoveLocal -> action.row.isVideo
        is SyncAction.DeleteLocal -> action.row.isVideo
        is SyncAction.TrashRemote -> action.row.isVideo
        is SyncAction.Tombstone -> action.row.isVideo
    }

    private fun describe(action: SyncAction): String = when (action) {
        is SyncAction.Upload -> "Uploading ${nameOf(action)}"
        is SyncAction.Download -> "Downloading ${nameOf(action)}"
        is SyncAction.MoveRemote, is SyncAction.MoveLocal -> "Moving ${nameOf(action)}"
        is SyncAction.DeleteLocal, is SyncAction.TrashRemote, is SyncAction.Tombstone -> "Removing ${nameOf(action)}"
        is SyncAction.MarkSynced -> "Checking ${nameOf(action)}"
    }

    private object DiscardingOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val COMMIT_EVERY = 100
        const val COMMIT_INTERVAL_MS = 60_000L
        const val PARALLEL_UPLOADS = 3
        const val MAX_NAME_TRIES = 20
    }
}
