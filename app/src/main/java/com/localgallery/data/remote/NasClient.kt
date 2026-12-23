package com.localgallery.data.remote

import java.io.InputStream
import java.io.OutputStream

/** Why a NAS operation failed. Each kind maps to a distinct, human-readable message in the UI. */
sealed interface NasError {
    /** Nothing answered at that address (wrong host/port, NAS off, not on the home network). */
    data class Unreachable(val detail: String?) : NasError

    /** The server answered but did not answer in time. */
    data object Timeout : NasError

    /** 401, or 403 on the base folder: wrong user name/password, or no WebDAV permission. */
    data class Unauthorized(val httpCode: Int) : NasError

    /** 404: the configured folder does not exist on the NAS. */
    data object NotFound : NasError

    /**
     * The HTTPS certificate is not trusted. [certificate] is what the server presented. [pinChanged] is true when
     * the user had trusted a different certificate before, i.e. the server's certificate changed.
     */
    data class UntrustedCertificate(val certificate: CertificateInfo, val pinChanged: Boolean = false) : NasError

    /** The URL is plain `http://` and the user has not allowed unencrypted connections. */
    data object CleartextNotAllowed : NasError

    /** 507: the NAS has no space left (or the user's quota on it is used up). */
    data object InsufficientStorage : NasError

    /** Anything else (unexpected status, malformed path, TLS problem that is not about trust). */
    data class Other(val message: String, val httpCode: Int? = null) : NasError
}

/** What the server's certificate looks like, for the "trust this certificate" prompt. */
data class CertificateInfo(
    /** Upper-case, colon-separated SHA-256 of the DER-encoded certificate. */
    val sha256: String,
    val subject: String,
    val notBeforeMillis: Long,
    val notAfterMillis: Long,
    val expired: Boolean,
    val selfSigned: Boolean,
)

sealed interface NasResult<out T> {
    data class Success<T>(val value: T) : NasResult<T>
    data class Failure(val error: NasError) : NasResult<Nothing>
}

/** One item in a NAS folder listing. [path] is relative to the sync root; folders end with `/`. */
data class NasEntry(val path: String, val isDirectory: Boolean, val sizeBytes: Long) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
}

/** A file to upload, streamed from [open] so large videos are never buffered in memory. */
class NasUpload(val length: Long, val mimeType: String, val open: () -> InputStream)

/**
 * Everything the sync engine needs from the NAS. Paths are relative to the configured sync root, use `/`, and
 * never start with `/` or contain `..`. Directory paths end with `/`. Implementations never hard-delete media
 * (CLAUDE.md safety rule 4): removal is [trashFile], which moves the file into `.trash/`.
 */
interface NasClient {
    /** Cheap, read-only reachability and credentials check (3 second budget). Creates nothing. */
    suspend fun checkConnection(): NasResult<Unit>

    /** Creates [relativeDir] and any missing parents. Succeeds if it already exists. */
    suspend fun ensureDirectory(relativeDir: String): NasResult<Unit>

    /**
     * Uploads [upload] to [relativePath], creating missing parent folders. By default asks the server not to
     * overwrite an existing file (media is never replaced); only the sync manifest passes [overwrite] = true.
     */
    suspend fun putFile(relativePath: String, upload: NasUpload, overwrite: Boolean = false): NasResult<Unit>

    /** Streams the file into [sink] (not closed) and returns the number of bytes written. */
    suspend fun getFile(relativePath: String, sink: OutputStream): NasResult<Long>

    /** Renames/moves a file on the NAS without transferring its bytes. Fails if [to] already exists. */
    suspend fun moveFile(from: String, to: String): NasResult<Unit>

    /** Soft delete: moves the file to `.trash/{relativePath}`. */
    suspend fun trashFile(relativePath: String): NasResult<Unit>

    /**
     * Lists what is directly inside [relativeDir] (`""` is the sync root). Read-only. A folder that does not exist
     * is [NasError.NotFound].
     */
    suspend fun listFiles(relativeDir: String): NasResult<List<NasEntry>>
}
