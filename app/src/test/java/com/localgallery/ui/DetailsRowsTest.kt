package com.localgallery.ui

import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.data.local.MediaSyncState
import com.localgallery.data.local.parseIso6709
import com.localgallery.ui.details.DetailLine
import com.localgallery.ui.details.metadataLines
import com.localgallery.ui.details.summaryLines
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsRowsTest {

    private fun item(size: Long, taken: Long, video: Boolean = false) = MediaItem(
        contentHash = "h$size", mediaStoreId = size, uri = "content://x/$size", displayName = "a.jpg",
        relativePath = "DCIM/", mimeType = "image/jpeg", sizeBytes = size, dateTakenMillis = taken,
        durationMs = 0, isVideo = video, syncState = MediaSyncState.SYNCED,
    )

    @Test
    fun `full metadata becomes readable lines`() {
        val lines = metadataLines(
            MediaMetadata(4000, 3000, "samsung", "SM-S911B", 1.8, 0.008, 50, 5.4, 37.422, -122.084),
        )
        assertEquals(
            listOf(
                DetailLine("Dimensions", "4000 × 3000"),
                DetailLine("Camera", "samsung SM-S911B"),
                DetailLine("Exposure", "f/1.8 · 1/125 s · ISO 50 · 5.4 mm"),
                DetailLine("Location", "37.42200, -122.08400"),
            ),
            lines,
        )
    }

    @Test
    fun `missing metadata is left out`() {
        assertEquals(emptyList<DetailLine>(), metadataLines(MediaMetadata()))
        assertEquals(listOf(DetailLine("Exposure", "2 s")), metadataLines(MediaMetadata(exposureSeconds = 2.0)))
    }

    @Test
    fun `camera maker is not repeated`() {
        val lines = metadataLines(MediaMetadata(cameraMake = "Canon", cameraModel = "Canon EOS 5D"))
        assertEquals(listOf(DetailLine("Camera", "Canon EOS 5D")), lines)
    }

    @Test
    fun `several items are summed up`() {
        val day = 86_400_000L
        val lines = summaryLines(listOf(item(10, 0), item(20, 2 * day), item(30, day, video = true)), ZoneOffset.UTC) { "$it B" }
        assertEquals(DetailLine("Items", "2 photos, 1 video"), lines[0])
        assertEquals(DetailLine("Total size", "60 B"), lines[1])
        assertEquals("Taken", lines[2].label)
        assertEquals(true, " – " in lines[2].value)
    }

    @Test
    fun `items from one day show one date`() {
        val lines = summaryLines(listOf(item(1, 0), item(2, 1000)), ZoneOffset.UTC) { "$it" }
        assertEquals(false, "–" in lines[2].value)
    }

    @Test
    fun `video location text is parsed`() {
        assertEquals(37.422 to -122.084, parseIso6709("+37.4220-122.0840/"))
        assertNull(parseIso6709("nowhere"))
        assertNull(parseIso6709(null))
    }
}
