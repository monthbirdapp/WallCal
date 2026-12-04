package com.monthbird.app.calendar

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * How far one day is from another, phrased for a wall read from across a room.
 *
 * A separate pure function rather than arithmetic in the composable because the
 * interesting cases are not subtraction: a date in the past, a date in the
 * future, today, and the day either side of a daylight-saving transition.
 * `ChronoUnit.DAYS.between` on `LocalDate` is calendar-correct by construction
 * (a LocalDate is a date, with no time and no zone, so DST cannot shift it),
 * which is exactly why the value must not be computed from `Instant` or an
 * epoch-millisecond difference divided by 86_400_000 — that version reports an
 * off-by-one day for every date after a spring-forward.
 *
 * The wall has three readings that a countdown badge can carry:
 *
 *  - **past** — "3 days ago": a birthday last week, a deadline missed.
 *  - **today** — the day itself, including when it is the selected day.
 *  - **future** — "in 16 days": the common case, and the only one the old
 *    implementation supported.
 */
object DayDistance {

    /** Signed distance in whole days, negative when [to] is before [from]. */
    fun between(from: LocalDate, to: LocalDate): Long =
        ChronoUnit.DAYS.between(from, to)

    /**
     * A reading for display.
     *
     * [days] is always non-negative; [direction] says which way. Keeping them
     * separate stops every caller from re-deriving the sign and, more usefully,
     * stops a caller from rendering "-3" when it meant "3 days ago".
     */
    data class Reading(val direction: Direction, val days: Long) {
        val isToday: Boolean get() = direction == Direction.TODAY
    }

    enum class Direction { PAST, TODAY, FUTURE }

    fun read(from: LocalDate, to: LocalDate): Reading {
        val d = between(from, to)
        return when {
            d == 0L -> Reading(Direction.TODAY, 0)
            d > 0L -> Reading(Direction.FUTURE, d)
            else -> Reading(Direction.PAST, -d)
        }
    }

    /**
     * The next anniversary of [date] on or after [today].
     *
     * Used for yearly events: a birthday stored as 1990-03-05 is only interesting
     * as "the next 03-05". Leap days are the case worth stating — a 29 February
     * anniversary observed in a non-leap year has no 29 February to land on, so
     * it is clamped to 28 February rather than skipped or rolled into March,
     * which is what `YearMonth.atDay` would need care to do and what a person
     * would say if asked.
     */
    fun nextAnniversary(date: LocalDate, today: LocalDate): LocalDate {
        fun anniversaryIn(year: Int): LocalDate {
            val len = java.time.YearMonth.of(year, date.month).lengthOfMonth()
            return date.withYear(year).withDayOfMonth(date.dayOfMonth.coerceAtMost(len))
        }
        val thisYear = anniversaryIn(today.year)
        return if (thisYear.isBefore(today)) anniversaryIn(today.year + 1) else thisYear
    }
}
