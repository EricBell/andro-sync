package com.localgallery.ui

import com.localgallery.ui.compare.Zoom
import com.localgallery.ui.compare.applyZoom
import org.junit.Assert.assertEquals
import org.junit.Test

class CompareZoomTest {
    @Test
    fun `zoom is limited and panning stops at the edge`() {
        assertEquals(Zoom(2f, 50f, -100f), Zoom().gesture(2f, 80f, -500f, width = 100, height = 200))
        assertEquals(6f, Zoom(5f).gesture(3f, 0f, 0f, 100, 100).scale)
        assertEquals(Zoom(), Zoom(2f, 10f, 10f).gesture(0.1f, 5f, 5f, 100, 100))
    }

    @Test
    fun `linked panes move together and unlinked panes alone`() {
        val keys = listOf("a", "b")
        val zoom = Zoom(2f)

        assertEquals(mapOf("a" to zoom, "b" to zoom), applyZoom(emptyMap(), keys, "a", zoom, linked = true))
        assertEquals(mapOf("b" to zoom), applyZoom(emptyMap(), keys, "b", zoom, linked = false))
    }
}
