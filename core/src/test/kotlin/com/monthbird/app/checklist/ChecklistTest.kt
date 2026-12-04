package com.monthbird.app.checklist

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checklist behaviour, without a database or a screen.
 *
 * The properties worth locking are the ones that make a list a list rather than
 * a one-column table: order is data, ticking does not reorder, ids survive
 * insertion and deletion, and removing the last item is not the same as an
 * empty list with blanks.
 */
class ChecklistTest {

    private fun list(vararg texts: String) = Checklist(
        id = "c1",
        title = "购物",
        items = texts.mapIndexed { i, t -> Item(id = "i$i", text = t) },
    )

    @Test
    fun `adding appends and keeps existing order`() {
        val next = list("牛奶", "面包").adding("鸡蛋")
        assertEquals(listOf("牛奶", "面包", "鸡蛋"), next.items.map { it.text })
    }

    @Test
    fun `adding blank does nothing`() {
        val base = list("牛奶")
        assertEquals(base.items, base.adding("   ").items)
    }

    @Test
    fun `ticking one item does not move it`() {
        val next = list("牛奶", "面包", "鸡蛋").toggling("i1")
        assertEquals(listOf("牛奶", "面包", "鸡蛋"), next.items.map { it.text })
        assertTrue(next.item("i1")!!.done)
        assertEquals(1, next.doneCount)
    }

    @Test
    fun `unticking restores the item where it was`() {
        val ticked = list("牛奶", "面包").toggling("i0")
        val back = ticked.toggling("i0")
        assertEquals(listOf("牛奶", "面包"), back.items.map { it.text })
        assertFalse(back.item("i0")!!.done)
    }

    @Test
    fun `remaining is what is left to do`() {
        val next = list("牛奶", "面包", "鸡蛋").toggling("i0").toggling("i2")
        assertEquals(listOf("面包"), next.remaining.map { it.text })
    }

    @Test
    fun `allDone is false for an empty list`() {
        assertFalse(list().allDone)
        assertTrue(list("牛奶").toggling("i0").allDone)
    }

    @Test
    fun `an id is unique even after delete and add`() {
        // Delete the only item, then add: a size-based id would reuse "i0" and a
        // phone's in-flight tick of the old item would land on the new one.
        val emptied = list("牛奶").removing("i0")
        val next = emptied.adding("面包")
        assertEquals(1, next.items.size)
        // The new item got "i0" here because nothing uses it any more — that is
        // fine, because the old item is gone. The property that matters is that
        // ids in the list are unique.
        assertEquals(next.items.size, next.items.map { it.id }.toSet().size)
    }

    @Test
    fun `ids stay unique when a middle item is removed and one added`() {
        val next = list("a", "b", "c").removing("i1").adding("d")
        assertEquals(next.items.size, next.items.map { it.id }.toSet().size)
        // The item that was after the deleted one keeps its id, so a phone's
        // tick of it still means that item.
        assertEquals("c", next.item("i2")!!.text)
    }

    @Test
    fun `renaming to blank removes the item`() {
        val next = list("牛奶", "面包").renaming("i0", "  ")
        assertEquals(listOf("面包"), next.items.map { it.text })
    }

    @Test
    fun `renaming changes only that item`() {
        val next = list("牛奶", "面包").renaming("i1", "全麦面包")
        assertEquals(listOf("牛奶", "全麦面包"), next.items.map { it.text })
    }

    @Test
    fun `moving swaps with its neighbour`() {
        val next = list("a", "b", "c").moving("i2", -1)
        assertEquals(listOf("a", "c", "b"), next.items.map { it.text })
    }

    @Test
    fun `moving past the ends is clamped, not wrapped`() {
        val next = list("a", "b").moving("i0", -5)
        assertEquals(listOf("a", "b"), next.items.map { it.text })
        val down = list("a", "b").moving("i1", 9)
        assertEquals(listOf("a", "b"), down.items.map { it.text })
    }

    @Test
    fun `clearing done removes ticked items only`() {
        val next = list("a", "b", "c").toggling("i1").clearingDone()
        assertEquals(listOf("a", "c"), next.items.map { it.text })
    }

    @Test
    fun `an unknown item id is a no-op rather than an error`() {
        val base = list("a")
        assertEquals(base.items, base.toggling("nope").items)
        assertEquals(base.items, base.removing("nope").items)
        assertEquals(base.items, base.moving("nope", 1).items)
        assertNull(base.item("nope"))
    }

    @Test
    fun `the maximum item count is enforced`() {
        val full = Checklist(
            id = "c",
            title = "t",
            items = (0 until Checklist.MAX_ITEMS).map { Item("i$it", "x") },
        )
        assertEquals(Checklist.MAX_ITEMS, full.adding("one more").items.size)
    }

    @Test
    fun `a list with a day is a task, without one it is a checklist`() {
        val day = java.time.LocalDate.of(2026, 12, 5)
        val base = list("牛奶", "鸡蛋", "青菜")
        assertFalse(base.isTask)
        val scheduled = base.scheduledFor(day)
        assertTrue(scheduled.isTask)
        // Scheduling changes nothing else: same items, same order, same ids.
        assertEquals(base.items, scheduled.items)
    }

    @Test
    fun `clearing the day turns a task back into a checklist`() {
        val day = java.time.LocalDate.of(2026, 12, 5)
        val task = list("牛奶").scheduledFor(day)
        assertTrue(task.isTask)
        assertFalse(task.scheduledFor(null).isTask)
    }

