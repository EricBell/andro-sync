package com.localgallery.data.remote

import java.io.ByteArrayInputStream
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mockwebserver3.RecordedRequest
import mockwebserver3.Dispatcher
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebDavNasClientTest {
    private lateinit var server: MockWebServer
    private lateinit var dav: FakeWebDav

    @Before
    fun setUp() {
        dav = FakeWebDav()
        server = MockWebServer().apply { dispatcher = dav }
    }

    @After
    fun tearDown() {
        try { server.close() } catch (_: Exception) { /* already closed by the test */ }
    }

    private fun baseUrl(path: String = "/") = server.url(path).toString().replace("localhost", "127.0.0.1")

    private fun client(
        url: String = baseUrl(),
        user: String = "eric",
        password: String = "secret",
        cleartext: Boolean = true,
        pin: String? = null,
        checkTimeoutMs: Long = 3_000,
        now: Long = System.currentTimeMillis(),
    ): WebDavNasClient {
        val config = NasConfig(url, user, password, cleartext, pin)
        return WebDavNasClient(config, NasHttp.newClient(config), checkTimeoutMs, Dispatchers.IO) { now }
    }

    private fun upload(bytes: ByteArray, mime: String = "image/jpeg") = NasUpload(bytes.size.toLong(), mime) { ByteArrayInputStream(bytes) }

    private fun <T> NasResult<T>.error(): NasError = (this as NasResult.Failure).error

    // ---- checkConnection --------------------------------------------------------------------------------------

    @Test
    fun `checkConnection sends one authenticated PROPFIND and creates nothing`() = runBlocking {
        server.start()

        val result = client().checkConnection()

        assertTrue(result is NasResult.Success)
        assertEquals(listOf("PROPFIND"), dav.methods)
        val seen = dav.seen.single()
        assertEquals("0", seen.headers["Depth"])
        assertTrue(seen.headers["Authorization"]!!.startsWith("Basic "))
        assertTrue(dav.files.isEmpty())
        assertEquals(setOf("/"), dav.dirs)
    }

    @Test
    fun `wrong password is Unauthorized`() = runBlocking {
        server.start()
        val error = client(password = "nope").checkConnection().error()
        assertEquals(NasError.Unauthorized(401), error)
    }

    @Test
    fun `a missing base folder is NotFound`() = runBlocking {
        server.start()
        assertEquals(NasError.NotFound, client(url = baseUrl("/NoSuchShare/")).checkConnection().error())
    }

    @Test
    fun `an unexpected status is reported with its code`() = runBlocking {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) = MockResponse.Builder().code(500).build()
        }
        server.start()
        assertEquals(NasError.Other("The NAS answered with an unexpected status (HTTP 500).", 500), client().checkConnection().error())
    }

    @Test
    fun `a slow server is a Timeout within the check budget`() = runBlocking {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                MockResponse.Builder().code(207).headersDelay(3, TimeUnit.SECONDS).build()
        }
        server.start()
        val started = System.nanoTime()

        val error = client(checkTimeoutMs = 300).checkConnection().error()

        assertEquals(NasError.Timeout, error)
        assertTrue("should give up quickly", (System.nanoTime() - started) < TimeUnit.SECONDS.toNanos(2))
    }

    @Test
    fun `nothing listening is Unreachable`() = runBlocking {
        server.start()
        val url = baseUrl()
        server.close()
        assertTrue(client(url = url).checkConnection().error() is NasError.Unreachable)
    }

    @Test
    fun `plain http is refused without any network call unless allowed`() = runBlocking {
        server.start()
        assertEquals(NasError.CleartextNotAllowed, client(cleartext = false).checkConnection().error())
        assertEquals(0, server.requestCount)
        assertTrue(client(cleartext = true).checkConnection() is NasResult.Success)
    }

    @Test
    fun `a redirect is not followed and credentials are not sent elsewhere`() = runBlocking {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                MockResponse.Builder().code(301).addHeader("Location", "http://198.51.100.7/evil/").build()
        }
        server.start()

        val error = client().checkConnection().error()

        assertTrue(error is NasError.Other && error.httpCode == 301)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `an invalid address fails without a network call`() = runBlocking {
        server.start()
        val error = client(url = "ftp://nas/").checkConnection().error()
        assertTrue(error is NasError.Other)
        assertEquals(0, server.requestCount)
    }

    // ---- directories and upload -------------------------------------------------------------------------------

    @Test
    fun `putFile creates parents once, streams the exact bytes and encodes the path`() = runBlocking {
        server.start()
        val photo = ByteArray(50_000) { (it * 7).toByte() }

        val first = client().putFile("DCIM/My Photos/IMG #1 \u00E9.jpg", upload(photo))

        assertTrue(first is NasResult.Success)
        assertEquals(listOf("MKCOL", "MKCOL", "PUT"), dav.methods)
        assertEquals("/DCIM/", dav.seen[0].path)
        assertEquals("/DCIM/My Photos/", dav.seen[1].path)
        val put = dav.seen[2]
        assertEquals("/DCIM/My%20Photos/IMG%20%231%20%C3%A9.jpg", put.encodedPath)
        assertEquals("*", put.headers["If-None-Match"])
        assertEquals("image/jpeg", put.headers["Content-Type"])
        assertEquals(photo.size.toString(), put.headers["Content-Length"])
        assertArrayEquals(photo, dav.files["/DCIM/My Photos/IMG #1 \u00E9.jpg"])
    }

    @Test
    fun `a second upload into a known folder does not repeat MKCOL`() = runBlocking {
        server.start()
        val c = client()
        c.putFile("DCIM/Camera/a.jpg", upload(byteArrayOf(1)))
        dav.seen.clear()

        c.putFile("DCIM/Camera/b.jpg", upload(byteArrayOf(2)))

        assertEquals(listOf("PUT"), dav.methods)
    }

    @Test
    fun `uploading over an existing file is refused, not overwritten`() = runBlocking {
        server.start()
        val c = client()
        c.putFile("a.jpg", upload(byteArrayOf(1)))

        val error = c.putFile("a.jpg", upload(byteArrayOf(2))).error()

        assertTrue(error is NasError.Other && error.httpCode == 412)
        assertArrayEquals(byteArrayOf(1), dav.files["/a.jpg"])
    }

    @Test
    fun `overwrite true replaces the file and sends no If-None-Match`() = runBlocking {
        server.start()
        val c = client()
        c.putFile("m.json", upload(byteArrayOf(1)))

        val result = c.putFile("m.json", upload(byteArrayOf(2)), overwrite = true)

        assertTrue(result is NasResult.Success)
        assertArrayEquals(byteArrayOf(2), dav.files["/m.json"])
    }

    @Test
    fun `ensureDirectory treats an existing folder as success`() = runBlocking {
        server.start()
        dav.dirs += "/Albums/"
        assertTrue(client().ensureDirectory("Albums/") is NasResult.Success)
        assertTrue(client().ensureDirectory("Albums/2026/") is NasResult.Success)
        assertTrue("/Albums/2026/" in dav.dirs)
    }

    // ---- download ---------------------------------------------------------------------------------------------

    @Test
    fun `getFile streams the bytes into the sink and reports the size`() = runBlocking {
        server.start()
        val bytes = ByteArray(10_000) { it.toByte() }
        dav.files["/DCIM/x y.jpg"] = bytes.also { dav.dirs += "/DCIM/" }
        val sink = ByteArrayOutputStream()

        val result = client().getFile("DCIM/x y.jpg", sink)

        assertEquals(NasResult.Success(10_000L), result)
        assertArrayEquals(bytes, sink.toByteArray())
    }

    @Test
    fun `getFile of a missing file is NotFound`() = runBlocking {
        server.start()
        assertEquals(NasError.NotFound, client().getFile("nope.jpg", ByteArrayOutputStream()).error())
    }

    // ---- move and trash ---------------------------------------------------------------------------------------

    @Test
    fun `moveFile uses MOVE with an encoded Destination and never transfers bytes`() = runBlocking {
        server.start()
        dav.files["/DCIM/a b.jpg"] = byteArrayOf(9).also { dav.dirs += "/DCIM/" }

        val result = client().moveFile("DCIM/a b.jpg", "Pictures/Vacation/a b.jpg")

        assertTrue(result is NasResult.Success)
        assertFalse("PUT" in dav.methods)
        assertFalse("GET" in dav.methods)
        val move = dav.seen.single { it.method == "MOVE" }
        assertEquals("F", move.headers["Overwrite"])
        assertTrue(move.headers["Destination"]!!.endsWith("/Pictures/Vacation/a%20b.jpg"))
        assertArrayEquals(byteArrayOf(9), dav.files["/Pictures/Vacation/a b.jpg"])
        assertNull(dav.files["/DCIM/a b.jpg"])
    }

    @Test
    fun `moveFile does not overwrite an existing destination`() = runBlocking {
        server.start()
        dav.dirs += "/d/"
        dav.files["/d/a.jpg"] = byteArrayOf(1)
        dav.files["/d/b.jpg"] = byteArrayOf(2)

        val error = client().moveFile("d/a.jpg", "d/b.jpg").error()

        assertTrue(error is NasError.Other && error.httpCode == 412)
        assertArrayEquals(byteArrayOf(2), dav.files["/d/b.jpg"])
        assertArrayEquals(byteArrayOf(1), dav.files["/d/a.jpg"])
    }

    @Test
    fun `trashFile moves into dot-trash keeping the path and never issues DELETE`() = runBlocking {
        server.start()
        dav.dirs += "/DCIM/"; dav.dirs += "/DCIM/Camera/"
        dav.files["/DCIM/Camera/IMG_1.jpg"] = byteArrayOf(5)

        val result = client().trashFile("DCIM/Camera/IMG_1.jpg")

        assertTrue(result is NasResult.Success)
        assertNull(dav.files["/DCIM/Camera/IMG_1.jpg"])
        assertArrayEquals(byteArrayOf(5), dav.files["/.trash/DCIM/Camera/IMG_1.jpg"])
        assertFalse("DELETE" in dav.methods)
    }

    @Test
    fun `trashing a same-named file twice keeps both copies`() = runBlocking {
        server.start()
        dav.dirs += "/a/"
        dav.files["/a/x.jpg"] = byteArrayOf(1)
        val c = client(now = 4242L)
        c.trashFile("a/x.jpg")
        dav.files["/a/x.jpg"] = byteArrayOf(2) // a different photo later reuses the name

        val result = c.trashFile("a/x.jpg")

        assertTrue(result is NasResult.Success)
        assertArrayEquals(byteArrayOf(1), dav.files["/.trash/a/x.jpg"])
        assertArrayEquals(byteArrayOf(2), dav.files["/.trash/a/x (trashed 4242).jpg"])
    }

    @Test
    fun `no operation ever sends DELETE`() = runBlocking {
        server.start()
        val c = client()
        c.checkConnection()
        c.putFile("a/1.jpg", upload(byteArrayOf(1)))
        c.getFile("a/1.jpg", ByteArrayOutputStream())
        c.moveFile("a/1.jpg", "b/1.jpg")
        c.trashFile("b/1.jpg")
        assertFalse("DELETE" in dav.methods)
    }

    // ---- path safety ------------------------------------------------------------------------------------------

    @Test
    fun `paths that could escape the sync root are rejected before any request`() = runBlocking {
        server.start()
        val c = client()
        listOf("../x.jpg", "/abs.jpg", "a/../b.jpg", "a\\b.jpg", "").forEach { bad ->
            assertTrue(bad, c.putFile(bad, upload(byteArrayOf(1))).error() is NasError.Other)
            assertTrue(bad, c.trashFile(bad).error() is NasError.Other)
        }
        assertTrue(c.getFile("dir/", ByteArrayOutputStream()).error() is NasError.Other)
        assertEquals(0, server.requestCount)
    }

    // ---- TLS --------------------------------------------------------------------------------------------------

    private fun startHttps(cert: HeldCertificate) {
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        server.useHttps(tls.sslSocketFactory())
        server.start()
    }

    private fun httpsUrl() = "https://127.0.0.1:${server.port}/"

    private fun selfSigned(expired: Boolean = false): HeldCertificate = HeldCertificate.Builder()
        .commonName("NAS")
        .apply {
            if (expired) validityInterval(1_000_000_000_000L, 1_100_000_000_000L) // 2001, long past
        }
        .build()

    @Test
    fun `a self-signed certificate is reported with its fingerprint`() = runBlocking {
        val cert = selfSigned()
        startHttps(cert)

        val error = client(url = httpsUrl(), cleartext = false).checkConnection().error()

        assertTrue(error is NasError.UntrustedCertificate)
        error as NasError.UntrustedCertificate
        assertEquals(cert.certificate.fingerprint(), error.certificate.sha256)
        assertTrue(error.certificate.selfSigned)
        assertFalse(error.certificate.expired)
        assertFalse(error.pinChanged)
        assertEquals(0, dav.seen.size) // no credentials were sent over the untrusted connection
    }

    @Test
    fun `an expired self-signed certificate is flagged as expired`() = runBlocking {
        startHttps(selfSigned(expired = true))
        val error = client(url = httpsUrl(), cleartext = false).checkConnection().error() as NasError.UntrustedCertificate
        assertTrue(error.certificate.expired)
    }

    @Test
    fun `trusting a certificate by fingerprint connects, even to an IP and even if expired`() = runBlocking {
        val cert = selfSigned(expired = true)
        startHttps(cert)

        val result = client(url = httpsUrl(), cleartext = false, pin = cert.certificate.fingerprint()).checkConnection()

        assertTrue(result.toString(), result is NasResult.Success)
        assertEquals(listOf("PROPFIND"), dav.methods)
    }

    @Test
    fun `the fingerprint match ignores case and separators`() = runBlocking {
        val cert = selfSigned()
        startHttps(cert)
        val loose = cert.certificate.fingerprint().replace(":", " ").lowercase()
        assertTrue(client(url = httpsUrl(), cleartext = false, pin = loose).checkConnection() is NasResult.Success)
    }

    @Test
    fun `a changed certificate is rejected even though another one was trusted`() = runBlocking {
        val old = selfSigned()
        val replacement = selfSigned()
        startHttps(replacement)

        val error = client(url = httpsUrl(), cleartext = false, pin = old.certificate.fingerprint()).checkConnection().error()

        assertTrue(error is NasError.UntrustedCertificate)
        error as NasError.UntrustedCertificate
        assertTrue(error.pinChanged)
        assertEquals(replacement.certificate.fingerprint(), error.certificate.sha256)
        assertEquals(0, dav.seen.size)
    }

    // ---- listFiles ----------------------------------------------------------------------------------------------

    @Test
    fun `listFiles returns the files and folders directly inside a folder`() = runBlocking {
        server.start()
        dav.dirs += "/DCIM/"; dav.dirs += "/DCIM/Camera/"; dav.dirs += "/DCIM/Camera/2024/"
        dav.files["/DCIM/Camera/a b.jpg"] = ByteArray(7)
        dav.files["/DCIM/Camera/c.jpg"] = ByteArray(3)
        dav.files["/DCIM/Camera/2024/deep.jpg"] = ByteArray(1)

        val result = client().listFiles("DCIM/Camera/") as NasResult.Success

        val byPath = result.value.associateBy { it.path }
        assertEquals(setOf("DCIM/Camera/a b.jpg", "DCIM/Camera/c.jpg", "DCIM/Camera/2024/"), byPath.keys)
        assertEquals(7L, byPath.getValue("DCIM/Camera/a b.jpg").sizeBytes)
        assertTrue(byPath.getValue("DCIM/Camera/2024/").isDirectory)
        assertFalse(byPath.getValue("DCIM/Camera/c.jpg").isDirectory)
        assertEquals(listOf("PROPFIND"), dav.methods)
        assertEquals("1", dav.seen.single().headers["Depth"])
    }

    @Test
    fun `listFiles on the root works and works under a share folder`() = runBlocking {
        server.start()
        dav.dirs += "/Eric/"; dav.dirs += "/Eric/DCIM/"
        dav.files["/Eric/top.jpg"] = ByteArray(2)

        val result = client(url = baseUrl("/Eric/")).listFiles("") as NasResult.Success

        assertEquals(setOf("DCIM/", "top.jpg"), result.value.map { it.path }.toSet())
    }

    @Test
    fun `listFiles on a folder that is gone is NotFound`() = runBlocking {
        server.start()

        assertEquals(NasError.NotFound, client().listFiles("Nope/").error())
    }

    @Test
    fun `listFiles never changes anything on the NAS`() = runBlocking {
        server.start()
        dav.dirs += "/A/"
        dav.files["/A/x.jpg"] = ByteArray(1)

        client().listFiles("A/")

        assertEquals(setOf("PROPFIND"), dav.methods.toSet())
        assertEquals(setOf("/A/x.jpg"), dav.files.keys)
    }

    @Test
    fun `listFiles rejects paths that could leave the sync root`() = runBlocking {
        server.start()

        assertTrue(client().listFiles("../etc/") is NasResult.Failure)
        assertTrue(dav.seen.isEmpty())
    }

    @Test
    fun `cancelling a download closes the connection instead of waiting for the rest of the body`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().body("x".repeat(100_000)).throttleBody(1_000, 1, TimeUnit.SECONDS).build()
        }
        server.start()
        val sink = ByteArrayOutputStream()
        val download = launch(Dispatchers.IO) { client().getFile("a.jpg", sink) }
        while (sink.size() == 0) delay(20)

        withTimeout(5_000) { download.cancelAndJoin() }

        assertTrue(sink.size() < 100_000)
    }
}
