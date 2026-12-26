package com.localgallery.ui

import com.localgallery.ui.gallery.GalleryMode
import com.localgallery.ui.gallery.SelectionActionKind.CHECK_DUPLICATES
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
        assertEquals(listOf(MOVE, DELETE, DETAILS, CHECK_DUPLICATES), GalleryMode.MANAGE.actions)
        assertEquals(listOf(COMPARE, DETAILS, CHECK_DUPLICATES), GalleryMode.COMPARE.actions)
        assertEquals(listOf(SHARE, DETAILS), GalleryMode.SHARE.actions)
    }
}
