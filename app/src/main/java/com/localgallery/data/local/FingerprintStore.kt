package com.localgallery.data.local

import com.localgallery.data.Fingerprint
import java.io.File
import java.io.IOException
import java.util.Base64

/**
 * Remembers fingerprints by content hash, so a file is only examined once: the same content always looks the same.
 * One line per file. [file] is null in tests. A lost or damaged file only means the work is done again.
 */
class FingerprintStore(private val file: File? = null) {
    private val known: MutableMap<String, Fingerprint> by lazy { load() }

    @Synchronized
    fun get(hash: String): Fingerprint? = known[hash]

    @Synchronized
    fun put(hash: String, print: Fingerprint) {
        known[hash] = print
        val encoder = Base64.getEncoder()
        try {
            file?.appendText("$hash\t${print.aspect}\t${print.frames.joinToString(",") { encoder.encodeToString(it) }}\n")
        } catch (e: IOException) {
            // Only a cache: it stays in memory for now and is worked out again next time.
        }
    }

    private fun load(): MutableMap<String, Fingerprint> {
        val result = HashMap<String, Fingerprint>()
        val lines = try {
            file?.takeIf { it.exists() }?.readLines().orEmpty()
        } catch (e: IOException) {
            emptyList()
        }
        val decoder = Base64.getDecoder()
        for (line in lines) {
            val parts = line.split('\t')
            if (parts.size != 3) continue
            val aspect = parts[1].toFloatOrNull() ?: continue
            val frames = try {
                parts[2].split(',').map { decoder.decode(it) }
            } catch (e: IllegalArgumentException) {
                continue // A half-written line.
            }
            if (frames.all { it.size == com.localgallery.data.FRAME_SIDE * com.localgallery.data.FRAME_SIDE }) {
                result[parts[0]] = Fingerprint(aspect, frames)
            }
        }
        return result
    }
}
