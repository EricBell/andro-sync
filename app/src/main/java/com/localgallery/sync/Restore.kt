package com.localgallery.sync

/** One deleted item the NAS still holds in `.trash/`, as the "Recently deleted" screen lists it. */
data class DeletedItem(
    val contentHash: String,
    val displayName: String,
    /** The folder it was deleted from, e.g. `DCIM/Camera/`. */
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** When it was deleted (from the NAS index). */
    val deletedAtMillis: Long,
)

/** What loading the deleted list gave. The list lives on the NAS, so it needs the NAS. */
sealed interface DeletedListing {
    data class Items(val items: List<DeletedItem>) : DeletedListing

    /** The NAS is not reachable right now. */
    data object Offline : DeletedListing

    /** Not set up, or something went wrong; [message] is meant for the user. */
    data class Failed(val message: String) : DeletedListing
}

/** What a restore did. Nothing is deleted by a restore. */
data class RestoreResult(
    /** Files moved out of `.trash/` and marked live again; the next sync brings them back to the phones. */
    val restored: Int = 0,
    /** Of those, how many got a different name because the original name is now used by another file. */
    val renamed: Int = 0,
    /** Items the NAS no longer has in `.trash/`. */
    val notInTrash: List<String> = emptyList(),
    val failed: List<String> = emptyList(),
    /** The NAS became unreachable; what was already restored is kept. */
    val offline: Boolean = false,
    /** Set when nothing could be tried at all (NAS not set up, unreadable index...). */
    val error: String? = null,
)
