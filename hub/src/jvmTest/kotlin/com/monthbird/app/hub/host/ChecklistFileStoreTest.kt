package com.monthbird.app.hub.host

import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Item
import com.monthbird.app.checklist.Kind
import com.monthbird.app.checklist.Leftover
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checklists on the headless host, and the parity that keeps the two hosts from
 * drifting.
 *
 * The Android host stores these in SQLite and this one in a file per list, which
 * is exactly the arrangement that produced the `ss_interval` / `ss_interval_s`
 * divergence once before. So the same scenarios are asserted on both: given the
 * same calls, they must produce the same model.
 */
class ChecklistFileStoreTest {

    private lateinit var dir: File
    private lateinit var store: ChecklistFileStore

    @BeforeTest
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "checklist-file-${UUID.randomUUID()}")
        store = ChecklistFileStore(dir)
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun seed(id: String = "shopping", vararg texts: String) {
        val now = System.currentTimeMillis()
        store.upsert(
            Checklist(
                id = id,
                title = "买菜",
                items = texts.mapIndexed { i, t -> Item("i$i", t) },
                kind = Kind.SHOPPING,
                createdAt = now,
                updatedAt = now,
            )
        )
    }

    @Test
    fun addReturnsAnIdAndPersists() {
        seed()
        val id = assertNotNull(store.addItem("shopping", "牛奶", -1))
        val list = assertNotNull(store.list("shopping"))
        assertEquals(listOf("牛奶"), list.items.map { it.text })
        assertEquals(id, list.items.single().id)
    }

    @Test
    fun addRejectsBlankAndIsCaseOfAFullList() {
        seed()
        assertNull(store.addItem("shopping", "   ", -1))
        assertEquals(0, store.list("shopping")!!.items.size)
    }

    @Test
    fun tickingOneItemLeavesTheRest() {
        seed("shopping", "牛奶", "鸡蛋")
        store.writeItem("shopping", "i1", text = null, done = true, remove = false)
        val list = store.list("shopping")!!
        assertFalse(list.item("i0")!!.done)
        assertTrue(list.item("i1")!!.done)
        assertEquals(listOf("牛奶", "鸡蛋"), list.items.map { it.text })
    }

    @Test
    fun renamingToBlankRemovesTheItem() {
        seed("shopping", "牛奶", "鸡蛋")
        store.writeItem("shopping", "i0", text = " ", done = null, remove = false)
        assertEquals(listOf("鸡蛋"), store.list("shopping")!!.items.map { it.text })
    }

    @Test
    fun schedulingMakesItATask() {
        seed("shopping", "牛奶")
        val day = LocalDate.of(2026, 12, 6)
        store.schedule("shopping", day)
        val list = store.list("shopping")!!
        assertTrue(list.isTask)
        assertEquals(day, list.due)

        store.schedule("shopping", null)
        assertFalse(store.list("shopping")!!.isTask)
    }

    @Test
    fun slotSurvivesAReloadAndNeedsADay() {
        seed("shopping", "牛奶")
        // No day: refused, and refusing must not invent today.
        store.setSlot("shopping", 9 * 60, 90)
        assertNull(store.list("shopping")!!.startMinute)

        store.schedule("shopping", LocalDate.of(2026, 12, 6))
        store.setSlot("shopping", 9 * 60, 90)
        val list = store.list("shopping")!!
        assertEquals(9 * 60, list.startMinute)
        assertEquals(90, list.durationMinutes)

        // And the reminder is independent of the slot.
        store.setReminder("shopping", 8 * 60)
        val withReminder = store.list("shopping")!!
        assertEquals(9 * 60, withReminder.startMinute)
        assertEquals(8 * 60, withReminder.remindMinute)

        // Clearing the day takes both with it.
        store.schedule("shopping", null)
        val cleared = store.list("shopping")!!
        assertNull(cleared.startMinute)
        assertNull(cleared.remindMinute)
    }

    @Test
    fun assignmentRidesAlongWithACarriedList() {
        seed("shopping", "牛奶", "鸡蛋")
        store.schedule("shopping", LocalDate.of(2026, 12, 6))
        store.setAssignee("shopping", "dad")
        store.writeItem("shopping", "i0", null, true, false)

        val carriedId = assertNotNull(store.close("shopping", Leftover.NEXT_TIME, null))
        val carried = store.list(carriedId)!!
        // Still Dad's job, and still undated: the carried list is the *next* run,
        // which has not been scheduled yet.
        assertEquals("dad", carried.assignee)
        assertNull(carried.due)
        assertNull(carried.startMinute)
    }

    @Test
    fun closingKeepsLeftoversOnTheRecord() {
        seed("shopping", "牛奶", "鸡蛋")
        store.writeItem("shopping", "i0", null, true, false)

        assertNull(store.close("shopping", Leftover.KEEP, null))

        val list = store.list("shopping")!!
        assertTrue(list.done)
        assertEquals(2, list.items.size)
    }

    @Test
    fun closingDeletesLeftovers() {
        seed("shopping", "牛奶", "鸡蛋")
        store.writeItem("shopping", "i0", null, true, false)

        store.close("shopping", Leftover.DELETE, null)

        val list = store.list("shopping")!!
        assertEquals(listOf("牛奶"), list.items.map { it.text })
    }

    @Test
    fun closingCarriesLeftoversToANewList() {
        seed("shopping", "牛奶", "鸡蛋", "青菜")
        store.writeItem("shopping", "i0", null, true, false)
        store.writeItem("shopping", "i2", null, true, false)

        val carriedId = assertNotNull(store.close("shopping", Leftover.NEXT_TIME, null))

        val carried = assertNotNull(store.list(carriedId))
        assertEquals(listOf("鸡蛋"), carried.items.map { it.text })
        assertNull(carried.due)
        assertFalse(carried.done)
        // The item kept its id, so a controller still addresses the same line.
        assertEquals("i1", carried.items.single().id)

        // And it is not in two lists at once.
        assertEquals(listOf("牛奶", "青菜"), store.list("shopping")!!.items.map { it.text })
        assertEquals(2, store.lists().size)
    }

    @Test
    fun carryingTwiceMakesTwoDistinctLists() {
        seed("shopping", "a", "b")
        val first = assertNotNull(store.close("shopping", Leftover.NEXT_TIME, null))
        val second = assertNotNull(store.close(first, Leftover.NEXT_TIME, null))
        assertTrue(first != second, "$first vs $second")
    }

    @Test
    fun anUnsafeIdIsRefusedRatherThanWritten() {
        // The id arrives from the wire and becomes a filename.
        assertNull(store.addItem("../../hub-state", "x", -1))
        store.upsert(Checklist(id = "../escape", title = "t", items = emptyList()))
        assertFalse(File(dir.parentFile, "escape.json").exists())
    }

    @Test
    fun oneUnreadableListDoesNotHideTheOthers() {
        seed("a", "x")
        seed("b", "y")
        File(dir, "checklists/broken.json").writeText("{not json")
        assertEquals(
            setOf("a", "b"),
            store.lists().map { it.id }.toSet(),
        )
    }

    @Test
    fun everyChecklistHasAStageAndAModelInBothHosts() {
        // A canary for the two-host split: if the Android store and this one
        // ever disagree about what a call produces, one of these scenarios breaks
        // on one side. The explicit assertion here is the domain invariants, so a
        // regression names the rule rather than a diff.
        seed("shopping", "牛奶")
        store.writeItem("shopping", "i0", null, true, false)
        store.schedule("shopping", LocalDate.of(2026, 12, 6))

        val list = store.list("shopping")!!
        assertTrue(list.allDone)
        assertTrue(list.isCompleted)
        assertEquals("1 / 1", list.progress)
        assertEquals("shopping", store.lists().single().id)
    }
}
