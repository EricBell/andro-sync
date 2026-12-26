package com.localgallery.data

import com.localgallery.sync.SystemDeleteItem
import kotlin.math.abs

/** A file verified to be byte-identical to the copy the app shows, so it can go. */
data class ExtraCopy(
    val contentHash: String,
    val mediaStoreId: Long,
    val isVideo: Boolean,
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    /** The copy that stays. */
    val keptMediaStoreId: Long,
    val keptDisplayName: String,
    val keptRelativePath: String,
    val keptLastModifiedMillis: Long,
)

data class DuplicateScan(
    val extras: List<ExtraCopy> = emptyList(),
    /** Files that could not be read, so were left alone. */
    val errors: List<String> = emptyList(),
    /** False when Android would hide location data from the comparison; nothing was checked. */
    val allowed: Boolean = true,
)

data class RemovalOutcome(
    val removed: Int = 0,
    /** Changed since they were checked, so left alone. */
    val skipped: Int = 0,
    val needsApproval: List<SystemDeleteItem> = emptyList(),
    val failed: List<String> = emptyList(),
)

/** How far apart two video lengths may be and still count as the same. */
private const val SAME_LENGTH_MS = 500L

/** Videos of about the same length, in groups of two or more. */
fun sameLengthGroups(items: List<MediaItem>): List<List<MediaItem>> {
    val groups = ArrayList<MutableList<MediaItem>>()
    for (item in items.filter { it.isVideo && it.durationMs > 0 }.sortedBy { it.durationMs }) {
        val group = groups.lastOrNull()
        if (group != null && abs(item.durationMs - group.first().durationMs) <= SAME_LENGTH_MS) {
            group += item
        } else {
            groups += mutableListOf(item)
        }
    }
    return groups.filter { it.size > 1 }
}
