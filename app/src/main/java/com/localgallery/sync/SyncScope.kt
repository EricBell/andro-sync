package com.localgallery.sync

/**
 * Which device folders take part in sync. A folder includes its subfolders (`DCIM/` covers `DCIM/Camera/`).
 * Folders are `relativePath` values with a trailing slash, as MediaStore reports them.
 *
 * Anything outside the scope is invisible to sync: never uploaded, moved or deleted on the NAS, and NAS items
 * outside it are never downloaded, moved or deleted on the device.
 */
class SyncScope private constructor(private val prefixes: Set<String>?) {

    /** True when [relativePath] is in a selected folder (or inside one of its subfolders). */
    fun contains(relativePath: String): Boolean {
        val prefixes = prefixes ?: return true
        val path = normalize(relativePath)
        return prefixes.any { path.startsWith(it) }
    }

    /**
     * How many of [relativePaths] (one per item) sit outside the chosen folders. 0 when nothing is chosen at all,
     * because then sync is not set up and there is nothing to warn about.
     */
    fun countOutside(relativePaths: Collection<String>): Int =
        if (isEmpty) 0 else relativePaths.count { !contains(it) }

    /** The folders to look in on the NAS: each selected folder, or the whole share (`""`) when everything is in scope. */
    fun roots(): List<String> = prefixes?.sorted() ?: listOf("")

    /** True when nothing is selected, so there is nothing to sync. */
    val isEmpty: Boolean get() = prefixes != null && prefixes.isEmpty()

    companion object {
        /** Everything. Used by tests; the app always passes the user's selection. */
        fun all() = SyncScope(null)

        fun of(folders: Collection<String>) = SyncScope(folders.map(::normalize).filter { it.isNotEmpty() }.toSet())

        /** Folders are compared with a trailing slash, so `DCIM` does not match `DCIM2/`. */
        fun normalize(path: String): String {
            val trimmed = path.trim().trimStart('/')
            return if (trimmed.isEmpty() || trimmed.endsWith("/")) trimmed else "$trimmed/"
        }
    }
}
