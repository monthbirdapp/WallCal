package com.monthbird.app.hub.policy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Idempotency and conflict detection.
 *
 * Both mechanisms exist because a LAN phone retries: a lost response is
 * indistinguishable from a lost request. Getting this wrong either applies an
 * edit twice or silently discards someone else's change, and neither shows up
 * until two people edit at once.
 */
class WriteGateTest {

    private fun check(opId: String?, baseRev: Long, current: Long, seen: Set<String>) =
        WriteGateKeeper.check(
            intent = WriteIntent(opId, baseRev),
            currentRevision = current,
            alreadySeen = { it in seen },
        )

    @Test
    fun firstAttemptProceeds() {
        val gate = check("op-1", 0, current = 5, seen = emptySet())
        assertEquals(WriteGate.Proceed("op-1"), gate)
    }

    @Test
    fun replayOfASeenOpIsADuplicateThatDoesNotApply() {
        val gate = check("op-1", 0, current = 7, seen = setOf("op-1"))
        assertEquals(WriteGate.Duplicate(7), gate)
    }

    @Test
    fun replayReportsTheCurrentRevisionNotTheOriginal() {
        // The caller only needs "this already happened, here is where we are";
        // it does not need the revision its first attempt produced.
        val gate = check("op-1", 0, current = 12, seen = setOf("op-1"))
        assertEquals(WriteGate.Duplicate(12), gate)
    }

    @Test
    fun staleBaseRevIsAConflictCarryingTheCurrentRevision() {
        val gate = check("op-2", baseRev = 4, current = 9, seen = emptySet())
        assertEquals(WriteGate.Conflict(9), gate)
    }

    @Test
    fun matchingBaseRevProceeds() {
        val gate = check("op-3", baseRev = 9, current = 9, seen = emptySet())
        assertEquals(WriteGate.Proceed("op-3"), gate)
    }

    @Test
    fun zeroBaseRevMeansLastWriteWins() {
        // Data-plane writes omit base_rev; an event edit must not 409 just
        // because somebody else touched an unrelated calendar.
        val gate = check(null, baseRev = 0, current = 42, seen = emptySet())
        assertEquals(WriteGate.Proceed(null), gate)
    }

    @Test
    fun duplicateWinsOverConflict() {
        // A retried op that was applied long ago must be treated as the same
        // write, not as a stale decision. Otherwise a retry after the world
        // moved on would surface a conflict for work already done.
        val gate = check("op-1", baseRev = 1, current = 99, seen = setOf("op-1"))
        assertEquals(WriteGate.Duplicate(99), gate)
    }

    @Test
    fun blankOpIdIsTreatedAsAbsent() {
        val gate = check("  ", baseRev = 0, current = 1, seen = setOf("  "))
        assertEquals(WriteGate.Proceed(null), gate)
        assertTrue(gate is WriteGate.Proceed)
    }

    @Test
    fun negativeBaseRevIsTreatedAsAbsent() {
        val gate = check("op-4", baseRev = -3, current = 8, seen = emptySet())
        assertEquals(WriteGate.Proceed("op-4"), gate)
    }
}
