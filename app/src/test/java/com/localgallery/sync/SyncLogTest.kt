package com.localgallery.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncLogTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000L
    private fun log(capacity: Int = 500, file: File? = null) = SyncLog(capacity, { now++ }, file)

    @Test
    fun `keeps only the newest entries`() {
        val log = log(capacity = 3)
        repeat(5) { log.info("m$it") }
        assertEquals(listOf("m2", "m3", "m4"), log.entries.value.map { it.message })
    }

    @Test
    fun `entries survive a restart, including newlines and tabs`() {
        val file = tmp.newFile("log.txt")
        log(file = file).apply {
            info("first")
            warn("two\nlines\tand a tab and a \\ backslash")
            error("last")
        }
        val reloaded = log(file = file).entries.value
        assertEquals(listOf("first", "two\nlines\tand a tab and a \\ backslash", "last"), reloaded.map { it.message })
        assertEquals(listOf(LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR), reloaded.map { it.level })
    }

    @Test
    fun `the file is trimmed and a restart sees only the newest entries`() {
        val file = tmp.newFile("log.txt")
        val log = log(capacity = 5, file = file)
        repeat(30) { log.info("m$it") }
        assertTrue(file.readLines().size <= 10)
        assertEquals((25..29).map { "m$it" }, log(capacity = 5, file = file).entries.value.map { it.message })
    }

    @Test
    fun `a damaged log file is ignored line by line`() {
        val file = tmp.newFile("log.txt")
        file.writeText("garbage\n1\tINFO\tgood\nx\tINFO\tbad time\n2\tNOPE\tbad level\n")
        assertEquals(listOf("good"), log(file = file).entries.value.map { it.message })
    }

    @Test
    fun `the NAS address, host, user and password never reach the log, the file or Copy`() {
        val file = tmp.newFile("log.txt")
        val log = log(file = file)
        log.setSecrets(listOf("https://nas.example.lan:5006/Photos", "nas.example.lan", "alice01", "hunter2pw", "ab"))
        log.error("Failed to connect to nas.example.lan:5006 as alice01 with hunter2pw")
        log.warn("GET https://nas.example.lan:5006/Photos/DCIM/a.jpg failed")
        log.info("ab stays, it is too short to hide")

        val copied = SyncLog.text(log.entries.value) { it.toString() }
        for (secret in listOf("nas.example.lan", "alice01", "hunter2pw", "https://nas.example.lan:5006/Photos")) {
            assertFalse("$secret in screen/Copy", copied.contains(secret))
            assertFalse("$secret in file", file.readText().contains(secret))
        }
        assertTrue(copied.contains("DCIM/a.jpg"))
        assertTrue(copied.contains("ab stays"))
    }
}
