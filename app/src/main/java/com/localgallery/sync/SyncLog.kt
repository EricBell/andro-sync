package com.localgallery.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(val atMillis: Long, val level: LogLevel, val message: String)

/**
 * In-memory ring buffer of what sync did and why anything was skipped. Milestone 5 shows it on a screen; for now
 * it keeps every failure visible instead of swallowed (CLAUDE.md "Code quality").
 */
class SyncLog(private val capacity: Int = 500, private val clock: () -> Long = System::currentTimeMillis) {
    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = state

    fun info(message: String) = add(LogLevel.INFO, message)
    fun warn(message: String) = add(LogLevel.WARN, message)
    fun error(message: String) = add(LogLevel.ERROR, message)

    private fun add(level: LogLevel, message: String) {
        val entry = LogEntry(clock(), level, message)
        state.update { (it + entry).takeLast(capacity) }
    }
}
