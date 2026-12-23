package com.localgallery.data.remote

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer

/** What the fake server saw, with the body already read. */
data class Seen(val method: String, val encodedPath: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

/**
 * A tiny in-memory WebDAV server: Basic auth, `PROPFIND`, `MKCOL`, `PUT`, `GET`, `MOVE`, with the status codes a
 * real server (Apache mod_dav on a NAS) uses. `DELETE` is answered with 405 so any accidental use is also visible
 * in [seen].
 */
class FakeWebDav(private val user: String = "eric", private val password: String = "secret") : Dispatcher() {
    val seen = CopyOnWriteArrayList<Seen>()
    val files: MutableMap<String, ByteArray> = ConcurrentHashMap()
    val dirs: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add("/") }

    val methods: List<String> get() = seen.map { it.method }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val method = request.method.orEmpty()
        val url = request.url
        val path = "/" + url.pathSegments.joinToString("/") // decoded; directories keep a trailing "/"
        val body = request.body?.toByteArray() ?: ByteArray(0)
        val headerMap = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        request.headers.forEach { (name, value) -> headerMap[name] = value }
        seen += Seen(method, url.encodedPath, path, headerMap, body)

        if (request.headers["Authorization"] != Credentials.basic(user, password, Charsets.UTF_8)) {
            return respond(401, headers = mapOf("WWW-Authenticate" to "Basic realm=\"DAV-root\""))
        }
        return when (method) {
            "PROPFIND" -> if (path in dirs || path in files) respond(207) else respond(404)
            "MKCOL" -> when {
                path in dirs || path in files -> respond(405)
                parentOf(path) !in dirs -> respond(409)
                else -> { dirs += path; respond(201) }
            }
            "PUT" -> when {
                parentOf(path) !in dirs -> respond(409)
                request.headers["If-None-Match"] == "*" && path in files -> respond(412)
                else -> { files[path] = body; respond(201) }
            }
            "GET" -> files[path]?.let { respond(200, it) } ?: respond(404)
            "MOVE" -> {
                val dest = "/" + request.headers["Destination"]!!.toHttpUrl().pathSegments.joinToString("/")
                when {
                    path !in files -> respond(404)
                    parentOf(dest) !in dirs -> respond(409)
                    dest in files && request.headers["Overwrite"] == "F" -> respond(412)
                    else -> { files[dest] = files.remove(path)!!; respond(201) }
                }
            }
            else -> respond(405)
        }
    }

    private fun parentOf(path: String): String {
        val trimmed = path.trimEnd('/')
        return trimmed.substringBeforeLast('/', "").let { "$it/" }
    }

    private fun respond(code: Int, body: ByteArray? = null, headers: Map<String, String> = emptyMap()): MockResponse {
        val b = MockResponse.Builder().code(code)
        headers.forEach { (k, v) -> b.addHeader(k, v) }
        if (body != null) b.body(Buffer().write(body))
        return b.build()
    }
}
