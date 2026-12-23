package com.localgallery.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** One media item as recorded in the NAS manifest (CLAUDE.md "Database & Manifest Contract"). */
@Serializable
data class ManifestItem(
    /** Folder relative to the sync root with a trailing slash, e.g. `DCIM/Camera/`. */
    val relativePath: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateTakenMillis: Long,
    val updatedAtMillis: Long,
    val isDeleted: Boolean = false,
    /** Full-file SHA-256 (lowercase hex), recorded at upload so a download can be verified byte for byte. */
    val sha256: String? = null,
) {
    /** Where the file lives on the NAS (or, once deleted, under `.trash/`). */
    val remotePath: String get() = relativePath + displayName
}

/** `.gallery_index/manifest.json`: the NAS-side index every device reconciles against. */
@Serializable
data class ManifestDto(
    val revision: Long = 0,
    val updatedAtMillis: Long = 0,
    /** Keyed by content hash. */
    val items: Map<String, ManifestItem> = emptyMap(),
)

object ManifestCodec {
    const val DIRECTORY = ".gallery_index/"
    const val PATH = ".gallery_index/manifest.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(manifest: ManifestDto): ByteArray = json.encodeToString(ManifestDto.serializer(), manifest).toByteArray()

    /** Throws [SerializationException] if the text is not a valid manifest; callers must not treat that as "empty". */
    fun decode(bytes: ByteArray): ManifestDto = json.decodeFromString(ManifestDto.serializer(), bytes.decodeToString())
}
