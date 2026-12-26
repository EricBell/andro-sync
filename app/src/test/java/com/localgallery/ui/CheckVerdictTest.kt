package com.localgallery.ui

import com.localgallery.data.MediaItem
import com.localgallery.data.SelectionCheck
import com.localgallery.data.local.MediaSyncState
import com.localgallery.ui.compare.verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class CheckVerdictTest {
    private fun video(hash: String) =
        MediaItem(hash, 1, "content://$hash", hash, "Download/", "video/mp4", 1, 1, 1, true, MediaSyncState.SYNCED)

    @Test
    fun `verdicts follow the match and what is still there`() {
        val result = SelectionCheck(same = listOf(listOf("a", "b")), unknown = setOf("d"))
        val all = setOf("a", "b", "c", "d")

        assertEquals("Same video, different file", verdict(video("a"), result, all))
        assertEquals("Different from the others", verdict(video("c"), result, all))
        assertEquals("Couldn't compare (unreadable, or too dark or plain)", verdict(video("d"), result, all))
        assertEquals("Different from the others", verdict(video("a"), result, all - "b"))
    }
}
