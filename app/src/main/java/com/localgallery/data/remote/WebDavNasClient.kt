package com.localgallery.data.remote

import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * [NasClient] over WebDAV using OkHttp. Only `PROPFIND`, `MKCOL`, `PUT`, `GET` and `MOVE` are ever sent: there is
 * deliberately no `DELETE`, so a bug here cannot hard-delete media.
 */
class WebDavNasClient internal constructor(
    private val config: NasConfig,
    private val http: OkHttpClient,
    private val checkTimeoutMs: Long,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
) : NasClient {

    constructor(config: NasConfig) : this(config, NasHttp.newClient(config), CHECK_TIMEOUT_MS, Dispatchers.IO, System::currentTimeMillis)

    private val base: HttpUrl? = (NasUrl.check(config.baseUrl) as? NasUrlCheck.Valid)?.url
    private val baseProblem = (NasUrl.check(config.baseUrl) as? NasUrlCheck.Invalid)?.reason

    /** Folders already known to exist, so uploading thousands of files does not repeat `MKCOL`. */
    private val knownDirs = ConcurrentHashMap.newKeySet<String>()

    override suspend fun checkConnection(): NasResult<Unit> = withContext(io) {
        val url = readyBase() ?: return@withContext failure(guardError())
        val body = PROPFIND_BODY.toRequestBody(XML)
        val request = Request.Builder().url(url).method("PROPFIND", body).header("Depth", "0").build()
        val client = http.newBuilder().callTimeout(checkTimeoutMs, TimeUnit.MILLISECONDS).build()
        execute(client, request) { r -> if (r.code == 207 || r.code == 200) NasResult.Success(Unit) else failure(statusError(r.code)) }
    }

    override suspend fun listFiles(relativeDir: String): NasResult<List<NasEntry>> = withContext(io) {
        val dirSegments = if (relativeDir.isEmpty()) emptyList() else NasPaths.segments(relativeDir) ?: return@withContext invalidPath(relativeDir)
        val url = urlOf(dirSegments, directory = true) ?: return@withContext failure(guardError())
        val body = LIST_BODY.toRequestBody(XML)
        val request = Request.Builder().url(url).method("PROPFIND", body).header("Depth", "1").build()
        execute(http, request) { r ->
            if (r.code != 207 && r.code != 200) return@execute failure(statusError(r.code))
            val text = r.body.string()
            try {
                NasResult.Success(NasListing.parse(text, url, base!!, dirSegments))
            } catch (e: Exception) {
                failure(NasError.Other("The NAS sent a folder listing this app could not read."))
            }
        }
    }

    override suspend fun ensureDirectory(relativeDir: String): NasResult<Unit> = withContext(io) {
        val segments = NasPaths.segments(relativeDir) ?: return@withContext invalidPath(relativeDir)
        ensureDirs(segments)
    }

    override suspend fun putFile(relativePath: String, upload: NasUpload, overwrite: Boolean): NasResult<Unit> = withContext(io) {
        val segments = fileSegments(relativePath) ?: return@withContext invalidPath(relativePath)
        val parent = segments.dropLast(1)
        if (parent.isNotEmpty()) {
            val made = ensureDirs(parent)
            if (made is NasResult.Failure) return@withContext made
        }
        val url = urlOf(segments, directory = false) ?: return@withContext failure(guardError())
        val body = object : RequestBody() {
            override fun contentType() = upload.mimeType.toMediaTypeOrNull()
            override fun contentLength() = upload.length
            override fun writeTo(sink: BufferedSink) {
                upload.open().use { sink.writeAll(it.source()) }
            }
        }
        // If-None-Match: * asks the server to refuse the upload if the file already exists.
        val builder = Request.Builder().url(url).put(body)
        if (!overwrite) builder.header("If-None-Match", "*")
        val request = builder.build()
        execute(http, request) { r ->
            when (r.code) {
                200, 201, 204 -> NasResult.Success(Unit)
                412 -> failure(NasError.Other("A file with that name already exists on the NAS.", 412))
                else -> failure(statusError(r.code))
            }
        }
    }

    override suspend fun getFile(relativePath: String, sink: OutputStream): NasResult<Long> = withContext(io) {
        val segments = fileSegments(relativePath) ?: return@withContext invalidPath(relativePath)
        val url = urlOf(segments, directory = false) ?: return@withContext failure(guardError())
        execute(http, Request.Builder().url(url).get().build()) { r ->
            if (r.code == 200) NasResult.Success(r.body.byteStream().copyTo(sink)) else failure(statusError(r.code))
        }
    }

    override suspend fun moveFile(from: String, to: String): NasResult<Unit> = withContext(io) {
        val source = fileSegments(from) ?: return@withContext invalidPath(from)
        val target = fileSegments(to) ?: return@withContext invalidPath(to)
        move(source, target)
    }

    override suspend fun trashFile(relativePath: String): NasResult<Unit> = withContext(io) {
        val source = fileSegments(relativePath) ?: return@withContext invalidPath(relativePath)
        val trashed = listOf(TRASH_DIR) + source
        val first = move(source, trashed)
        // Something with the same name is already in the trash (an earlier delete of a same-named file).
        // Keep both: the older one is never overwritten.
        if (first is NasResult.Failure && (first.error as? NasError.Other)?.httpCode == 412) {
            move(source, listOf(TRASH_DIR) + source.dropLast(1) + uniqueName(source.last(), clock()))
        } else {
            first
        }
    }

    // ---- internals -------------------------------------------------------------------------------------------

    private suspend fun move(source: List<String>, target: List<String>): NasResult<Unit> {
        val parent = target.dropLast(1)
        if (parent.isNotEmpty()) {
            val made = ensureDirs(parent)
            if (made is NasResult.Failure) return made
        }
        val from = urlOf(source, directory = false) ?: return failure(guardError())
        val to = urlOf(target, directory = false) ?: return failure(guardError())
        val request = Request.Builder().url(from).method("MOVE", null)
            .header("Destination", to.toString())
            .header("Overwrite", "F")
            .build()
        return execute(http, request) { r ->
            when (r.code) {
                200, 201, 204 -> NasResult.Success(Unit)
                412 -> failure(NasError.Other("The destination already exists on the NAS.", 412))
                else -> failure(statusError(r.code))
            }
        }
    }

    private suspend fun ensureDirs(segments: List<String>): NasResult<Unit> {
        for (depth in 1..segments.size) {
            val prefix = segments.take(depth)
            val key = prefix.joinToString("/")
            if (key in knownDirs) continue
            val url = urlOf(prefix, directory = true) ?: return failure(guardError())
            val result = execute(http, Request.Builder().url(url).method("MKCOL", null).build()) { r ->
                when (r.code) {
                    200, 201, 405 -> NasResult.Success(Unit) // 405: it already exists
                    409 -> failure(NasError.Other("The NAS could not create folder \"$key\" (parent missing).", 409))
                    else -> failure(statusError(r.code))
                }
            }
            if (result is NasResult.Failure) return result
            knownDirs += key
        }
        return NasResult.Success(Unit)
    }

    private fun fileSegments(path: String): List<String>? = if (path.endsWith("/")) null else NasPaths.segments(path)

    /** The base URL, or null when a call must not go out (bad URL, or `http://` not allowed). */
    private fun readyBase(): HttpUrl? = if (guardError() == null) base else null

    private fun guardError(): NasError? = when {
        base == null -> NasError.Other(baseProblem ?: "The NAS address is not valid.")
        base.scheme == "http" && !config.allowCleartext -> NasError.CleartextNotAllowed
        else -> null
    }

    private fun urlOf(segments: List<String>, directory: Boolean): HttpUrl? {
        if (guardError() != null) return null
        val builder = base!!.newBuilder()
        segments.forEach { builder.addPathSegment(it) } // encodes spaces, unicode, '?' and '#'
        if (directory) builder.addPathSegment("")
        return builder.build()
    }

    private suspend fun <T> execute(client: OkHttpClient, request: Request, handle: suspend (Response) -> NasResult<T>): NasResult<T> =
        try {
            val call = client.newCall(request)
            coroutineScope {
                var finished = false
                // Reading the body blocks, so cancellation has to close the call from another thread.
                val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished) call.cancel()
                    }
                }
                try {
                    call.await().use { handle(it) }
                } finally {
                    finished = true
                    canceller.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // a cancelled call fails with an IOException; report the cancel
            NasResult.Failure(NasHttp.mapException(e, config.trustedFingerprint, clock()))
        }

    private fun statusError(code: Int): NasError = when (code) {
        401, 403 -> NasError.Unauthorized(code)
        404 -> NasError.NotFound
        507 -> NasError.InsufficientStorage
        in 300..399 -> NasError.Other("The NAS redirected the request (HTTP $code). Check the address, including the folder name.", code)
        else -> NasError.Other("The NAS answered with an unexpected status (HTTP $code).", code)
    }

    private fun failure(error: NasError?): NasResult.Failure =
        NasResult.Failure(error ?: NasError.Other("Unexpected error"))

    private fun invalidPath(path: String): NasResult.Failure = failure(NasError.Other("Not a valid NAS path: \"$path\"."))

    private fun uniqueName(name: String, nowMillis: Long): String {
        val dot = name.lastIndexOf('.')
        val stamp = " (trashed $nowMillis)"
        return if (dot > 0) name.substring(0, dot) + stamp + name.substring(dot) else name + stamp
    }

    private fun String.toMediaTypeOrNull() = runCatching { toMediaType() }.getOrNull()

    private companion object {
        const val CHECK_TIMEOUT_MS = 3_000L
        const val TRASH_DIR = ".trash"
        val XML = "application/xml; charset=utf-8".toMediaType()
        const val LIST_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/><getcontentlength/></prop></propfind>"
        const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/></prop></propfind>"
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: java.io.IOException) {
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}
