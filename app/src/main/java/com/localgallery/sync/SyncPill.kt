package com.localgallery.sync

enum class PillKind { NEUTRAL, BUSY, OK, WARN, ERROR }

/** The button the pill offers, if any. */
enum class PillAction { STOP, RESUME }

/** The one-line sync status shown at the top of the Pictures tab. */
data class SyncPill(
    val text: String,
    val kind: PillKind,
    val action: PillAction? = null,
    /** Tapping it shows the held moves instead of the sync log. */
    val reviewsMoves: Boolean = false,
)

/** The result of the last finished sync, kept across app restarts so the pill is right at launch. */
data class LastSync(val atMillis: Long? = null, val skipped: Int = 0, val notBackedUp: Int = 0, val stopped: Boolean = false)

/** Pure mapping from what sync is doing (and what it last did) to the status pill. */
object SyncPills {
    fun of(state: SyncState, last: LastSync, nowMillis: Long, heldMoves: Int = 0): SyncPill {
        val atRest = state is SyncState.Completed || state == SyncState.Idle && !last.stopped
        if (heldMoves > 0 && atRest) {
            return SyncPill("$heldMoves move(s) waiting for your OK", PillKind.WARN, reviewsMoves = true)
        }
        return forState(state, last, nowMillis)
    }

    private fun forState(state: SyncState, last: LastSync, nowMillis: Long): SyncPill = when (state) {
        SyncState.NotConfigured -> SyncPill("NAS not set up", PillKind.NEUTRAL)
        SyncState.NoFoldersSelected -> SyncPill("No folders chosen to sync", PillKind.NEUTRAL)
        SyncState.Checking -> SyncPill("Checking NAS…", PillKind.BUSY, PillAction.STOP)
        is SyncState.Syncing -> SyncPill("Syncing ${state.progress}", PillKind.BUSY, PillAction.STOP)
        SyncState.Offline -> SyncPill("NAS not reachable", PillKind.WARN)
        is SyncState.Paused -> SyncPill("Paused at ${state.done} of ${state.total} · continues on Wi-Fi", PillKind.WARN)
        is SyncState.Error -> SyncPill("Sync problem: ${state.message}", PillKind.ERROR)
        is SyncState.NasFull -> nasFull(state.remaining)
        is SyncState.Stopped -> stopped(state.done, state.total)
        is SyncState.AwaitingDeleteConfirmation ->
            SyncPill("${state.items.size} delete(s) waiting for your OK", PillKind.WARN)
        is SyncState.Completed -> synced(state.atMillis, state.summary.problems.size, nowMillis)
        SyncState.Idle -> when {
            last.stopped -> stopped(0, 0)
            last.notBackedUp > 0 -> nasFull(last.notBackedUp)
            last.atMillis != null -> synced(last.atMillis, last.skipped, nowMillis)
            else -> SyncPill("Not synced yet", PillKind.NEUTRAL)
        }
    }

    private fun stopped(done: Int, total: Int) = SyncPill(
        if (total > 0) "Sync stopped at $done of $total" else "Sync stopped",
        PillKind.WARN,
        PillAction.RESUME,
    )

    private fun nasFull(remaining: Int) = SyncPill("NAS full · $remaining not backed up", PillKind.WARN)

    private fun synced(atMillis: Long, skipped: Int, nowMillis: Long): SyncPill {
        val text = "Synced ${ago(nowMillis, atMillis)}"
        return if (skipped > 0) SyncPill("$text · $skipped skipped", PillKind.WARN) else SyncPill(text, PillKind.OK)
    }

    fun ago(nowMillis: Long, atMillis: Long): String {
        val minutes = ((nowMillis - atMillis).coerceAtLeast(0)) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} d ago"
        }
    }
}
