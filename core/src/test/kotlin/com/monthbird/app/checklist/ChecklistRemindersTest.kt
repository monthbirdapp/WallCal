package com.monthbird.app.checklist

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which task reminders get armed.
 *
 * The rules look trivial one at a time; together they are the difference
 * between "the wall reminded me" and "the wall bleeped about a list I finished
 * yesterday". Each test below names one of them.
 */
class ChecklistRemindersTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant()

    private fun list(
        id: String = "shopping",
        due: LocalDate? = LocalDate.of(2026, 12, 6),
        remind: Int? = 9 * 60,
        done: Boolean = false,
        items: List<Item> = listOf(Item("i0", "a"), Item("i1", "b")),
    ) = Checklist(id = id, title = "买菜", items = items, due = due, remindMinute = remind, done = done)

    @Test
    fun `a task with a reminder on its day is armed`() {
        val due = ChecklistReminders.due(
            listOf(list()), now = at(5, 8), zone = zone,
        ).single()
        assertEquals(at(6, 9), due.fireAt)
        assertEquals(2, due.remaining)
        assertEquals("买菜", due.title)
    }

    @Test
    fun `a list with no reminder arms nothing`() {
        assertTrue(ChecklistReminders.due(listOf(list(remind = null)), at(5, 8), zone).isEmpty())
    }

    @Test
    fun `a reminder with no day arms nothing`() {
        // An hour with nothing to hang it on cannot be placed, the same rule the
        // stores enforce by clearing both.
        assertTrue(ChecklistReminders.due(listOf(list(due = null)), at(5, 8), zone).isEmpty())
    }

    @Test
    fun `a closed task does not ping`() {
        // The most important one: the user closed it because they were done.
        assertTrue(
            ChecklistReminders.due(listOf(list(done = true)), at(5, 8), zone).isEmpty()
        )
    }

    @Test
    fun `an hour that has already passed is not armed`() {
        assertTrue(ChecklistReminders.due(listOf(list()), now = at(6, 10), zone).isEmpty())
    }

    @Test
    fun `a reminder later today is still armed`() {
        val due = ChecklistReminders.due(listOf(list()), now = at(6, 8), zone).single()
        assertEquals(at(6, 9), due.fireAt)
    }

    @Test
    fun `a day beyond the horizon waits for the midnight refresh`() {
        val far = list(due = LocalDate.of(2026, 12, 20))
        assertTrue(ChecklistReminders.due(listOf(far), at(5, 8), zone).isEmpty())
    }

    @Test
    fun `a past day is not armed`() {
        val yesterday = list(due = LocalDate.of(2026, 12, 4))
        assertTrue(ChecklistReminders.due(listOf(yesterday), at(5, 8), zone).isEmpty())
    }

    @Test
    fun `several tasks come back in firing order`() {
        // Both inside the two-day horizon from the 5th: the 6th and the 7th.
        val later = list(id = "chores", due = LocalDate.of(2026, 12, 7), remind = 18 * 60)
        val soon = list(id = "shopping", due = LocalDate.of(2026, 12, 6), remind = 9 * 60)
        val out = ChecklistReminders.due(listOf(later, soon), at(5, 8), zone)
        assertEquals(listOf("shopping", "chores"), out.map { it.listId })
    }

    @Test
    fun `the key is stable for the same list and instant`() {
        // The alarm's request code is derived from this: an unstable key would
        // leave the old alarm armed alongside the new one.
        val a = ChecklistReminders.due(listOf(list()), at(5, 8), zone).single()
        val b = ChecklistReminders.due(listOf(list()), at(5, 9), zone).single()
        assertEquals(a.key, b.key)
    }
}
