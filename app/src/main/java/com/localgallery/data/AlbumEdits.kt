package com.localgallery.data

import com.localgallery.sync.SyncScope
import kotlinx.coroutines.flow.first

/**
 * Pure rules for albums. An album is a folder (`Pictures/Trip/`), and renaming, moving or deleting it takes its
 * subfolders with it.
 */
object AlbumEdits {

    private val TOP_FOLDERS = listOf("DCIM/", "Pictures/", "Movies/")

    /** New albums are made here. */
    const val NEW_ALBUM_ROOT = "Pictures/"

    fun itemsUnder(library: List<MediaItem>, album: String): List<MediaItem> = library.filter { it.relativePath.startsWith(album) }

    /** Android's own top folders cannot be deleted as albums, or renamed or moved. */
    fun canDelete(album: String): Boolean = album.isNotEmpty() && album !in TOP_FOLDERS

    /** Only folders inside a top media folder can be given another path. */
    fun canRename(album: String): Boolean = canDelete(album) && MoveTargets.isAllowed(album, TOP_FOLDERS)

    /** `Pictures/Trips/Rome/` is in `Pictures/Trips/`. */
    fun parentOf(album: String): String = album.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /** [name] as a folder inside [parent], or null if it is not a usable single folder name. */
    fun child(parent: String, name: String): String? {
        val clean = MoveTargets.normalize(name) ?: return null
        return if (clean.trimEnd('/').contains('/')) null else parent + clean
    }

    /**
     * Why [from] cannot become [to], or null if it can. Albums are never merged: shared storage ignores case, so
     * names that differ only in case count as the same folder.
     */
    fun problem(library: List<MediaItem>, from: String?, to: String): String? {
        if (from != null) {
            if (from == to) return "It is already there."
            if (from.equals(to, ignoreCase = true)) return "Changing only capital letters isn't possible. Use another name first."
            if (to.startsWith(from, ignoreCase = true)) return "An album can't be moved inside itself."
            val roots = MoveTargets.allowedRoots(itemsUnder(library, from))
            if (!MoveTargets.isAllowed(to, roots)) return "Android only allows this album under ${roots.joinToString(" or ")}."
        }
        val taken = library.any { it.relativePath.startsWith(to, ignoreCase = true) }
        return if (taken) "There is already an album there with that name." else null
    }

    /**
     * Folders to sync after [from] became [to]: ticked folders follow the album, and an album synced through a
     * folder above it is ticked at its new place. [keepOld] keeps the old entries, for work still waiting there.
     */
    fun foldersAfterMove(selected: Set<String>, from: String, to: String, keepOld: Boolean): Set<String> {
        val all = selected.map(SyncScope::normalize).filter { it.isNotEmpty() }.toSet()
        val moved = all.filter { it.startsWith(from) }.toSet()
        val others = all - moved
        val followed = moved.map { to + it.removePrefix(from) }.toMutableSet()
        if (SyncScope.of(all).contains(from)) followed += to
        val added = followed.filter { path -> !SyncScope.of(others).contains(path) && followed.none { it != path && path.startsWith(it) } }
        return (if (keepOld) all else others) + added
    }
}

/** A finished move into an album. [foldersBefore] is set if Folders to sync was changed for it. */
data class AlbumMove(val outcome: MoveOutcome, val foldersBefore: Set<String>? = null)

/** Carries album changes out: moves the files, then keeps Folders to sync pointing at them. */
class AlbumEditor(private val gallery: GalleryRepository, private val nas: NasRepository) {

    /** Renames or moves the album [from], with its subfolders, to [to]. Files are moved, never copied. */
    suspend fun move(from: String, to: String): MoveOutcome {
        val library = gallery.items.first()
        AlbumEdits.problem(library, from, to)?.let { return MoveOutcome(failed = listOf(it)) }
        val before = nas.syncedFolders.first()
        // Both places are ticked while the files are on their way, so nothing is briefly unsynced.
        nas.setSyncedFolders(AlbumEdits.foldersAfterMove(before, from, to, keepOld = true))
        val total = AlbumEdits.itemsUnder(library, from)
            .groupBy { to + it.relativePath.removePrefix(from) }
            .map { (folder, items) -> gallery.moveItems(items.map { it.contentHash }, folder) }
            .fold(MoveOutcome()) { sum, next ->
                MoveOutcome(sum.moved + next.moved, sum.renamed + next.renamed, sum.alreadyThere, sum.failed + next.failed)
            }
        // Nothing moved at all: leave the selection as it was.
        val folders = if (total.moved == 0) before else AlbumEdits.foldersAfterMove(before, from, to, gallery.stillUses(from))
        nas.setSyncedFolders(folders)
        return total
    }

    /**
     * True if moving these items into the existing album [path] would stop syncing some of them, because the album
     * is not in Folders to sync and they are. The user is asked first.
     */
    suspend fun leavesSync(path: String, hashes: Set<String>): Boolean {
        val library = gallery.items.first()
        val scope = SyncScope.of(nas.syncedFolders.first())
        return !scope.contains(path) && AlbumEdits.itemsUnder(library, path).isNotEmpty() &&
            library.any { it.contentHash in hashes && scope.contains(it.relativePath) }
    }

    /**
     * Moves the chosen items into the album [path]. A new album is added to Folders to sync if any of them was
     * synced; an existing one only when [syncAlbum] says so, since that also uploads what it already holds.
     */
    suspend fun moveInto(path: String, hashes: Set<String>, syncAlbum: Boolean = false): AlbumMove {
        val library = gallery.items.first()
        val before = nas.syncedFolders.first()
        val scope = SyncScope.of(before)
        val isNew = AlbumEdits.itemsUnder(library, path).isEmpty()
        val add = !scope.contains(path) &&
            (syncAlbum || isNew && library.any { it.contentHash in hashes && scope.contains(it.relativePath) })
        if (add) nas.setSyncedFolders(before + path)
        val outcome = gallery.moveItems(hashes, path)
        if (add && outcome.moved == 0) nas.setSyncedFolders(before)
        return AlbumMove(outcome, foldersBefore = before.takeIf { add && outcome.moved > 0 })
    }

    /** Takes a move back, including anything it added to Folders to sync. */
    suspend fun undo(move: AlbumMove): MoveOutcome {
        val outcome = gallery.moveBack(move.outcome.movedFrom)
        if (outcome.failed.isEmpty()) move.foldersBefore?.let { nas.setSyncedFolders(it) }
        return outcome
    }
}
