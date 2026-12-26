package com.localgallery.ui.details

import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

/** One labelled line of the Details sheet. */
data class DetailLine(val label: String, val value: String)

/** Lines for what a file records about itself. Anything the file does not record is left out. */
fun metadataLines(m: MediaMetadata): List<DetailLine> = buildList {
    if (m.width != null && m.height != null) add(DetailLine("Dimensions", "${m.width} × ${m.height}"))
    camera(m.cameraMake, m.cameraModel)?.let { add(DetailLine("Camera", it)) }
    val exposure = listOfNotNull(
        m.aperture?.let { "f/${trim(it)}" },
        m.exposureSeconds?.let(::shutter),
        m.iso?.let { "ISO $it" },
        m.focalLengthMm?.let { "${trim(it)} mm" },
    )
    if (exposure.isNotEmpty()) add(DetailLine("Exposure", exposure.joinToString(" · ")))
    if (m.latitude != null && m.longitude != null) {
        add(DetailLine("Location", "%.5f, %.5f".format(Locale.ROOT, m.latitude, m.longitude)))
    }
}

/** Lines summing up several selected items. [formatSize] turns a byte count into text. */
fun summaryLines(items: List<MediaItem>, zone: ZoneId, formatSize: (Long) -> String): List<DetailLine> = buildList {
    val videos = items.count { it.isVideo }
    val photos = items.size - videos
    add(DetailLine("Items", listOfNotNull(counted(photos, "photo"), counted(videos, "video")).joinToString(", ")))
    add(DetailLine("Total size", formatSize(items.sumOf { it.sizeBytes })))
    if (items.isNotEmpty()) {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        fun day(millis: Long) = date.format(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate())
        val first = day(items.minOf { it.dateTakenMillis })
        val last = day(items.maxOf { it.dateTakenMillis })
        add(DetailLine("Taken", if (first == last) first else "$first – $last"))
    }
}

private fun counted(count: Int, noun: String): String? =
    if (count == 0) null else "$count $noun" + if (count == 1) "" else "s"

/** Most makers repeat their name in the model ("Canon", "Canon EOS 5D"), so it is not shown twice. */
private fun camera(make: String?, model: String?): String? {
    val a = make?.trim().orEmpty()
    val b = model?.trim().orEmpty()
    return when {
        b.startsWith(a, ignoreCase = true) -> b
        else -> "$a $b".trim()
    }.ifEmpty { null }
}

private fun shutter(seconds: Double): String =
    if (seconds < 1) "1/${(1 / seconds).roundToInt()} s" else "${trim(seconds)} s"

/** One decimal place, without a trailing ".0". */
private fun trim(value: Double): String = "%.1f".format(Locale.ROOT, value).removeSuffix(".0")
