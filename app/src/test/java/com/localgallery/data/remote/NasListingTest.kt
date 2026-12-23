package com.localgallery.data.remote

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class NasListingTest {
    private val base = "http://nas:5000/Eric/".toHttpUrl()

    private fun parse(xml: String, dir: String = "DCIM/Camera/"): List<NasEntry> {
        val segments = dir.trim('/').split('/').filter { it.isNotEmpty() }
        val request = base.newBuilder().apply { segments.forEach { addPathSegment(it) }; addPathSegment("") }.build()
        return NasListing.parse(xml, request, base, segments)
    }

    @Test
    fun `reads absolute hrefs, decodes names and skips the folder itself`() {
        val xml = """<?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/Eric/DCIM/Camera/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
              <d:response><d:href>/Eric/DCIM/Camera/IMG%20001.jpg</d:href><d:propstat><d:prop><d:getcontentlength>1234</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>
              <d:response><d:href>/Eric/DCIM/Camera/Old/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
            </d:multistatus>"""

        val entries = parse(xml)

        assertEquals(listOf("DCIM/Camera/IMG 001.jpg", "DCIM/Camera/Old/"), entries.map { it.path })
        assertEquals(1234L, entries[0].sizeBytes)
        assertEquals(false, entries[0].isDirectory)
        assertEquals(true, entries[1].isDirectory)
    }

    @Test
    fun `works with any namespace prefix and full-URL hrefs`() {
        val xml = """<?xml version="1.0"?>
            <multistatus xmlns="DAV:">
              <response><href>http://nas:5000/Eric/DCIM/Camera/a.jpg</href><propstat><prop><getcontentlength>5</getcontentlength></prop></propstat></response>
            </multistatus>"""

        assertEquals(listOf("DCIM/Camera/a.jpg"), parse(xml).map { it.path })
    }

    @Test
    fun `ignores entries outside the sync root or not directly inside the folder`() {
        val xml = """<?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/Other/DCIM/Camera/x.jpg</d:href></d:response>
              <d:response><d:href>/Eric/DCIM/Camera/sub/deep.jpg</d:href></d:response>
              <d:response><d:href>/Eric/DCIM/Camera/ok.jpg</d:href></d:response>
            </d:multistatus>"""

        assertEquals(listOf("DCIM/Camera/ok.jpg"), parse(xml).map { it.path })
    }

    @Test(expected = Exception::class)
    fun `a DOCTYPE with entities is refused`() {
        parse("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><d:multistatus xmlns:d="DAV:">&e;</d:multistatus>""")
    }
}
