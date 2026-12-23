package com.localgallery.sync

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory [RandomAccessSource] that records what was read. */
class ByteArraySource(private val data: ByteArray) : RandomAccessSource {
    var closed = false
    val readRanges = mutableListOf<LongRange>()
    override val size: Long get() = data.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= data.size) return -1
        val count = minOf(length.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, count)
        readRanges += position until position + count
        return count
    }

    override fun close() {
        closed = true
    }
}

class HasherTest {
    private val hasher = Hasher()

    private fun sha256Hex(vararg parts: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256")
        parts.forEach { d.update(it) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sizeBytes(size: Long) = ByteArray(8) { i -> (size ushr (56 - 8 * i)).toByte() }

    private fun content(size: Int) = ByteArray(size) { i -> (i * 31 + 7).toByte() }

    @Test
    fun `fullHash matches the SHA-256 test vectors`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            hasher.fullHash(ByteArrayInputStream("abc".toByteArray())),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            hasher.fullHash(ByteArrayInputStream(ByteArray(0))),
        )
    }

    @Test
    fun `fullHash streams inputs larger than its buffer`() {
        val data = content(300_000)
        assertEquals(sha256Hex(data), hasher.fullHash(ByteArrayInputStream(data)))
    }

    @Test
    fun `fastHash of a small file covers the whole file exactly once`() {
        val data = content(1_000)
        assertEquals(sha256Hex(sizeBytes(1_000), data), hasher.fastHash(ByteArraySource(data)))
    }

    @Test
    fun `fastHash of a file between 64 and 128 KB does not hash any byte twice`() {
        val data = content(100_000) // head and tail would overlap if not guarded
        val source = ByteArraySource(data)
        val expected = sha256Hex(sizeBytes(100_000), data)
        assertEquals(expected, hasher.fastHash(source))
    }

    @Test
    fun `fastHash of a large file reads only head and tail`() {
        val data = content(1_000_000)
        val source = ByteArraySource(data)
        val expected = sha256Hex(
            sizeBytes(1_000_000),
            data.copyOfRange(0, Hasher.EDGE_BYTES),
            data.copyOfRange(1_000_000 - Hasher.EDGE_BYTES, 1_000_000),
        )
        assertEquals(expected, hasher.fastHash(source))
        assertTrue(
            "middle of the file must not be read",
            source.readRanges.none { it.first >= Hasher.EDGE_BYTES && it.last < 1_000_000 - Hasher.EDGE_BYTES },
        )
    }

    @Test
    fun `fastHash changes when size, first byte or last byte change`() {
        val base = content(500_000)
        val baseHash = hasher.fastHash(ByteArraySource(base))

        val longer = base + byteArrayOf(1)
        val firstChanged = base.copyOf().also { it[0] = (it[0] + 1).toByte() }
        val lastChanged = base.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }

        assertNotEquals(baseHash, hasher.fastHash(ByteArraySource(longer)))
        assertNotEquals(baseHash, hasher.fastHash(ByteArraySource(firstChanged)))
        assertNotEquals(baseHash, hasher.fastHash(ByteArraySource(lastChanged)))
    }

    @Test
    fun `fastHash can miss a middle edit but fullHash cannot, which is why deletes need the full hash`() {
        val base = content(500_000)
        val middleChanged = base.copyOf().also { it[250_000] = (it[250_000] + 1).toByte() }

        assertEquals(hasher.fastHash(ByteArraySource(base)), hasher.fastHash(ByteArraySource(middleChanged)))
        assertNotEquals(
            hasher.fullHash(ByteArrayInputStream(base)),
            hasher.fullHash(ByteArrayInputStream(middleChanged)),
        )
    }

    @Test
    fun `identical content gives the same fast hash regardless of file name or path`() {
        val data = content(70_000)
        assertEquals(hasher.fastHash(ByteArraySource(data)), hasher.fastHash(ByteArraySource(data.copyOf())))
    }

    @Test(expected = IOException::class)
    fun `fastHash fails loudly if the file is shorter than reported`() {
        val truncated = object : RandomAccessSource {
            override val size = 10_000L
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int) = -1
            override fun close() {}
        }
        hasher.fastHash(truncated)
    }
}
