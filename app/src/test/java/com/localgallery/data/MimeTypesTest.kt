package com.localgallery.data

import com.localgallery.data.local.matchingMimeType
import org.junit.Assert.assertEquals
import org.junit.Test

class MimeTypesTest {
    private val table = mapOf("mov" to "video/quicktime", "3gp" to "video/3gpp", "txt" to "text/plain")

    private fun type(name: String, recorded: String) = matchingMimeType(name, recorded, table::get)

    @Test
    fun `the extension decides between types of the same kind`() {
        assertEquals("video/quicktime", type("IMG_5752.MOV", "video/mp4"))
        assertEquals("video/3gpp", type("IMG_3932.3gp", "video/mp4"))
    }

    @Test
    fun `the recorded type is kept when the extension is unknown, missing or another kind`() {
        assertEquals("video/mp4", type("clip.xyz", "video/mp4"))
        assertEquals("video/mp4", type("clip", "video/mp4"))
        assertEquals("image/jpeg", type("photo.mov", "image/jpeg"))
        assertEquals("video/mp4", type("clip.txt", "video/mp4"))
    }
}
