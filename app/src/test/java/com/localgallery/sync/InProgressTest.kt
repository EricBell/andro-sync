package com.localgallery.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class InProgressTest {
    private fun label(progress: InProgress) = SyncState.Syncing(12, 200, "x", progress.video).progress

    @Test
    fun `it stays video while a video is going, however many images finish`() {
        val progress = InProgress()
        progress.start(video = true)
        progress.start(video = false)
        progress.finish(video = false)
        progress.start(video = false)

        assertEquals("12 of 200 · video", label(progress))
    }

    @Test
    fun `it says image once only images are left, and keeps the last kind between files`() {
        val progress = InProgress()
        progress.start(video = true)
        progress.finish(video = true)
        assertEquals("12 of 200 · video", label(progress))

        progress.start(video = false)
        assertEquals("12 of 200 · image", label(progress))
        progress.finish(video = false)
        assertEquals("12 of 200 · image", label(progress))
    }
}