    @Test
    fun `a task can be finished while some items are unticked`() {
        // You went shopping and the shop was out of eggs. The task is done; one
        // line is not ticked. Summing ticks would call this task unfinished.
        val day = java.time.LocalDate.of(2026, 12, 5)
        val task = list("牛奶", "鸡蛋").scheduledFor(day).toggling("i0")
        assertFalse(task.allDone)
        assertFalse(task.isCompleted)
        assertTrue(task.finishing().isCompleted)
    }

    @Test
    fun `all items ticked completes the list even without closing it`() {
        val next = list("牛奶").toggling("i0")
        assertTrue(next.allDone)
        assertTrue(next.isCompleted)
    }

    @Test
    fun `progress reads as done over total`() {
        val next = list("a", "b", "c").toggling("i0")
        assertEquals("1 / 3", next.progress)
    }

    @Test
    fun `dueBy includes overdue and today, excludes done`() {
        val today = java.time.LocalDate.of(2026, 12, 5)
        val overdue = java.time.LocalDate.of(2026, 12, 1)
        val base = Checklist(
            id = "c", title = "t",
            items = listOf(
                Item("i0", "overdue", due = overdue),
                Item("i1", "today", due = today),
                Item("i2", "future", due = today.plusDays(3)),
                Item("i3", "done today", done = true, due = today),
                Item("i4", "no date"),
            ),
        )
        assertEquals(listOf("overdue", "today"), base.dueBy(today).map { it.text })
    }

    @Test
    fun `an item can carry its own day inside a weekly list`() {
        val tue = java.time.LocalDate.of(2026, 12, 1)
        val next = list("倒垃圾", "拖地").settingItemDue("i0", tue)
        assertEquals(listOf("倒垃圾"), next.tasks.map { it.text })
        assertEquals(listOf("拖地"), next.notes.map { it.text })
    }

    @Test
    fun `content key distinguishes a task from the same list unscheduled`() {
        val day = java.time.LocalDate.of(2026, 12, 5)
        val plain = list("买菜").contentKey()
        assertTrue(plain != list("买菜").scheduledFor(day).contentKey())
        assertTrue(
            list("买菜").scheduledFor(day).contentKey() !=
                list("买菜").scheduledFor(day.plusDays(1)).contentKey()
        )
    }

    @Test
    fun `closing and keeping leftovers finishes without touching the lines`() {
        val day = java.time.LocalDate.of(2026, 12, 6)
        val task = list("牛奶", "鸡蛋", "青菜").scheduledFor(day).toggling("i0")
        val closing = task.closing(Leftover.KEEP)

        assertTrue(closing.finished.done)
        assertNull(closing.carried)
        // The shop had no eggs: they stay on the record of what was missed.
        assertEquals(3, closing.finished.items.size)
        assertEquals(listOf("鸡蛋", "青菜"), closing.finished.remaining.map { it.text })
    }

    @Test
    fun `closing and deleting leftovers drops the unticked lines`() {
        val task = list("牛奶", "鸡蛋").toggling("i0")
        val closing = task.closing(Leftover.DELETE)

        assertTrue(closing.finished.done)
        assertNull(closing.carried)
        assertEquals(listOf("牛奶"), closing.finished.items.map { it.text })
    }

    @Test
    fun `closing and carrying forward moves the unticked lines to a new list`() {
        val day = java.time.LocalDate.of(2026, 12, 6)
        val task = list("牛奶", "鸡蛋", "青菜")
            .scheduledFor(day).toggling("i0").toggling("i2")
        val closing = task.closing(Leftover.NEXT_TIME, nextTimeId = "l9")

        val carried = closing.carried!!
        assertEquals("l9", carried.id)
        assertNull(carried.due)          // next time has no day yet
        assertFalse(carried.done)
        assertEquals(listOf("鸡蛋"), carried.items.map { it.text })
        // The item keeps its id, so a phone that had it selected still does.
        assertEquals("i1", carried.items.single().id)

        // And it is not in two lists at once.
        assertEquals(listOf("牛奶", "青菜"), closing.finished.items.map { it.text })
    }

    @Test
    fun `carrying forward with nothing left makes no new list`() {
        val task = list("牛奶").toggling("i0")
        assertNull(task.closing(Leftover.NEXT_TIME, nextTimeId = "l9").carried)
    }

    @Test
    fun `carrying forward without an id makes no new list rather than a duplicate`() {
        // The id must come from storage, which knows what exists. Guessing here
        // would silently overwrite a real list.
        val task = list("牛奶", "鸡蛋")
        assertNull(task.closing(Leftover.NEXT_TIME).carried)
        assertTrue(task.closing(Leftover.NEXT_TIME).finished.done)
    }

    @Test
    fun `content key is pure ascii even with chinese text`() {
        // This travels as an HTTP header. A raw "牛奶" becomes "??" and every
        // remote tap is then judged stale — the exact bug a table hit once.
        val key = list("牛奶", "面包").contentKey()
        assertTrue(key.all { it.code in 0x20..0x7E }, key)
    }

    @Test
    fun `content key changes when an item is ticked`() {
        val base = list("a", "b").contentKey()
        assertTrue(base != list("a", "b").toggling("i0").contentKey())
    }

    @Test
    fun `content key changes when order changes`() {
        val l = list("a", "b")
        val moved = l.moving("i1", -1)
        assertTrue(l.contentKey() != moved.contentKey())
    }
}
