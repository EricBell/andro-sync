package com.localgallery.sync

import java.io.Closeable
import java.io.InputStream
import java.security.MessageDigest

/** Positional, read-only view of a file. Lets [Hasher] read the head and tail without scanning the middle. */
interface RandomAccessSource : Closeable {
    val size: Long

    /** Reads up to [length] bytes starting at [position]; returns bytes read, or -1 at end of file. */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/**
 * SHA-256 helpers that define a media item's identity (CLAUDE.md: identity by content hash).
 *
 * - [fullHash]: streaming SHA-256 of the whole file. Authoritative; required before upload/delete.
 * - [fastHash]: SHA-256 over `size || first 64 KB || last 64 KB`. Cheap enough to run on every new file
 *   during a scan. It can collide if two files of the same size differ only in the middle, which is why
 *   the full hash must verify before any destructive action (Milestone 3).
 *
 * Both return lowercase hex.
 */
class Hasher {

    fun fullHash(input: InputStream): String {
        val digest = MessageDigest.getInstance(ALGORITHM)
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHex()
    }

    fun fastHash(source: RandomAccessSource): String {
        val size = source.size
        val digest = MessageDigest.getInstance(ALGORITHM)
        digest.update(size.toBeBytes())

        val headLength = minOf(EDGE_BYTES.toLong(), size)
        digest.readRange(source, start = 0, end = headLength)

        // Tail never overlaps the head, so small files are hashed exactly once, in full.
        val tailStart = maxOf(headLength, size - EDGE_BYTES)
        digest.readRange(source, start = tailStart, end = size)

        return digest.digest().toHex()
    }

    private fun MessageDigest.readRange(source: RandomAccessSource, start: Long, end: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var position = start
        while (position < end) {
            val wanted = minOf(buffer.size.toLong(), end - position).toInt()
            val read = source.read(position, buffer, 0, wanted)
            if (read <= 0) throw java.io.IOException("Unexpected end of file at $position (expected $end)")
            update(buffer, 0, read)
            position += read
        }
    }

    private fun Long.toBeBytes(): ByteArray = ByteArray(8) { i -> (this ushr (56 - 8 * i)).toByte() }

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (b in this) {
            out.append(HEX[(b.toInt() shr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
        }
        return out.toString()
    }

    companion object {
        private const val ALGORITHM = "SHA-256"
        const val EDGE_BYTES = 64 * 1024
        private const val BUFFER_SIZE = 64 * 1024
        private val HEX = "0123456789abcdef".toCharArray()
    }
}
