package com.localgallery.data.local

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.localgallery.sync.RandomAccessSource
import java.io.FileInputStream
import java.io.IOException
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

    /** Emits whenever the system media index changes (photo taken, file added/removed/moved). */
    fun changes(): Flow<Unit>
}

class ContentResolverMediaStoreSource(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MediaStoreSource {

    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun queryAll(): List<ScannedMedia> = withContext(ioDispatcher) {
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
        val selection =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.Files.FileColumns.SIZE} > 0"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )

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
