package com.monthbird.app.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TableTest {

    private fun timetable(rows: Int = 8, cols: Int = 7) = Table(
        id = "t1",
        title = "课程表",
        rowAxis = Axis.PERIOD,
        colAxis = Axis.WEEKDAY,
        cells = emptyMap(),
    )

    @Test
    fun anEmptyTableStillHasADrawableSize() {
        val t = timetable()
        // An empty timetable must still draw its eight periods and seven days.
        // A table that collapsed to 0x0 because it had no cells would be
        // invisible until someone added content, which reads as broken.
        assertEquals(8, t.rowCount())
        assertEquals(7, t.colCount())
        assertTrue(t.isEmpty)
    }

    @Test
    fun writingACellBeyondTheDefaultExtendsTheGrid() {
        val t = timetable().withCell(row = 9, col = 2, cell = Cell("自习"))
        // Adding a cell is how a person adds a row; a stored row count would
        // have let the two disagree.
        assertEquals(10, t.rowCount())
        assertEquals(7, t.colCount())
        assertEquals("自习", t.cell(9, 2)?.text)
    }

    @Test
    fun clearingACellRemovesItButLeavesTheGridSize() {
        val t = timetable().withCell(3, 1, Cell("高数")).withCell(3, 1, null)
        assertNull(t.cell(3, 1))
        assertEquals(8, t.rowCount())
        assertEquals(7, t.colCount())
    }

    @Test
    fun contentKeyIsStableRegardlessOfInsertionOrder() {
        // A HashMap iterates in an order that is not part of the contract. If
        // the cache key followed that order, two identical tables could hash
        // differently and every /render would miss.
        val a = timetable()
            .withCell(0, 0, Cell("语文"))
            .withCell(5, 6, Cell("体育"))
            .withCell(2, 3, Cell("数学"))
        val b = timetable()
            .withCell(2, 3, Cell("数学"))
            .withCell(5, 6, Cell("体育"))
            .withCell(0, 0, Cell("语文"))
        assertEquals(a.contentKey(), b.contentKey())
    }

    @Test
    fun contentKeyChangesWhenACellChanges() {
        val base = timetable().withCell(1, 1, Cell("英语"))
        assertTrue(base.contentKey() != base.withCell(1, 1, Cell("数学")).contentKey())
    }

    @Test
    fun aWeekdayTableIsMondayFirst() {
        // 2026-12-07 is a Monday, 2026-12-13 a Sunday. A timetable columned by
        // weekday is Monday-first because that is how every school prints one;
        // honouring the calendar's week_start setting here would put Sunday in
        // column 0 and make the printed header disagree with the grid.
        assertEquals(0, TableClock.columnFor(LocalDate.of(2026, 12, 7)))
        assertEquals(6, TableClock.columnFor(LocalDate.of(2026, 12, 13)))
        assertEquals(3, TableClock.columnFor(LocalDate.of(2026, 12, 10)))
    }

    @Test
    fun mealRowsCoverTheDayAndNothingElse() {
        assertEquals(0, TableClock.mealRow(8))
        assertEquals(1, TableClock.mealRow(12))
        assertEquals(2, TableClock.mealRow(19))
        // 03:00 is not a meal. Returning 0 there would highlight breakfast at
        // three in the morning.
        assertEquals(-1, TableClock.mealRow(3))
        assertEquals(-1, TableClock.mealRow(23))
    }

    @Test
    fun aPresetKindOnlySetsAxesAndTitle() {
        val meal = Kind.MEAL
        assertEquals(Axis.MEAL, meal.rowAxis)
        assertEquals(Axis.WEEKDAY, meal.colAxis)
        // The point of the presets: they change nothing about storage.
        val t = Table("m1", meal.defaultTitle, meal.rowAxis, meal.colAxis, emptyMap(), kind = meal)
        assertEquals(3, t.rowCount())
        assertEquals(7, t.colCount())
    }

    @Test
    fun anUnknownAxisOrKindFallsBackRatherThanCrashing() {
        // These ids arrive from stored data and from the wire, both of which can
        // be older than this build.
        assertEquals(Kind.CUSTOM, Kind.from("no_such_kind"))
        assertEquals(Kind.CUSTOM, Kind.from(null))
        assertNull(Axis.from("no_such_axis"))
    }

    @Test
    fun labelsComeFromTheAxisNotTheTable() {
        val t = timetable()
        assertEquals("周一", t.colLabel(0))
        assertEquals("第1节", t.rowLabel(0))
        val meal = Table("m", "食谱", Axis.MEAL, Axis.WEEKDAY, emptyMap())
        assertEquals("早餐", meal.rowLabel(0))
        assertEquals("晚餐", meal.rowLabel(2))
    }

    @Test
    fun aCellBeyondTheNamedLabelsStillGetsAReadableLabel() {
        // A person can add a ninth period; the label must degrade to a number
        // rather than to an empty string, which would look like a blank header.
        assertEquals("第9节", Axis.PERIOD.label(8))
        assertEquals("4", Axis.MEAL.label(3))
    }

    @Test
    fun resizingCanAddAnEmptyRow() {
        // The reason the shape is stored at all: an added row is empty, so no
        // cell can carry it.
        val t = Table("t", "表", Axis.NUMBER, Axis.WEEKDAY, emptyMap()).resized(9, 7)
        assertEquals(9, t.rowCount())
        assertEquals(7, t.colCount())
        assertEquals(0, t.cells.size)
    }

    @Test
    fun shrinkingDropsTheCellsOutsideTheNewShape() {
        val t = Table(
            "t", "表", Axis.NUMBER, Axis.WEEKDAY,
            mapOf(
                CellKey(0, 0) to Cell("a"),
                CellKey(3, 5) to Cell("b"),
            ),
        ).resized(2, 2)
        // "b" is outside 2x2. Keeping it would make data the grid cannot show,
        // i.e. data the user cannot see to delete.
        assertEquals(1, t.cells.size)
        assertEquals("a", t.cells[CellKey(0, 0)]?.text)
    }

    @Test
    fun aResizeCannotGoBelowOneOrAboveTheCeiling() {
        val t = Table("t", "表", Axis.NUMBER, Axis.NUMBER, emptyMap())
        assertEquals(1, t.resized(0, 0).rowCount())
        assertEquals(Table.MAX_DIMENSION, t.resized(9999, 9999).rowCount())
    }

    @Test
    fun aStoredShapeIsAtLeastAsLargeAsTheCellsInIt() {
        // Belt and braces: a table whose stored shape is 2 rows but which holds
        // a cell at row 5 must still draw that cell.
        val t = Table(
            "t", "表", Axis.NUMBER, Axis.NUMBER,
            mapOf(CellKey(5, 0) to Cell("x")),
            rows = 2, cols = 2,
        )
        assertEquals(6, t.rowCount())
    }

    @Test
    fun contentKeyIncludesTheShape() {
        // Two tables with the same cells but different sizes draw differently,
        // so a cached frame for one must not be served for the other.
        val cells = mapOf(CellKey(0, 0) to Cell("a"))
        val a = Table("t", "表", Axis.NUMBER, Axis.NUMBER, cells, rows = 3, cols = 3)
        val b = Table("t", "表", Axis.NUMBER, Axis.NUMBER, cells, rows = 4, cols = 3)
        assertTrue(a.contentKey() != b.contentKey())
    }

    @Test
    fun contentKeyIsPureAsciiEvenWithChineseCells() {
        // The key travels as an HTTP header, and headers are ASCII. A cell
        // holding "高数" once made every scene identity unquotable: the client
        // got "??" back, echoed it, and the hub correctly called it stale, so a
        // table with any Chinese in it could never be tapped remotely.
        val t = Table(
            "timetable", "课程表", Axis.PERIOD, Axis.WEEKDAY,
            mapOf(CellKey(0, 0) to Cell("高数", 0), CellKey(0, 1) to Cell("英语", 1)),
            kind = Kind.TIMETABLE,
        )
        val key = t.contentKey()
        assertTrue("contentKey must be ASCII: $key", key.all { it.code < 128 })
    }

    @Test
    fun differentTextGivesADifferentKey() {
        // The digest has to distinguish cells, or an edit would not invalidate a
        // cached frame.
        val base = mapOf(CellKey(0, 0) to Cell("高数"))
        val a = Table("t", "表", Axis.NUMBER, Axis.NUMBER, base)
        val b = Table("t", "表", Axis.NUMBER, Axis.NUMBER, mapOf(CellKey(0, 0) to Cell("高代")))
        assertTrue(a.contentKey() != b.contentKey())
    }
}
