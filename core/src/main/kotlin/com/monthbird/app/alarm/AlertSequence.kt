package com.monthbird.app.alarm

import java.time.Instant

/**
 * When an unacknowledged reminder sounds again, and how it stops.
 *
 * This is the only part of the alert feature that has rules worth getting wrong,
 * so it is a pure object with no Android in it: the wall is a kiosk that is
 * always on, which means "ring once and rely on the notification shade" is not a
 * reminder at all — nobody is looking at the shade. The three questions are
 *
 * ```
 * ring, nobody touches it  -> ring again in repeat minutes, up to a cap
 * ring, someone snoozes    -> ring once, at the snoozed time
 * ring, someone dismisses  -> done, and any repeat already armed is ignored
 * ```
 *
 * A repeat is *not* cancelled when it is dismissed; it is *ignored*. The
 * difference matters: cancelling needs the exact PendingIntent that was armed
 * (same request code, same extras) on a platform that matches them by
 * everything, and getting that wrong leaves an alarm that rings for an event
 * dismissed an hour ago. A repeat instead carries the alert's key, and the
 * receiver drops it unless that key is still the active alert — one rule, no
 * bookkeeping, and it degrades correctly when the process was killed in between.
 */
object AlertSequence {

    /**
     * How many times an ignored alert repeats before it gives up.
     *
     * Five at the default five-minute spacing is about half an hour — long
     * enough to catch someone in the shower or on a call, short enough that a
     * wall does not ring all evening for an event that already happened.
     */
    const val MAX_REPEATS = 5

    /** One ring of an alert: what it is, and how many times it has rung. */
    data class Ring(
        /** Stable across repeats; a repeat is dropped unless this is the active key. */
        val key: String,
        val title: String,
        /** When this ring was scheduled, not when it was heard. */
        val at: Instant,
        /** 0 for the original reminder, 1.. for repeats. */
        val repeat: Int = 0,
    )

    /**
     * When to ring again if nobody touched the wall, or null when it has rung
     * enough.
     *
     * [repeatMinutes] of zero means the household turned repetition off: one
     * alert, then silence. That is a legitimate choice — a wall in a bedroom
     * that repeats at 06:00 is not a feature — so it is expressed as "no next
     * ring" rather than a very long interval.
     */
    fun nextRepeat(
        ring: Ring,
        repeatMinutes: Int,
        maxRepeats: Int = MAX_REPEATS,
    ): Instant? {
        if (repeatMinutes <= 0) return null
        if (ring.repeat >= maxRepeats) return null
        return ring.at.plusSeconds(repeatMinutes * 60L)
    }

    /** The next ring after a snooze, counted as a fresh ring rather than a repeat. */
    fun snoozedAt(ring: Ring, minutes: Int, now: Instant): Instant {
        val base = if (now.isAfter(ring.at)) now else ring.at
        return base.plusSeconds(minutes.coerceAtLeast(1) * 60L)
    }

    /**
     * The identity a repeat and an original share.
     *
     * Built from what makes a reminder *that* reminder — title and start — and
     * not from the ring count, so a repeat can ask "is this still ringing?".
     */
    fun key(title: String, startAt: Instant, source: String): String =
        "$source|${title.trim()}|${startAt.epochSecond}"
}
