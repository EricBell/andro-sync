package com.localgallery.sync

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPillTest {
    @Test
    fun `held moves are shown once a sync is at rest, and tapping reviews them`() {
        val waiting = SyncPills.of(SyncState.Idle, LastSync(atMillis = 0), 0, heldMoves = 12)
        assertEquals("12 move(s) waiting for your OK", waiting.text)
        assertTrue(waiting.reviewsMoves)

        assertFalse(SyncPills.of(SyncState.Checking, LastSync(), 0, heldMoves = 12).reviewsMoves)
        assertFalse(SyncPills.of(SyncState.Idle, LastSync(stopped = true), 0, heldMoves = 12).reviewsMoves)
    }

    private val now = 10_000_000L
    private val none = LastSync()

    private fun pill(state: SyncState, last: LastSync = none) = SyncPills.of(state, last, now)

    @Test
    fun `setup states are neutral`() {
        assertEquals(SyncPill("NAS not set up", PillKind.NEUTRAL), pill(SyncState.NotConfigured))
        assertEquals(SyncPill("No folders chosen to sync", PillKind.NEUTRAL), pill(SyncState.NoFoldersSelected))
        assertEquals(SyncPill("Not synced yet", PillKind.NEUTRAL), pill(SyncState.Idle))
    }

    @Test
    fun `running states are busy`() {
        assertEquals(SyncPill("Checking NAS…", PillKind.BUSY, PillAction.STOP), pill(SyncState.Checking))
        assertEquals(SyncPill("Syncing 12 of 340", PillKind.BUSY, PillAction.STOP), pill(SyncState.Syncing(12, 340, "x")))
    }

    @Test
    fun `offline and paused warn`() {
        assertEquals(SyncPill("NAS not reachable", PillKind.WARN), pill(SyncState.Offline))
        assertEquals(
            SyncPill("Paused at 12 of 340 · continues on Wi-Fi", PillKind.WARN),
            pill(SyncState.Paused(12, 340)),
        )
    }

    @Test
    fun `error carries its reason`() {
        assertEquals(SyncPill("Sync problem: bad password", PillKind.ERROR), pill(SyncState.Error("bad password")))
    }

    @Test
    fun `full NAS says how many are not backed up, live or remembered`() {
        val expected = SyncPill("NAS full · 7 not backed up", PillKind.WARN)
        assertEquals(expected, pill(SyncState.NasFull(uploaded = 2, remaining = 7)))
        assertEquals(expected, pill(SyncState.Idle, LastSync(atMillis = now, notBackedUp = 7)))
    }

    @Test
    fun `delete confirmation is a warning`() {
        val held = List(3) { PendingDelete("h$it", "n$it", "DCIM/", DeleteDirection.LOCAL) }
        assertEquals(SyncPill("3 delete(s) waiting for your OK", PillKind.WARN), pill(SyncState.AwaitingDeleteConfirmation(held)))
    }

    @Test
    fun `completed shows how long ago, and skipped items`() {
        val clean = SyncState.Completed(SyncSummary(), now - 5 * 60_000)
        assertEquals(SyncPill("Synced 5 min ago", PillKind.OK), pill(clean))
        val skipped = SyncState.Completed(SyncSummary(problems = listOf("a", "b", "c")), now)
        assertEquals(SyncPill("Synced just now · 3 skipped", PillKind.WARN), pill(skipped))
    }

    @Test
    fun `idle after a restart uses the remembered result`() {
        assertEquals(SyncPill("Synced 2 h ago", PillKind.OK), pill(SyncState.Idle, LastSync(now - 2 * 3_600_000)))
        assertEquals(
            SyncPill("Synced 3 d ago · 1 skipped", PillKind.WARN),
            pill(SyncState.Idle, LastSync(now - 3 * 86_400_000L, skipped = 1)),
        )
    }

    @Test
    fun `a stopped sync offers Resume, live or remembered`() {
        assertEquals(SyncPill("Sync stopped at 12 of 340", PillKind.WARN, PillAction.RESUME), pill(SyncState.Stopped(12, 340)))
        assertEquals(SyncPill("Sync stopped", PillKind.WARN, PillAction.RESUME), pill(SyncState.Idle, LastSync(stopped = true)))
    }
}
