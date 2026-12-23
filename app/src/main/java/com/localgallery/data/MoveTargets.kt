package com.localgallery.data

/**
 * Pure rules for moving media into another folder. Kept apart from [GalleryRepository] so they are unit tested
 * without Android.
 */
object MoveTargets {

    /** Top-level folders Android lets each kind of media live in (`MediaStore` rejects anything else). */
    private val IMAGE_ROOTS = listOf("DCIM/", "Pictures/")
    private val VIDEO_ROOTS = listOf("DCIM/", "Movies/", "Pictures/")

    /** Top-level folders every item in [items] may be moved into. A mixed selection gets only the shared ones. */
    fun allowedRoots(items: Collection<MediaItem>): List<String> {
        if (items.isEmpty()) return emptyList()
        val kinds = items.map { it.isVideo }.toSet()
        return when {
            kinds == setOf(true) -> VIDEO_ROOTS
            kinds == setOf(false) -> IMAGE_ROOTS
            else -> VIDEO_ROOTS.filter { it in IMAGE_ROOTS }
        }
    }

    /** True if [relativePath] sits under one of [roots] (case-sensitive, like Android's own check). */
    fun isAllowed(relativePath: String, roots: Collection<String>): Boolean = roots.any { relativePath.startsWith(it) }

    /**
     * Cleans a folder typed by the user into a `relativePath` such as `Pictures/Trips/`: trims blanks, turns
     * backslashes into slashes, drops empty parts and adds the trailing slash. Returns null for an empty name,
     * `.` or `..` parts, or characters Android does not allow in a folder name.
     */
    fun normalize(input: String): String? {
        val parts = input.trim().replace('\\', '/').split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts.any { it == "." || it == ".." || it.any { c -> c in INVALID_CHARS || c.isISOControl() } }) return null
        return parts.joinToString("/", postfix = "/")
    }

    /**
     * [name] if it is free in a folder that already holds [taken] names, otherwise `name (1).ext`, `name (2).ext`...
     * Names are compared ignoring case, because shared storage treats `A.jpg` and `a.jpg` as the same file.
     */
    fun uniqueName(name: String, taken: Set<String>): String {
        val lowered = taken.mapTo(HashSet()) { it.lowercase() }
        if (name.lowercase() !in lowered) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while ("$stem ($n)$ext".lowercase() in lowered) n++
        return "$stem ($n)$ext"
    }

    private const val INVALID_CHARS = "<>:\"|?*"
}
