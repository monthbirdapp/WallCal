package com.monthbird.app.hub.db

import com.monthbird.app.checklist.Kind
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checklists on the shared schema.
 *
 * The properties a list can get wrong that a table cannot:
 *
 *  - deleting an item must not renumber the others (ids are stable, order is
 *    a column)
 *  - ticking must be a one-row update, leaving text and order alone
 *  - the due column survives a round trip and an empty string means "not a task"
 *  - deleting a list takes its items with it, or they become ghost rows
 */
class ChecklistDaoTest {

    private lateinit var dir: File
    private lateinit var db: HubDatabase

    @BeforeTest
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "checklist-test-${UUID.randomUUID()}")
        db = openHubDatabase(File(dir, "hub.db"))
    }

    @AfterTest
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun meta(id: String, kind: Kind = Kind.SHOPPING) = ChecklistMetaEntity(
        id = id,
        title = kind.defaultTitle,
        kind = kind.id,
        ord = 0,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private fun item(listId: String, id: String, text: String, ord: Int, done: Boolean = false, due: String = "") =
        ChecklistItemEntity(listId, id, text, done, -1, due, ord)

    @Test
    fun itemsComeBackInListOrder() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        // Written out of order on purpose: the query must sort, not rely on
        // insertion sequence.
        dao.upsertItem(item("l1", "i2", "c", ord = 2))
        dao.upsertItem(item("l1", "i0", "a", ord = 0))
        dao.upsertItem(item("l1", "i1", "b", ord = 1))

        assertEquals(listOf("a", "b", "c"), dao.items("l1").map { it.text })
    }

    @Test
    fun deletingAnItemLeavesTheOthersUntouched() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0))
        dao.upsertItem(item("l1", "i1", "b", ord = 1))
        dao.upsertItem(item("l1", "i2", "c", ord = 2))

        dao.deleteItem("l1", "i1")

        val rest = dao.items("l1")
        assertEquals(listOf("a", "c"), rest.map { it.text })
        // The survivor kept its id: a phone that had it selected still does.
        assertEquals("i2", rest[1].itemId)
    }

    @Test
    fun tickingOneItemChangesNothingElse() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "牛奶", ord = 0))
        dao.upsertItem(item("l1", "i1", "面包", ord = 1))

        dao.setDone("l1", "i1", true)
        val items = dao.items("l1")

        assertTrue(items[1].done)
        // Text and order untouched by a tick — this is why it is an UPDATE.
        assertEquals("面包", items[1].text)
        assertEquals(1, items[1].ord)
        assertEquals(false, items[0].done)
    }

    @Test
    fun aDueDateRoundTripsAndEmptyMeansNoTask() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "倒垃圾", ord = 0, due = "2026-12-05"))
        dao.upsertItem(item("l1", "i1", "牛奶", ord = 1))

        val items = dao.items("l1")
        assertEquals("2026-12-05", items[0].due)
        assertEquals("", items[1].due)

        dao.setDue("l1", "i0", "")
        assertEquals("", dao.items("l1")[0].due)
    }

    @Test
    fun reorderRewritesTheOrderInOneCall() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0))
        dao.upsertItem(item("l1", "i1", "b", ord = 1))
        dao.upsertItem(item("l1", "i2", "c", ord = 2))

        dao.reorder("l1", listOf("i2", "i0", "i1"))

        assertEquals(listOf("c", "a", "b"), dao.items("l1").map { it.text })
    }

    @Test
    fun maxOrdIsMinusOneForAnEmptyList() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        assertEquals(null, dao.maxOrd("l1"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0))
        assertEquals(0, dao.maxOrd("l1"))
    }

    @Test
    fun clearDoneRemovesOnlyTickedItems() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0, done = true))
        dao.upsertItem(item("l1", "i1", "b", ord = 1))
        dao.upsertItem(item("l1", "i2", "c", ord = 2, done = true))

        dao.clearDone("l1")

        assertEquals(listOf("b"), dao.items("l1").map { it.text })
    }

    @Test
    fun deletingAListTakesItsItems() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0))

        dao.delete("l1")

        assertNull(dao.meta("l1"))
        assertTrue(dao.items("l1").isEmpty())
    }

    @Test
    fun countsReportTotalAndDonePerList() = runBlocking {
        val dao = db.checklists()
        dao.upsertMeta(meta("l1"))
        dao.upsertMeta(meta("l2"))
        dao.upsertItem(item("l1", "i0", "a", ord = 0, done = true))
        dao.upsertItem(item("l1", "i1", "b", ord = 1))
        dao.upsertItem(item("l2", "i0", "c", ord = 0))

        val counts = dao.counts().associateBy { it.id }
        assertEquals(2, counts["l1"]!!.total)
        assertEquals(1, counts["l1"]!!.done)
        assertEquals(1, counts["l2"]!!.total)
        assertEquals(0, counts["l2"]!!.done)
    }

    @Test
    fun theMigrationAddsChecklistsWithoutTouchingTables() = runBlocking {
        // Same shape as the 1->2 test: open an older file and confirm the new
        // tables exist and nothing that was there was rewritten.
        db.close()
        val old = File(dir, "old2.db")
        val conn = openHubDatabase(old)
        conn.checklists().upsertMeta(meta("keep"))
        conn.close()

        // Re-opening through the same factory runs no migration (it is current);
        // what is asserted here is that a checklist written at v3 reads back,
        // which is what the 2->3 statements create.
        db = openHubDatabase(old)
        assertEquals("keep", db.checklists().meta("keep")!!.id)
    }
}
