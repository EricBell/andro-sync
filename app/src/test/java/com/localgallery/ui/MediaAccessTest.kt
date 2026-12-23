package com.localgallery.ui

import com.localgallery.ui.onboarding.MediaAccess
import com.localgallery.ui.onboarding.classifyMediaAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaAccessTest {
    private val android14 = 34
    private val android13 = 33

    private fun classify(
        sdk: Int = android14,
        full: Boolean = false,
        ops: Boolean = false,
        selected: Boolean = false,
        allFiles: Boolean = false,
    ) = classifyMediaAccess(
        sdk,
        fullPermissionsGranted = full,
        fullOpsAllowed = ops,
        userSelectedGranted = selected,
        allFilesGranted = allFiles,
    )

    @Test
    fun `full permissions with allowed app-ops is full access`() {
        assertEquals(MediaAccess.FULL, classify(full = true, ops = true))
        assertEquals(MediaAccess.FULL, classify(full = true, ops = true, selected = true))
    }

    @Test
    fun `selected-photos-only is limited even if the permission flags still read as granted`() {
        // Real Samsung/Android 16 case: READ_MEDIA_* report granted but their app-ops are "ignore".
        assertEquals(MediaAccess.LIMITED, classify(full = true, ops = false, selected = true))
        assertEquals(MediaAccess.LIMITED, classify(full = false, ops = false, selected = true))
    }

    @Test
    fun `all files access counts as full even when the photo permissions are limited or missing`() {
        // Real phone: READ_MEDIA_* not granted, only "selected photos", but All Files Access on.
        assertEquals(MediaAccess.FULL, classify(full = false, ops = false, selected = true, allFiles = true))
        assertEquals(MediaAccess.FULL, classify(full = false, ops = false, selected = false, allFiles = true))
        assertEquals(MediaAccess.FULL, classify(sdk = android13, full = false, allFiles = true))
    }

    @Test
    fun `nothing granted is denied`() {
        assertEquals(MediaAccess.DENIED, classify())
        assertEquals(MediaAccess.DENIED, classify(full = true, ops = false, selected = false))
    }

    @Test
    fun `before Android 14 there is no limited mode`() {
        assertEquals(MediaAccess.FULL, classify(sdk = android13, full = true))
        assertEquals(MediaAccess.DENIED, classify(sdk = android13, full = false, selected = true))
    }
}
