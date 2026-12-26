package com.localgallery.ui

import com.localgallery.ui.gallery.GalleryMode
import com.localgallery.ui.gallery.SelectionActionKind.COMPARE
import com.localgallery.ui.gallery.SelectionActionKind.DELETE
import com.localgallery.ui.gallery.SelectionActionKind.DETAILS
import com.localgallery.ui.gallery.SelectionActionKind.MOVE
import com.localgallery.ui.gallery.SelectionActionKind.SHARE
import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryModeTest {
    @Test
    fun `manage is the default and each mode offers only its own actions`() {
        assertEquals(GalleryMode.MANAGE, GalleryMode.entries.first())
        assertEquals(listOf(MOVE, DELETE, DETAILS), GalleryMode.MANAGE.actions)
        assertEquals(listOf(COMPARE, DETAILS), GalleryMode.COMPARE.actions)
        assertEquals(listOf(SHARE, DETAILS), GalleryMode.SHARE.actions)
    }
}
