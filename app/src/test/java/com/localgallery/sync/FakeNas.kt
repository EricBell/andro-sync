package com.localgallery.sync

import com.localgallery.data.remote.ManifestCodec
import com.localgallery.data.remote.ManifestDto
import com.localgallery.data.remote.NasClient
import com.localgallery.data.remote.NasEntry
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.NasResult
import com.localgallery.data.remote.NasUpload
import java.io.OutputStream
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred

/** In-memory NAS that records every call, so tests can assert what sync did (and did not) do. */
class FakeNas : NasClient {
    val files = LinkedHashMap<String, ByteArray>()
    var reachable = true

    val puts = mutableListOf<String>()
    val gets = mutableListOf<String>()
    val moves = mutableListOf<String>()
    val trashes = mutableListOf<String>()

    /** Runs just before every manifest write, to simulate another device writing at the same moment. */
    var beforeManifestPut: (() -> Unit)? = null

    /** Runs on every media upload, to simulate another device changing the manifest mid-sync. */
    var onMediaPut: (() -> Unit)? = null

    /** Fail uploads of media (not the manifest) with this error. */
    var failMediaPutWith: NasError? = null

    /** The NAS accepts this many media uploads, then answers "out of space" to the rest. Null means unlimited. */
    var roomForMediaPuts: Int? = null
    private var acceptedMediaPuts = 0

    /** Refuse writes of the sync index as "out of space". */
    var manifestFull = false

    /** Runs when [failMediaPutWith] makes an upload fail, e.g. to take the NAS offline at that moment. */
    var onMediaPutFailed: (() -> Unit)? = null

    /** Go offline after this many successful media transfers. */
    var dropAfterTransfers: Int? = null

    /** Go offline after this many successful moves. */
    var dropAfterMoves: Int? = null

    /** A media transfer of this path never finishes. An upload leaves its first [partialBytes] behind first. */
    var hangOn: String? = null

    /** Like [hangOn], for every media upload. */
    var hangAllUploads = false

    /** Holds each media upload here until it completes, to have several in flight. */
    var uploadGate: CompletableDeferred<Unit>? = null
    var uploadsInFlight = 0
    var mostUploadsInFlight = 0
    var uploadsStarted = 0
    var partialBytes = 0
    private var transfers = 0

    val mediaPuts: List<String> get() = puts.filter { it != ManifestCodec.PATH }
    val mediaGets: List<String> get() = gets.filter { it != ManifestCodec.PATH }

    var manifest: ManifestDto
        get() = files[ManifestCodec.PATH]?.let(ManifestCodec::decode) ?: ManifestDto()
        set(value) {
            files[ManifestCodec.PATH] = ManifestCodec.encode(value)
        }

    private fun offline() = NasResult.Failure(NasError.Unreachable("offline"))

    private fun countTransfer() {
        transfers++
        if (dropAfterTransfers != null && transfers >= dropAfterTransfers!!) reachable = false
    }

    override suspend fun checkConnection(): NasResult<Unit> =
        if (reachable) NasResult.Success(Unit) else offline()

    override suspend fun ensureDirectory(relativeDir: String): NasResult<Unit> =
        if (reachable) NasResult.Success(Unit) else offline()

    override suspend fun putFile(relativePath: String, upload: NasUpload, overwrite: Boolean): NasResult<Unit> {
        if (!reachable) return offline()
        val isManifest = relativePath == ManifestCodec.PATH
        if (!isManifest) {
            uploadsStarted++
            mostUploadsInFlight = maxOf(mostUploadsInFlight, ++uploadsInFlight)
            try {
                uploadGate?.await()
                if (relativePath == hangOn || hangAllUploads) {
                    if (partialBytes > 0) files[relativePath] = upload.open().use { it.readBytes() }.copyOf(partialBytes)
                    awaitCancellation()
                }
            } finally {
                uploadsInFlight--
            }
        }
        if (!isManifest) failMediaPutWith?.let { onMediaPutFailed?.invoke(); return NasResult.Failure(it) }
        if (!isManifest) roomForMediaPuts?.let { if (acceptedMediaPuts >= it) return NasResult.Failure(NasError.InsufficientStorage) }
        if (isManifest && manifestFull) return NasResult.Failure(NasError.InsufficientStorage)
        if (isManifest) beforeManifestPut?.invoke()
        if (!isManifest) onMediaPut?.invoke()
        if (!overwrite && relativePath in files) return NasResult.Failure(NasError.Other("exists", 412))
        files[relativePath] = upload.open().use { it.readBytes() }
        puts += relativePath
        if (!isManifest) { acceptedMediaPuts++; countTransfer() }
        return NasResult.Success(Unit)
    }

    override suspend fun getFile(relativePath: String, sink: OutputStream): NasResult<Long> {
        if (!reachable) return offline()
        val bytes = files[relativePath] ?: return NasResult.Failure(NasError.NotFound)
        if (relativePath == hangOn) awaitCancellation()
        gets += relativePath
        sink.write(bytes)
        if (relativePath != ManifestCodec.PATH) countTransfer()
        return NasResult.Success(bytes.size.toLong())
    }

    override suspend fun moveFile(from: String, to: String): NasResult<Unit> {
        if (!reachable) return offline()
        val bytes = files[from] ?: return NasResult.Failure(NasError.NotFound)
        if (to in files) return NasResult.Failure(NasError.Other("exists", 412))
        files.remove(from)
        files[to] = bytes
        moves += "$from -> $to"
        if (moves.size == dropAfterMoves) reachable = false
        return NasResult.Success(Unit)
    }

    override suspend fun listFiles(relativeDir: String): NasResult<List<NasEntry>> {
        if (!reachable) return offline()
        val prefix = relativeDir
        val below = files.keys.filter { it.startsWith(prefix) && it != prefix }
        if (below.isEmpty() && prefix.isNotEmpty()) return NasResult.Failure(NasError.NotFound)
        val entries = LinkedHashMap<String, NasEntry>()
        for (key in below) {
            val rest = key.removePrefix(prefix)
            val slash = rest.indexOf('/')
            if (slash < 0) entries[prefix + rest] = NasEntry(prefix + rest, false, files.getValue(key).size.toLong())
            else entries[prefix + rest.substring(0, slash + 1)] = NasEntry(prefix + rest.substring(0, slash + 1), true, 0)
        }
        return NasResult.Success(entries.values.toList())
    }

    override suspend fun trashFile(relativePath: String): NasResult<Unit> {
        if (!reachable) return offline()
        val bytes = files.remove(relativePath) ?: return NasResult.Failure(NasError.NotFound)
        files[".trash/$relativePath"] = bytes
        trashes += relativePath
        return NasResult.Success(Unit)
    }

}
