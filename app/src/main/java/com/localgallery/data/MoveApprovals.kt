package com.localgallery.data

import java.io.File
import java.io.IOException

/** Which copy a move changes. */
enum class MoveSide {
    /** The file on this device. */
    DEVICE,

    /** The file on the NAS. */
    NAS,
}

/** One move the user agreed to. A move of the same file to anywhere else is a different move. */
data class MoveKey(val contentHash: String, val side: MoveSide, val destination: String)

/**
 * Moves that need no further confirmation: the ones the user confirmed in the preview, and the ones they made
 * in this app. Saved to [file] so a sync that is cut off can finish them without asking again.
 */
class MoveApprovals(private val file: File? = null) {
    private val approved = LinkedHashSet<MoveKey>(load())

    @Synchronized
    fun all(): Set<MoveKey> = approved.toSet()

    @Synchronized
    fun add(keys: Collection<MoveKey>) {
        if (approved.addAll(keys)) save()
    }

    @Synchronized
    fun remove(keys: Collection<MoveKey>) {
        if (approved.removeAll(keys.toSet())) save()
    }

    private fun save() {
        try {
            file?.writeText(approved.joinToString("") { "${it.side.name}\t${it.contentHash}\t${it.destination}\n" })
        } catch (e: IOException) {
            // The worst case is being asked again.
        }
    }

    private fun load(): List<MoveKey> = try {
        file?.takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            val side = MoveSide.entries.firstOrNull { it.name == parts[0] }
            if (side == null || parts.size != 3) null else MoveKey(parts[1], side, parts[2])
        }
    } catch (e: IOException) {
        emptyList()
    }
}
