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

/** How a fetched NAS copy compares with a file here; the length is 0 for photos. */
data class FileComparison(val text: String, val fileDurationMs: Long)

/** The verdict on a hand-picked set of items. Anything in none of the lists matched nothing else in the set. */
data class SelectionCheck(
    /** Content hashes of items that look the same. */
    val same: List<List<String>> = emptyList(),
    /** Items that could not be judged: unreadable, or too dark or plain to tell apart. */
    val unknown: Set<String> = emptySet(),
)

/** How far apart two video lengths may be and still count as the same. */
private const val SAME_LENGTH_MS = 500L

fun sameLength(a: MediaItem, b: MediaItem): Boolean = abs(a.durationMs - b.durationMs) <= SAME_LENGTH_MS

/** Videos that have at least one other of about the same length. Only these are worth looking at. */
fun sameLengthCandidates(items: List<MediaItem>): List<MediaItem> {
    val videos = items.filter { it.isVideo && it.durationMs > 0 }.sortedBy { it.durationMs }
    return videos.filterIndexed { i, video ->
        (i > 0 && sameLength(video, videos[i - 1])) || (i < videos.lastIndex && sameLength(video, videos[i + 1]))
    }
}

/** Closest matches first, then the most space to be had by keeping only the largest. */
fun sortMatches(matches: List<Match<MediaItem>>): List<Match<MediaItem>> = matches.sortedWith(
    compareBy<Match<MediaItem>> { it.difference.toInt() }
        .thenByDescending { match -> match.members.sumOf { it.sizeBytes } - match.members.maxOf { it.sizeBytes } },
)
