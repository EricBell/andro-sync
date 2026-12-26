package com.localgallery.data

import kotlin.math.abs
import kotlin.math.sqrt

/** Side of the small grey picture each frame is reduced to. */
const val FRAME_SIDE = 32

/** How much two frames may differ (mean grey levels out of 255) and still be the same picture. */
const val SAME_PICTURE_LIMIT = 10.0

/** A frame with less variation than this (nearly black, or one flat colour) says nothing about the content. */
private const val FLAT_FRAME = 5.0

/** Where in a video the compared frames are taken, as fractions of its length. */
val FRAME_POSITIONS = listOf(0.1, 0.3, 0.5, 0.7, 0.9)

/**
 * What a photo or video looks like, independent of its size and compression: its shape, and a few frames (one for a
 * photo) as [FRAME_SIDE] x [FRAME_SIDE] grey levels.
 */
class Fingerprint(val aspect: Float, val frames: List<ByteArray>) {
    /** False when every frame is nearly flat, so a match would mean nothing. */
    val isUsable: Boolean get() = frames.any { deviation(it) >= FLAT_FRAME }

    /**
     * How different the two look: the worst frame's mean difference, so every frame has to match. Null when they
     * cannot be the same picture at all (different shape or number of frames).
     */
    fun difference(other: Fingerprint): Double? {
        if (frames.size != other.frames.size || frames.isEmpty()) return null
        if (abs(aspect - other.aspect) > 0.03f * aspect) return null
        return frames.indices.maxOf { i ->
            val a = frames[i]
            val b = other.frames[i]
            a.indices.sumOf { abs((a[it].toInt() and 0xFF) - (b[it].toInt() and 0xFF)) }.toDouble() / a.size
        }
    }

    private fun deviation(frame: ByteArray): Double {
        val mean = frame.sumOf { it.toInt() and 0xFF }.toDouble() / frame.size
        return sqrt(frame.sumOf { val d = (it.toInt() and 0xFF) - mean; d * d } / frame.size)
    }
}

/** A set of items that look the same, and how far apart the two least alike are (0 is indistinguishable). */
data class Match<T>(val members: List<T>, val difference: Double)

/**
 * Groups items that look alike. A newcomer must match every member of a group, so a chain of near-misses cannot
 * join two different pictures. [difference] returns null for items that cannot match. Singles are left out.
 */
fun <T> matchGroups(items: List<T>, difference: (T, T) -> Double?): List<Match<T>> {
    val groups = ArrayList<Pair<MutableList<T>, Double>>()
    for (item in items) {
        var best = -1
        var bestWorst = Double.MAX_VALUE
        groups.forEachIndexed { index, (members, _) ->
            var worst = 0.0
            for (member in members) {
                val d = difference(member, item)
                if (d == null || d > SAME_PICTURE_LIMIT) return@forEachIndexed
                worst = maxOf(worst, d)
            }
            if (worst < bestWorst) {
                best = index
                bestWorst = worst
            }
        }
        if (best < 0) {
            groups += mutableListOf(item) to 0.0
        } else {
            val (members, worst) = groups[best]
            members += item
            groups[best] = members to maxOf(worst, bestWorst)
        }
    }
    return groups.filter { it.first.size > 1 }.map { Match(it.first, it.second) }
}
