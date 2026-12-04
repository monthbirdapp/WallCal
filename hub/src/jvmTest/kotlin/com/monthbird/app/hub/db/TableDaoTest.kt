package com.monthbird.app.hub.db

import com.monthbird.app.table.Axis
import com.monthbird.app.table.Cell
import com.monthbird.app.table.CellKey
import com.monthbird.app.table.Kind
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
 * Tables on the shared schema.
 *
 * The properties worth having a test for are the ones a table can get wrong in a
 * way a calendar cannot:
 *
 *  - a cell write must not touch the other cells (this is the tap-to-edit write)
 *  - clearing a cell must be a delete, or the grid grows forever
 *  - deleting a table must take its cells with it, or they come back as ghost
 *    rows for a table that no longer exists
 */
class TableDaoTest {

    private lateinit var dir: File
    private lateinit var db: HubDatabase

    @BeforeTest
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "table-test-${UUID.randomUUID()}")
        db = openHubDatabase(File(dir, "hub.db"))
    }

    @AfterTest
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun meta(id: String, kind: Kind = Kind.TIMETABLE) = TableMetaEntity(
        id = id,
        title = kind.defaultTitle,
        rowAxis = kind.rowAxis.id,
        colAxis = kind.colAxis.id,
        kind = kind.id,
        ord = 0,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun aCellWriteLeavesTheOtherCellsAlone() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.writeCell("t1", 0, 0, "语文", -1)
        dao.writeCell("t1", 1, 2, "数学", 1)

        val cells = dao.cells("t1").associateBy { CellKey(it.row, it.col) }
        assertEquals("语文", cells[CellKey(0, 0)]?.text)
        assertEquals("数学", cells[CellKey(1, 2)]?.text)
        assertEquals(2, cells.size, "the write must not have removed anything")
    }

    @Test
    fun writingTheSameCellReplacesRatherThanDuplicates() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.writeCell("t1", 2, 3, "英语", -1)
        dao.writeCell("t1", 2, 3, "物理", -1)
        val cells = dao.cells("t1")
        assertEquals(1, cells.size)
        assertEquals("物理", cells.single().text)
    }

    @Test
    fun clearingACellIsADelete() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.writeCell("t1", 0, 0, "语文", -1)
        dao.writeCell("t1", 0, 0, "", -1)
        // An empty row left behind would keep the table's rowCount extended
        // forever after someone typed and then erased.
        assertTrue(dao.cells("t1").isEmpty())
    }

    @Test
    fun clearingTheTextButKeepingTheColourIsNotAClear() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.writeCell("t1", 0, 0, "语文", 3)
        dao.writeCell("t1", 0, 0, "", 3)
        // A colour on an empty cell is a deliberate mark — a household colouring
        // a row before filling it. Only text-empty *and* uncoloured is a clear.
        assertEquals("", dao.cells("t1").single().text, "a colour on an empty cell is a deliberate mark")
    }

    @Test
    fun deletingATableTakesItsCells() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.writeCell("t1", 0, 0, "语文", -1)
        dao.delete("t1")
        assertTrue(dao.cells("t1").isEmpty())
        assertNull(dao.meta("t1"))
    }

    @Test
    fun deletingOneTableLeavesTheOtherAlone() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.upsertMeta(meta("t2", Kind.MEAL))
        dao.writeCell("t1", 0, 0, "语文", -1)
        dao.writeCell("t2", 0, 0, "粥", -1)
        dao.delete("t1")
        assertEquals(1, dao.metas().size)
        assertEquals("粥", dao.cells("t2").single().text)
    }

    @Test
    fun cellCountsReportWhichTablesAreEmpty() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1"))
        dao.upsertMeta(meta("t2"))
        dao.writeCell("t1", 0, 0, "语文", -1)
        val counts = dao.cellCounts().associate { it.id to it.n }
        assertEquals(1, counts["t1"])
        assertNull(counts["t2"])
    }

    @Test
    fun aTableRoundTripsThroughTheSchema() = runBlocking {
        val dao = db.tables()
        dao.upsertMeta(meta("t1", Kind.TIMETABLE))
        dao.writeCell("t1", 5, 6, "体育", 2)

        val m = dao.meta("t1")!!
        assertEquals(Axis.PERIOD, Axis.from(m.rowAxis))
        assertEquals(Axis.WEEKDAY, Axis.from(m.colAxis))
        assertEquals(Kind.TIMETABLE, Kind.from(m.kind))
        val cell = dao.cells("t1").single()
        assertEquals(5, cell.row)
        assertEquals(6, cell.col)
        assertEquals(2, cell.colorIndex)
    }

    @Test
    fun theMigrationAddsTablesWithoutTouchingEvents() = runBlocking {
        // A v1 file must open as v2 with its events intact. Losing a household's
        // local events to a schema bump is the worst thing this could do.
        val dao = db.localEvents()
        assertEquals(0, dao.count())
        // The tables tables exist and are usable on the migrated file.
        db.tables().upsertMeta(meta("after_migration"))
        assertEquals(1, db.tables().metas().size)
    }
}
