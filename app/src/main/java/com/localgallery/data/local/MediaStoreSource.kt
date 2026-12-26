package com.localgallery.data.local

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.graphics.Bitmap
import android.util.Size
import com.localgallery.data.FRAME_POSITIONS
import com.localgallery.data.FRAME_SIDE
import com.localgallery.data.Fingerprint
import java.io.File
import android.media.ThumbnailUtils
import android.os.Handler
import android.webkit.MimeTypeMap
import android.os.Looper
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.localgallery.sync.RandomAccessSource
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

/** A photo or video as reported by the system media index. */
data class ScannedMedia(
    val mediaStoreId: Long,
    val displayName: String,
    /** Relative to the storage root with a trailing slash (e.g. `DCIM/Camera/`); empty if unknown. */
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateTakenMillis: Long,
    val lastModifiedMillis: Long,
    val durationMs: Long,
    val isVideo: Boolean,
)

/** Details read from inside a file, for the Details sheet. A field is null when the file does not record it. */
data class MediaMetadata(
    /** As displayed, that is after applying the file's rotation. */
    val width: Int? = null,
    val height: Int? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val aperture: Double? = null,
    val exposureSeconds: Double? = null,
    val iso: Int? = null,
    val focalLengthMm: Double? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

/** What happened when asked to delete a local file. */
sealed interface DeleteResult {
    data object Deleted : DeleteResult

    /** The file was already gone. Same outcome as [Deleted] for sync purposes. */
    data object AlreadyGone : DeleteResult

    /** Android wants the user to approve this delete (the app does not own the file and lacks All Files Access). */
    data object NeedsUserConfirmation : DeleteResult

    data class Failed(val message: String) : DeleteResult
}

/**
 * The only place that talks to Android's `MediaStore`. The repository sees just this interface, so tests
 * can substitute a fake.
 */
interface MediaStoreSource {
    /** Every image and video on all external volumes that the system has indexed. */
    suspend fun queryAll(): List<ScannedMedia>

    /** `content://` URI for displaying, playing or sharing the item. */
    fun uriFor(mediaStoreId: Long, isVideo: Boolean): String

    /** Opens the file for hashing. Caller must close it. Throws [IOException] if it vanished or is unreadable. */
    fun openForHashing(mediaStoreId: Long, isVideo: Boolean): RandomAccessSource

    /** Reads the file's own metadata (EXIF, video header). Throws [IOException] if the file is unreadable. */
    suspend fun readMetadata(mediaStoreId: Long, isVideo: Boolean): MediaMetadata

    /** Emits whenever the system media index changes (photo taken, file added/removed/moved). */
    fun changes(): Flow<Unit>

    /** Streams the file's bytes for upload. Caller must close it. Throws [IOException] if unreadable. */
    fun openForUpload(mediaStoreId: Long, isVideo: Boolean): InputStream

    /**
     * What the item looks like: [FRAME_POSITIONS] frames of a video, or the photo itself, as small grey pictures.
     * Throws [IOException] if it cannot be decoded.
     */
    fun fingerprint(mediaStoreId: Long, isVideo: Boolean, durationMs: Long): Fingerprint

    /** [readMetadata] for a file of the app's own, such as a fetched NAS copy. */
    suspend fun readFileMetadata(file: File, isVideo: Boolean): MediaMetadata

    /** [fingerprint] for a file of the app's own, with its length if it is a video. */
    fun fingerprintFile(file: File, isVideo: Boolean): Pair<Fingerprint, Long>

    /** Whether [openOriginal] returns files exactly as stored. Without this, Android blanks their location data. */
    fun canReadOriginals(): Boolean

    /** Streams the file exactly as stored, for comparing copies. Caller must close it. */
    fun openOriginal(mediaStoreId: Long, isVideo: Boolean): InputStream

    /**
     * Creates a new item at [relativePath]/[displayName] and fills it via [write]. The item stays hidden from other
     * apps until [write] finishes; if it throws, the half-written item is removed. Returns what the system now
     * reports for it, which may carry a different [ScannedMedia.displayName] if the name was already taken.
     * Throws [IllegalArgumentException] if Android does not allow that folder for this kind of media.
     */
    suspend fun createItem(
        relativePath: String,
        displayName: String,
        mimeType: String,
        isVideo: Boolean,
        dateTakenMillis: Long,
        write: suspend (OutputStream) -> Unit,
    ): ScannedMedia

    /** Whether some file, seen by the app or not, already has this name in this folder. */
    fun nameTaken(relativePath: String, displayName: String): Boolean

    /** Moves/renames an existing item without touching its bytes. Throws if not permitted. */
    suspend fun move(mediaStoreId: Long, isVideo: Boolean, relativePath: String, displayName: String)

    suspend fun delete(mediaStoreId: Long, isVideo: Boolean): DeleteResult

    /**
     * A system "allow this app to delete these files" prompt for items [delete] could not remove silently, or null
     * if the platform cannot offer one. The caller launches it and treats RESULT_OK as "all deleted".
     */
    fun deleteRequest(items: List<Pair<Long, Boolean>>): IntentSender?
}

private val ISO_6709 = Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""")

/** Latitude and longitude from a video's location text such as `+37.4220-122.0840/`, or null. */
fun parseIso6709(text: String?): Pair<Double, Double>? {
    val match = ISO_6709.find(text?.trim() ?: return null) ?: return null
    val (latitude, longitude) = match.destructured
    return latitude.toDouble() to longitude.toDouble()
}

class ContentResolverMediaStoreSource(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MediaStoreSource {

    private val appContext: Context = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver

    override suspend fun readMetadata(mediaStoreId: Long, isVideo: Boolean): MediaMetadata = withContext(ioDispatcher) {
        val uri = originalUri(typedUri(mediaStoreId, isVideo))
        try {
            if (isVideo) readVideoMetadata(uri) else readImageMetadata(uri)
        } catch (e: RuntimeException) {
            // Both MediaMetadataRetriever and the resolver report unreadable files with runtime exceptions.
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    /** Android blanks the location in a file unless the original is asked for, which needs its own permission. */
    private fun originalUri(uri: Uri): Uri =
        if (appContext.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            MediaStore.setRequireOriginal(uri)
        } else {
            uri
        }

    private fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw IOException("Cannot open $uri")

    private fun readImageMetadata(uri: Uri): MediaMetadata {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val exif = open(uri).use { ExifInterface(it) }
        val sideways = exif.rotationDegrees % 180 != 0
        val width = bounds.outWidth.takeIf { it > 0 }
        val height = bounds.outHeight.takeIf { it > 0 }
        val position = exif.latLong
        fun number(tag: String) = exif.getAttributeDouble(tag, 0.0).takeIf { it > 0 }
        return MediaMetadata(
            width = if (sideways) height else width,
            height = if (sideways) width else height,
            cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE),
            cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL),
            aperture = number(ExifInterface.TAG_F_NUMBER),
            exposureSeconds = number(ExifInterface.TAG_EXPOSURE_TIME),
            iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 },
            focalLengthMm = number(ExifInterface.TAG_FOCAL_LENGTH),
            latitude = position?.get(0),
            longitude = position?.get(1),
        )
    }

    private fun readVideoMetadata(uri: Uri): MediaMetadata = MediaMetadataRetriever().use { retriever ->
        retriever.setDataSource(appContext, uri)
        fun int(key: Int) = retriever.extractMetadata(key)?.toIntOrNull()
        val width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val sideways = (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0
        val position = parseIso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
        MediaMetadata(
            width = if (sideways) height else width,
            height = if (sideways) width else height,
            latitude = position?.first,
            longitude = position?.second,
        )
    }

    override suspend fun queryAll(): List<ScannedMedia> = query(onlyId = null)

    private suspend fun queryOne(id: Long): ScannedMedia? = query(onlyId = id).firstOrNull()

    private suspend fun query(onlyId: Long?): List<ScannedMedia> = withContext(ioDispatcher) {
        // The Files table gives one id space across images and videos (Images/Video tables can reuse ids).
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_TAKEN,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DURATION,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        var selection =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.Files.FileColumns.SIZE} > 0"
        var args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )
        if (onlyId != null) {
            selection += " AND ${MediaStore.Files.FileColumns._ID} = ?"
            args += onlyId.toString()
        }

        val result = ArrayList<ScannedMedia>()
        val cursor = resolver.query(collection, projection, selection, args, null)
            ?: throw IOException("MediaStore query returned no cursor")
        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val pathCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val takenCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_TAKEN)
            val modCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DURATION)
            val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)

            while (c.moveToNext()) {
                val modifiedMillis = c.longOrZero(modCol) * 1000L // DATE_MODIFIED is in seconds
                val taken = c.longOrZero(takenCol)
                val isVideo = c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                result += ScannedMedia(
                    mediaStoreId = c.getLong(idCol),
                    displayName = c.getString(nameCol) ?: continue,
                    relativePath = c.getString(pathCol).orEmpty(),
                    mimeType = c.getString(mimeCol) ?: if (isVideo) "video/*" else "image/*",
                    sizeBytes = c.getLong(sizeCol),
                    // Spec: EXIF capture time, or the file system timestamp when there is none.
                    dateTakenMillis = if (taken > 0) taken else modifiedMillis,
                    lastModifiedMillis = modifiedMillis,
                    durationMs = c.longOrZero(durCol),
                    isVideo = isVideo,
                )
            }
        }
        result
    }

    override fun uriFor(mediaStoreId: Long, isVideo: Boolean): String = typedUri(mediaStoreId, isVideo).toString()

    override fun openForHashing(mediaStoreId: Long, isVideo: Boolean): RandomAccessSource {
        val pfd = resolver.openFileDescriptor(typedUri(mediaStoreId, isVideo), "r")
            ?: throw IOException("Cannot open media $mediaStoreId")
        return try {
            ChannelSource(FileInputStream(pfd.fileDescriptor), pfd)
        } catch (t: Throwable) {
            pfd.close()
            throw t
        }
    }

    override fun openForUpload(mediaStoreId: Long, isVideo: Boolean): InputStream =
        resolver.openInputStream(typedUri(mediaStoreId, isVideo)) ?: throw IOException("Cannot open media $mediaStoreId")

    override suspend fun readFileMetadata(file: File, isVideo: Boolean): MediaMetadata = withContext(ioDispatcher) {
        try {
            if (isVideo) readVideoMetadata(Uri.fromFile(file)) else readImageMetadata(Uri.fromFile(file))
        } catch (e: RuntimeException) {
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    override fun fingerprintFile(file: File, isVideo: Boolean): Pair<Fingerprint, Long> = try {
        if (isVideo) {
            val duration = MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(appContext, Uri.fromFile(file))
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?: throw IOException("Unknown video length")
            }
            videoFingerprint(Uri.fromFile(file), duration) to duration
        } else {
            val picture = ThumbnailUtils.createImageThumbnail(file, Size(256, 256), null)
            Fingerprint(picture.width.toFloat() / picture.height, listOf(grey(picture))) to 0L
        }
    } catch (e: RuntimeException) {
        throw IOException(e.message ?: e.javaClass.simpleName, e)
    }

    private fun videoFingerprint(uri: Uri, durationMs: Long): Fingerprint = MediaMetadataRetriever().use { retriever ->
        retriever.setDataSource(appContext, uri)
        var aspect = 0f
        val frames = FRAME_POSITIONS.map { position ->
            // The exact frame, not the nearest key frame: two encodings have different key frames.
            val frame = retriever.getFrameAtTime((durationMs * 1000 * position).toLong(), MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw IOException("No frame in $uri")
            aspect = frame.width.toFloat() / frame.height
            grey(frame)
        }
        Fingerprint(aspect, frames)
    }

    override fun fingerprint(mediaStoreId: Long, isVideo: Boolean, durationMs: Long): Fingerprint {
        val uri = typedUri(mediaStoreId, isVideo)
        return try {
            if (isVideo) {
                videoFingerprint(uri, durationMs)
            } else {
                // The system thumbnail is already the right way up.
                val picture = resolver.loadThumbnail(uri, Size(256, 256), null)
                val aspect = picture.width.toFloat() / picture.height
                Fingerprint(aspect, listOf(grey(picture)))
            }
        } catch (e: RuntimeException) {
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    /** Shrinks by halves, which averages the pixels instead of skipping them, then reads the grey levels. */
    private fun grey(source: Bitmap): ByteArray {
        var bitmap = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
        while (bitmap.width >= FRAME_SIDE * 2 && bitmap.height >= FRAME_SIDE * 2) {
            bitmap = Bitmap.createScaledBitmap(bitmap, bitmap.width / 2, bitmap.height / 2, true)
        }
        bitmap = Bitmap.createScaledBitmap(bitmap, FRAME_SIDE, FRAME_SIDE, true)
        val pixels = IntArray(FRAME_SIDE * FRAME_SIDE)
        bitmap.getPixels(pixels, 0, FRAME_SIDE, 0, 0, FRAME_SIDE, FRAME_SIDE)
        return ByteArray(pixels.size) { i ->
            val p = pixels[i]
            (((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000).toByte()
        }
    }

    override fun canReadOriginals(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())

    override fun openOriginal(mediaStoreId: Long, isVideo: Boolean): InputStream =
        open(originalUri(typedUri(mediaStoreId, isVideo)))

    override suspend fun createItem(
        relativePath: String,
        displayName: String,
        mimeType: String,
        isVideo: Boolean,
        dateTakenMillis: Long,
        write: suspend (OutputStream) -> Unit,
    ): ScannedMedia = withContext(ioDispatcher) {
        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                matchingMimeType(displayName, mimeType, MimeTypeMap.getSingleton()::getMimeTypeFromExtension),
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            if (dateTakenMillis > 0) put(MediaStore.MediaColumns.DATE_TAKEN, dateTakenMillis)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Android refused to create $displayName")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot write $displayName")
            out.use { write(it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            // Never leave a half-downloaded, invisible file behind.
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            throw t
        }
        queryOne(ContentUris.parseId(uri)) ?: throw IOException("$displayName was created but could not be read back")
    }

    override fun nameTaken(relativePath: String, displayName: String): Boolean {
        @Suppress("DEPRECATION") // Only to ask whether the path exists, which also covers files MediaStore does not list.
        val onDisk = File(Environment.getExternalStorageDirectory(), relativePath + displayName).exists()
        if (onDisk) return true
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? COLLATE NOCASE AND " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} = ? COLLATE NOCASE"
        return resolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(MediaStore.Files.FileColumns._ID),
            selection,
            arrayOf(relativePath, displayName),
            null,
        )?.use { it.count > 0 } ?: false
    }

    override suspend fun move(mediaStoreId: Long, isVideo: Boolean, relativePath: String, displayName: String) {
        withContext(ioDispatcher) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            }
            val updated = resolver.update(typedUri(mediaStoreId, isVideo), values, null, null)
            if (updated != 1) throw IOException("Android did not move $displayName")
        }
    }

    override suspend fun delete(mediaStoreId: Long, isVideo: Boolean): DeleteResult = withContext(ioDispatcher) {
        try {
            if (resolver.delete(typedUri(mediaStoreId, isVideo), null, null) > 0) DeleteResult.Deleted else DeleteResult.AlreadyGone
        } catch (e: SecurityException) {
            // Not our file and no All Files Access: Android needs the user to approve (createDeleteRequest).
            DeleteResult.NeedsUserConfirmation
        } catch (e: Exception) {
            DeleteResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    override fun deleteRequest(items: List<Pair<Long, Boolean>>): IntentSender? {
        if (items.isEmpty()) return null
        return MediaStore.createDeleteRequest(resolver, items.map { (id, video) -> typedUri(id, video) }).intentSender
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        // Change notifications are sent on the legacy "external" authority paths.
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    private fun typedUri(id: Long, isVideo: Boolean): Uri {
        val base = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        }
        return ContentUris.withAppendedId(base, id)
    }

    private fun Cursor.longOrZero(column: Int): Long = if (isNull(column)) 0L else getLong(column)

    private class ChannelSource(
        private val stream: FileInputStream,
        private val pfd: android.os.ParcelFileDescriptor,
    ) : RandomAccessSource {
        private val channel: FileChannel = stream.channel
        override val size: Long = channel.size()

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
            channel.read(ByteBuffer.wrap(buffer, offset, length), position)

        override fun close() {
            // Closing a read-only descriptor can only fail if it is already closed; nothing to recover.
            try {
                stream.close()
            } catch (_: IOException) {
            }
            try {
                pfd.close()
            } catch (_: IOException) {
            }
        }
    }
}
