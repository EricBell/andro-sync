package com.localgallery.sync

import com.localgallery.data.local.MediaEntity
import com.localgallery.data.remote.ManifestItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A folder and name that a file on this device and a different file on the NAS both want. */
data class NameConflict(val relativePath: String, val displayName: String) {
    val path: String get() = relativePath + displayName

    /** Android treats names that differ only in capitals as one. */
    val key: String get() = path.lowercase()
}

/** The conflict a log line is about, or null if the line is about something else. */
fun conflictFor(message: String, conflicts: Collection<NameConflict>): NameConflict? {
    if ("already" !in message) return null
    return conflicts.firstOrNull { message.startsWith("${it.displayName}: ") && it.relativePath in message }
}

/** The conflicts that are open now, kept across restarts. [file] is null in tests. */
class ConflictStore(private val file: File? = null) {
    private val state = MutableStateFlow(load())
    val conflicts: StateFlow<List<NameConflict>> = state

    /** After a run that tried everything: what it found is the whole list. */
    @Synchronized
    fun replace(found: Collection<NameConflict>) = store(found)

    /** After a run cut short: keep the old ones too, since not everything was tried. */
    @Synchronized
    fun add(found: Collection<NameConflict>) = store(state.value + found)

    @Synchronized
    fun remove(conflict: NameConflict) = store(state.value.filter { it.key != conflict.key })

    private fun store(all: Collection<NameConflict>) {
        state.value = all.distinctBy { it.key }.sortedBy { it.key }
        try {
            file?.writeText(state.value.joinToString("") { "${it.relativePath}\t${it.displayName}\n" })
        } catch (e: IOException) {
            // The next sync finds them again.
        }
    }

    private fun load(): List<NameConflict> = try {
        file?.takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
            line.split('\t').takeIf { it.size == 2 }?.let { NameConflict(it[0], it[1]) }
        }
    } catch (e: IOException) {
        emptyList()
    }
}

/** Both sides of a conflict as they are now. */
data class ConflictSides(
    /** This device's file; null if the app cannot see one there. */
    val local: MediaEntity?,
    /** The NAS index entry; null for a file the index does not know. */
    val nasHash: String?,
    val nasItem: ManifestItem?,
    /** The NAS file's real path and size; the path is null if there is no file there. */
    val nasPath: String?,
    val nasSize: Long,
) {
    val isOpen: Boolean get() = nasPath != null && local?.contentHash != nasHash

    /** Removing the device's file is only offered when the NAS has the other one indexed, ready to download. */
    val canKeepNas: Boolean get() = local != null && nasItem != null
}

sealed interface ConflictLookup {
    data class Found(val sides: ConflictSides) : ConflictLookup
    data class Failed(val message: String) : ConflictLookup
}

enum class ConflictChoice { KEEP_BOTH, KEEP_DEVICE, KEEP_NAS }

/** [done] is true when the conflict is settled and a sync should finish the job. */
data class ResolveResult(val done: Boolean, val message: String)
