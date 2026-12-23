package com.localgallery.ui

import com.localgallery.data.MediaItem
import com.localgallery.data.folderNameOf
import com.localgallery.data.local.MediaSyncState
import com.localgallery.ui.gallery.groupByMonth
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonthGroupingTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 22)

    private fun item(name: String, takenUtc: ZonedDateTime) = MediaItem(
        contentHash = name,
        mediaStoreId = name.hashCode().toLong(),
        uri = "content://fake/$name",
        displayName = name,
        relativePath = "DCIM/Camera/",
        mimeType = "image/jpeg",
        sizeBytes = 1,
        dateTakenMillis = takenUtc.toInstant().toEpochMilli(),
        durationMs = 0,
        isVideo = false,
        syncState = MediaSyncState.SYNCED,
    )

    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, utc)

    private fun group(items: List<MediaItem>, zone: ZoneId = utc) =
        groupByMonth(items, today = today, zone = zone, locale = Locale.ENGLISH)

    @Test
    fun `current month is labelled This month and others use month and year`() {
        val sections = group(
            listOf(item("a", at(2026, 12, 20)), item("b", at(2026, 11, 11)), item("c", at(2025, 12, 18))),
        )
        assertEquals(listOf("This month", "November 2026", "December 2025"), sections.map { it.label })
    }

    @Test
    fun `items in the same month share one section and keep their order`() {
        val sections = group(
            listOf(item("a", at(2026, 3, 20)), item("b", at(2026, 3, 16)), item("c", at(2026, 3, 9))),
        )
        assertEquals(1, sections.size)
        assertEquals(listOf("a", "b", "c"), sections.single().items.map { it.contentHash })
        assertEquals("2026-03", sections.single().key)
    }

    @Test
    fun `same month of a different year is a separate section`() {
        val sections = group(listOf(item("a", at(2026, 3, 1)), item("b", at(2025, 3, 1))))
        assertEquals(listOf("March 2026", "March 2025"), sections.map { it.label })
    }

    @Test
    fun `month boundaries follow the device time zone`() {
        val lateNovemberUtc = item("a", ZonedDateTime.of(2026, 11, 30, 23, 30, 0, 0, utc))
        assertEquals("November 2026", group(listOf(lateNovemberUtc), utc).single().label)
        // 23:30 UTC on Nov 30 is already Dec 1 at UTC+5, which is the current month.
        assertEquals("This month", group(listOf(lateNovemberUtc), ZoneOffset.ofHours(5)).single().label)
    }

    @Test
    fun `empty input gives no sections`() {
        assertTrue(group(emptyList()).isEmpty())
    }

    @Test
    fun `folder name is the last path segment with a fallback`() {
        assertEquals("Camera", folderNameOf("DCIM/Camera/"))
        assertEquals("Screenshots", folderNameOf("Pictures/Screenshots"))
        assertEquals("Internal storage", folderNameOf(""))
    }
}
