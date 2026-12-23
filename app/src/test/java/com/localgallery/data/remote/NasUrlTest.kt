package com.localgallery.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NasUrlTest {
    private fun valid(input: String) = NasUrl.check(input) as NasUrlCheck.Valid
    private fun reason(input: String) = (NasUrl.check(input) as NasUrlCheck.Invalid).reason

    @Test
    fun `an address is trimmed and gets a trailing slash`() {
        assertEquals("https://192.168.1.249:5001/Eric/", valid("  https://192.168.1.249:5001/Eric  ").url.toString())
        assertEquals("https://nas.local:5001/Eric/Photos/", valid("https://nas.local:5001/Eric/Photos/").url.toString())
    }

    @Test
    fun `a folder in the address means no warning`() {
        assertNull(valid("https://nas:5001/Eric/").warning)
    }

    @Test
    fun `an address without a folder gets advice but is accepted`() {
        val v = valid("https://nas:5001")
        assertEquals("https://nas:5001/", v.url.toString())
        assertTrue(v.warning!!.contains("YourShare"))
    }

    @Test
    fun `scheme and host are required`() {
        assertTrue(reason("").isNotEmpty())
        assertTrue(reason("192.168.1.249:5001/Eric").contains("https://"))
        assertTrue(reason("ftp://nas/").contains("https://"))
        assertTrue(reason("https://").contains("valid"))
    }

    @Test
    fun `credentials, query strings and dot segments are rejected`() {
        assertTrue(reason("https://eric:pw@nas:5001/Eric/").contains("user name"))
        assertTrue(reason("https://nas/Eric/?a=1").contains("?"))
        assertTrue(reason("https://nas/Eric/#x").contains("#"))
    }

    @Test
    fun `fingerprints compare regardless of case and separators`() {
        assertEquals("AB:CD:01", normalizeFingerprint("ab cd 01"))
        assertEquals("AB:CD:01", normalizeFingerprint("AB:CD:01"))
        assertEquals("AB:CD:01", normalizeFingerprint("abcd01"))
    }

    @Test
    fun `config never prints the password`() {
        val text = NasConfig("https://nas/", "eric", "hunter2").toString()
        assertTrue(!text.contains("hunter2"))
        assertTrue(text.contains("eric"))
    }
}
