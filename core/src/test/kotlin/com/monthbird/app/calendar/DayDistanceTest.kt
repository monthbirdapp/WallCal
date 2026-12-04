package com.monthbird.app.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DayDistanceTest {

    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)

    @Test
    fun todayIsToday() {
        val r = DayDistance.read(d(2026, 12, 4), d(2026, 12, 4))
        assertEquals(DayDistance.Direction.TODAY, r.direction)
        assertEquals(0L, r.days)
        assertTrue(r.isToday)
    }

    @Test
    fun futureCountsForward() {
        val r = DayDistance.read(d(2026, 12, 4), d(2026, 12, 20))
        assertEquals(DayDistance.Direction.FUTURE, r.direction)
        assertEquals(16L, r.days)
    }

    @Test
    fun pastCountsBackWithoutANegativeNumber() {
        val r = DayDistance.read(d(2026, 12, 4), d(2026, 11, 30))
        assertEquals(DayDistance.Direction.PAST, r.direction)
        // The sign lives in the direction; a caller rendering "3 天前" must not
        // have to strip a minus.
        assertEquals(4L, r.days)
    }

    @Test
    fun acrossAYearBoundary() {
        val r = DayDistance.read(d(2026, 12, 31), d(2027, 1, 1))
        assertEquals(DayDistance.Direction.FUTURE, r.direction)
        assertEquals(1L, r.days)
    }

    @Test
    fun leapDayIsOneDayInALeapYear() {
        val r = DayDistance.read(d(2024, 2, 28), d(2024, 2, 29))
        assertEquals(1L, r.days)
        assertEquals(2L, DayDistance.between(d(2024, 2, 28), d(2024, 3, 1)))
    }

    /**
     * The case that makes epoch arithmetic wrong.
     *
     * Between 28 March and 30 March 2027 in a Europe zone is 47 hours, not 48.
     * A millisecond difference divided by 86_400_000 reports 1 day; a LocalDate
     * difference reports 2, which is what a wall showing dates must say.
     */
    @Test
    fun aSpringForwardDayIsStillOneCalendarDay() {
        assertEquals(2L, DayDistance.between(d(2027, 3, 28), d(2027, 3, 30)))
        // And an autumn fall-back is not two.
        assertEquals(1L, DayDistance.between(d(2027, 10, 31), d(2027, 11, 1)))
    }

    @Test
    fun nextAnniversaryLaterThisYear() {
        assertEquals(
            d(2026, 3, 5),
            DayDistance.nextAnniversary(d(1990, 3, 5), d(2026, 1, 20)),
        )
    }

    @Test
    fun nextAnniversaryRollsToNextYearWhenTodayIsPast() {
        assertEquals(
            d(2027, 3, 5),
            DayDistance.nextAnniversary(d(1990, 3, 5), d(2026, 12, 4)),
        )
    }

    @Test
    fun nextAnniversaryTodayIsToday() {
        assertEquals(
            d(2026, 3, 5),
            DayDistance.nextAnniversary(d(1990, 3, 5), d(2026, 3, 5)),
        )
    }

    /** A 29 February anniversary has no 29 February in a common year. */
    @Test
    fun aLeapDayAnniversaryClampsRatherThanSkippingAYear() {
        assertEquals(
            d(2027, 2, 28),
            DayDistance.nextAnniversary(d(1992, 2, 29), d(2026, 6, 1)),
        )
        // In a leap year it lands on the real date.
        assertEquals(
            d(2028, 2, 29),
            DayDistance.nextAnniversary(d(1992, 2, 29), d(2028, 1, 1)),
        )
    }
}
