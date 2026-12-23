package com.localgallery.sync

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(val atMillis: Long, val level: LogLevel, val message: String)

/**
 * The record of what sync did and why anything was skipped, shown on the Sync log screen. The last [capacity]
 * entries are kept; with a [file] they survive an app restart. The NAS address, user name and password are
 * replaced before an entry is stored (see [setSecrets]), so neither the screen, the file nor Copy can reveal them.
 */
class SyncLog(
    private val capacity: Int = 500,
    private val clock: () -> Long = System::currentTimeMillis,
    private val file: File? = null,
) {
    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = state

    private var secrets: List<String> = emptyList()
    private var linesOnDisk = 0

    init {
        file?.let { f ->
            val loaded = try {
                if (f.exists()) f.readLines().mapNotNull(::decode) else emptyList()
            } catch (_: Exception) {
                emptyList() // an unreadable log file must not stop the app; it starts a fresh log
            }
            state.value = loaded.takeLast(capacity)
            linesOnDisk = loaded.size
        }
    }

    /** Text that must never be logged: the NAS address, host, user name and password. Very short values are ignored. */
    @Synchronized
    fun setSecrets(values: Collection<String>) {
        secrets = values.map { it.trim() }.filter { it.length >= MIN_SECRET }.distinct().sortedByDescending { it.length }
    }

    fun info(message: String) = add(LogLevel.INFO, message)
    fun warn(message: String) = add(LogLevel.WARN, message)
    fun error(message: String) = add(LogLevel.ERROR, message)

    @Synchronized
    private fun add(level: LogLevel, message: String) {
        val entry = LogEntry(clock(), level, redact(message))
        state.value = (state.value + entry).takeLast(capacity)
        val f = file ?: return
        try {
            if (linesOnDisk >= capacity * 2) {
                f.writeText(state.value.joinToString("") { encode(it) + "\n" })
                linesOnDisk = state.value.size
            } else {
                f.appendText(encode(entry) + "\n")
                linesOnDisk++
            }
        } catch (_: Exception) {
            // Disk trouble must not break syncing; the entry is still in memory for this session.
        }
    }

    private fun redact(message: String): String = secrets.fold(message) { text, secret -> text.replace(secret, HIDDEN) }

    companion object {
        private const val MIN_SECRET = 4
        const val HIDDEN = "[hidden]"

        /** One line per entry, for the screen's Copy button. */
        fun text(entries: List<LogEntry>, formatTime: (Long) -> String): String =
            entries.joinToString("\n") { "${formatTime(it.atMillis)} ${it.level.name.padEnd(5)} ${it.message}" }

        private fun encode(e: LogEntry) = "${e.atMillis}\t${e.level.name}\t" +
            e.message.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t").replace("\r", "")

        private fun decode(line: String): LogEntry? {
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3) return null
            val at = parts[0].toLongOrNull() ?: return null
            val level = LogLevel.entries.firstOrNull { it.name == parts[1] } ?: return null
            val message = buildString {
                var i = 0
                val m = parts[2]
                while (i < m.length) {
                    if (m[i] == '\\' && i + 1 < m.length) {
                        append(if (m[i + 1] == 'n') '\n' else if (m[i + 1] == 't') '\t' else m[i + 1])
                        i += 2
                    } else {
                        append(m[i])
                        i++
                    }
                }
            }
            return LogEntry(at, level, message)
        }
    }
}
