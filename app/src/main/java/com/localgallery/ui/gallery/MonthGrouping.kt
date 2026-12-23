package com.localgallery.ui.gallery

import com.localgallery.data.MediaItem
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One month header and its items. [key] is stable (`2026-11`) and safe to use as a lazy-list key. */
data class MonthSection(
    val key: String,
    val label: String,
    val items: List<MediaItem>,
)

/**
 * Groups items by the month they were taken, preserving the incoming order (newest first). The current
 * month is labelled "This month"; others read like "November 2026".
 */
fun groupByMonth(
    items: List<MediaItem>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): List<MonthSection> {
    val formatter = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
    val currentMonth = YearMonth.from(today)
    val groups = LinkedHashMap<YearMonth, MutableList<MediaItem>>()
    for (item in items) {
        val month = YearMonth.from(Instant.ofEpochMilli(item.dateTakenMillis).atZone(zone))
        groups.getOrPut(month) { ArrayList() }.add(item)
    }
    return groups.map { (month, list) ->
        MonthSection(
            key = month.toString(),
            label = if (month == currentMonth) "This month" else month.format(formatter),
            items = list,
        )
    }
}
