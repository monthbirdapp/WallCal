package com.monthbird.app.checklist

import com.monthbird.app.ics.OccurrenceTask
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How much time a record was given, and what that draws.
 *
 * The rule this file exists to protect is that "when" has three answers and they
 * are all the *same record*: no day (a list), a day (a task), a day plus an hour
 * (a task with a slot). Every assertion here is about that boundary, because the
 * failure mode if it slips is a second store of tasks that disagrees with the
 * lists.
 */
class ChecklistOccurrenceTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val dec = LocalDate.of(2026, 12, 5)

    private fun shop(vararg texts: String) = Checklist(
        id = "shopping",
        title = "买菜",
        items = texts.mapIndexed { i, t -> Item(id = "i$i", text = t) },
    )

    // ---- the three readings -------------------------------------------------

    @Test
    fun `an undated list puts nothing on the calendar`() {
        val out = ChecklistOccurrences.occurrencesBetween(
            listOf(shop("牛奶")), dec.minusDays(1), dec.plusDays(2), zone,
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `a dated list is an all-day task on that day`() {
        val list = shop("牛奶", "鸡蛋").scheduledFor(dec)
        val out = ChecklistOccurrences.occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)

        val occ = out.single()
        assertTrue(occ.allDay)
        assertTrue(occ.isTask)
        assertEquals(OccurrenceTask.KIND, occ.localKind)
        assertEquals(dec, occ.day)
        assertNull(occ.startInstant)
    }

    @Test
    fun `a reminder stays all-day but carries the minute`() {
        // "put the bins out, remind me at 09:00" occupies no slot. Drawing a
        // block would claim an hour the household did not ask to hold.
        val list = shop("倒垃圾").scheduledFor(dec).withReminder(9 * 60)
        val occ = ChecklistOccurrences
            .occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)
            .single()

        assertTrue(occ.allDay)
        assertEquals(9 * 60, occ.taskRemindMinute)
        assertNull(occ.startInstant)
        assertTrue(list.isReminderOnly)
    }

    @Test
    fun `a start minute makes a timed task with an end`() {
        val list = shop("采购").scheduledFor(dec).withSlot(start = 9 * 60, durationMinutes = 90)
        val occ = ChecklistOccurrences
            .occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)
            .single()

        assertFalse(occ.allDay)
        assertTrue(occ.isTask)
        assertNotNull(occ.startInstant)
        assertNotNull(occ.endInstant)
        assertEquals(90L * 60, occ.endInstant.epochSecond - occ.startInstant.epochSecond)
        // The reminder field stays empty: a slot is not a reminder, and folding
        // the two would make every block also claim a ping.
        assertNull(occ.taskRemindMinute)
        assertTrue(list.hasSlot)
    }

    @Test
    fun `a slot refuses to exist without a day`() {
        // Inventing "today" would move the record behind the user's back, so the
        // pure model refuses the edit instead.
        val plain = shop("牛奶")
        assertEquals(plain, plain.withSlot(9 * 60))
    }

    @Test
    fun `clearing the day clears the slot and the reminder`() {
        val task = shop("采购").scheduledFor(dec).withSlot(9 * 60).withReminder(8 * 60)
        val back = task.scheduledFor(null)
        assertNull(back.startMinute)
        assertNull(back.remindMinute)
        assertFalse(back.isTask)
    }

    // ---- progress and completion -------------------------------------------

    @Test
    fun `a task carries its progress`() {
        val list = shop("a", "b", "c").scheduledFor(dec).toggling("i0")
        val occ = ChecklistOccurrences
            .occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)
            .single()
        assertEquals(1, occ.taskDoneCount)
        assertEquals(3, occ.taskTotal)
        assertEquals("1/3", occ.taskProgress)
    }

    @Test
    fun `a closed task leaves the calendar`() {
        val closed = shop("a").scheduledFor(dec).finishing(true)
        assertTrue(
            ChecklistOccurrences.occurrencesBetween(listOf(closed), dec, dec.plusDays(1), zone)
                .isEmpty()
        )
    }

    @Test
    fun `a fully ticked task stays until it is closed`() {
        // Ticking the last box is not a decision to clear the wall. Someone may
        // still look up on the way out to see that Saturday's job was done.
        val ticked = shop("a").scheduledFor(dec).toggling("i0")
        assertTrue(ticked.allDone)
        assertEquals(
            1,
            ChecklistOccurrences.occurrencesBetween(listOf(ticked), dec, dec.plusDays(1), zone).size,
        )
    }

    @Test
    fun `an assignment does not change placement and is not a raw fingerprint`() {
        val list = shop("a").scheduledFor(dec).assignedTo("dad")
        val occ = ChecklistOccurrences
            .occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)
            .single()
        // Where it sits is the date's business; an owner does not move it.
        assertEquals(dec, occ.day)
        // The fingerprint must not leak into anything a person reads: it used to
        // land in `description`, so the detail sheet showed a hash as "Notes".
        assertFalse(occ.description.contains("dad"))
        assertTrue(occ.taskAssigneeName.isEmpty())
    }

    @Test
    fun `a description carries only the progress`() {
        val list = shop("a", "b").scheduledFor(dec).toggling("i0")
        val occ = ChecklistOccurrences
            .occurrencesBetween(listOf(list), dec, dec.plusDays(1), zone)
            .single()
        assertEquals("1 / 2", occ.description)
    }

    // ---- window ------------------------------------------------------------

    @Test
    fun `the month window reaches into the neighbouring days`() {
        // The grid draws the tail of November in the December view. A task
        // there that popped in only after paging would look like a lost record.
        val nov29 = LocalDate.of(2026, 11, 29)
        val list = shop("a").scheduledFor(nov29)
        val out = ChecklistOccurrences.occurrencesFor(
            listOf(list), YearMonth.of(2026, 12), zone,
        )
        assertEquals(1, out.size)
        assertEquals(nov29, out.single().day)
    }

    @Test
    fun `a task outside the window is not expanded`() {
        val list = shop("a").scheduledFor(LocalDate.of(2027, 6, 1))
        assertTrue(
            ChecklistOccurrences.occurrencesFor(listOf(list), YearMonth.of(2026, 12), zone)
                .isEmpty()
        )
    }

    // ---- content key -------------------------------------------------------

    @Test
    fun `content key changes when the hour moves`() {
        // A frame cache keyed without the slot would keep serving the 09:00
        // block after the task was moved to 10:00.
        val a = shop("a").scheduledFor(dec).withSlot(9 * 60)
        val b = a.withSlot(10 * 60)
        assertTrue(a.contentKey() != b.contentKey())
    }

    @Test
    fun `content key changes when the reminder moves`() {
        val a = shop("a").scheduledFor(dec).withReminder(9 * 60)
        val b = a.withReminder(10 * 60)
        assertTrue(a.contentKey() != b.contentKey())
    }
}
