package com.monthbird.app.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The repeat/snooze rules, which is where an alert feature becomes either useful
 * or annoying.
 *
 * Every case here is a way the wall can be wrong in a room full of people: ring
 * forever, ring once into an empty notification shade, ring for something an
 * hour gone, or not ring at all because the process was restarted between the
 * ring and the repeat.
 */
class AlertSequenceTest {

    private val at = Instant.parse("2026-12-05T07:00:00Z")
    private val ring = AlertSequence.Ring(key = "event|Dentist|1765", title = "Dentist", at = at)

    @Test
    fun anIgnoredAlertRepeats() {
        assertEquals(
            Instant.parse("2026-12-05T07:05:00Z"),
            AlertSequence.nextRepeat(ring, repeatMinutes = 5),
        )
    }

    @Test
    fun repeatsStopAfterTheFifth() {
        var current = ring
        var rings = 0
        while (true) {
            val next = AlertSequence.nextRepeat(current, repeatMinutes = 5) ?: break
            current = current.copy(at = next, repeat = current.repeat + 1)
            rings++
        }
        // The original plus five repeats: half an hour of a wall insisting, then
        // silence. An alert that never stops trains a household to ignore it.
        assertEquals(AlertSequence.MAX_REPEATS, rings)
        assertNull(AlertSequence.nextRepeat(current, repeatMinutes = 5))
    }

    @Test
    fun repetitionCanBeTurnedOff() {
        // Zero is a choice, not a missing value: a bedroom wall must be able to
        // ring once and stay quiet.
        assertNull(AlertSequence.nextRepeat(ring, repeatMinutes = 0))
        assertNull(AlertSequence.nextRepeat(ring, repeatMinutes = -5))
    }

    @Test
    fun aRepeatKeepsTheKeySoADismissalCanSilenceIt() {
        val repeat = ring.copy(at = at.plusSeconds(300), repeat = 1)
        assertEquals(ring.key, repeat.key)
    }

    @Test
    fun theKeyIdentifiesTheReminderNotTheRing() {
        // A repeat and its original must share a key, or the receiver cannot tell
        // a stale repeat from a live one.
        val original = AlertSequence.key("Dentist", at, "event")
        val later = AlertSequence.key("Dentist", at, "event")
        assertEquals(original, later)
        // A different event at the same minute is a different reminder.
        assertTrue(original != AlertSequence.key("Dentist", at, "task"))
        assertTrue(original != AlertSequence.key("Dentist", at.plusSeconds(60), "event"))
        // Whitespace around a title is not a different event.
        assertEquals(original, AlertSequence.key("  Dentist  ", at, "event"))
    }

    @Test
    fun snoozingCountsFromNowWhenTheRingIsInThePast() {
        val now = at.plusSeconds(600)
        assertEquals(
            now.plusSeconds(600),
            AlertSequence.snoozedAt(ring, minutes = 10, now = now),
        )
    }

    @Test
    fun snoozingANotYetDueRingCountsFromItsScheduledTime() {
        // Defensive: if the alarm fired early (clock change, inexact window), the
        // snooze must not land before the event.
        val now = at.minusSeconds(120)
        assertEquals(
            at.plusSeconds(600),
            AlertSequence.snoozedAt(ring, minutes = 10, now = now),
        )
    }

    @Test
    fun aSnoozeOfZeroStillWaitsAMinute() {
        // A "snooze" that fires immediately is a dismiss button with a wrong
        // label.
        assertEquals(at.plusSeconds(60), AlertSequence.snoozedAt(ring, minutes = 0, now = at))
    }
}
