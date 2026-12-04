package com.monthbird.app.table

import java.time.DayOfWeek
import java.time.LocalDate

/**
 * A table the wall can show and edit in place.
 *
 * The distinction this whole package exists for:
 *
 *  - A **calendar** is a projection of events onto a time axis. The grid is a
 *    view of something that lives elsewhere (an ICS feed, a local event row),
 *    and tapping a cell opens that thing.
 *  - A **table** *is* the data. A timetable cell holds "高数"; a meal plan cell
 *    holds "西红柿炒蛋"; a chore chart holds "小明". There is no event behind the
 *    cell, the cell is the record. Tapping it edits it.
 *
 * That is why a table cannot be expressed as a calendar with a strange renderer:
 * the storage model, the edit gesture and the meaning of an empty cell all
 * differ. What they *do* share is the grid: columns, rows, cells, a header, a
 * current position. So the grid is shared and the content is not.
 *
 * A `Table` is therefore one value with a shape, a header, and a map of cells.
 * The kinds below are the shapes people actually keep on a wall; any of them can
 * be created by hand too, because the types are defaults, not a closed set.
 */
data class Table(
    val id: String,
    val title: String,
    /** What the rows mean. Drives the row header labels. */
    val rowAxis: Axis,
    /** What the columns mean. */
    val colAxis: Axis,
    /** Sparse: an absent cell is empty, which is the common case. */
    val cells: Map<CellKey, Cell>,
    /** Which renderer skin to use; the same ids as [com.monthbird.app.hub.lan.ViewMode]'s siblings. */
    val kind: Kind = Kind.CUSTOM,
    /**
     * Explicit shape, or 0 to derive it from the cells and the axis defaults.
     *
     * Deriving is the common case — a table gains a row by having something in
     * it. But "add a row" and "remove the last row" have to work on a table
     * whose last row is *empty*, and there is no cell to carry that. So the
     * shape is stored when someone resizes, and 0 keeps the old behaviour for
     * every table nobody has resized.
     */
    val rows: Int = 0,
    val cols: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val key: String get() = "table:$id"

    fun cell(row: Int, col: Int): Cell? = cells[CellKey(row, col)]

    fun withCell(row: Int, col: Int, cell: Cell?): Table {
        val next = HashMap(cells)
        val k = CellKey(row, col)
        if (cell == null) next.remove(k) else next[k] = cell
        return copy(cells = next, updatedAt = System.currentTimeMillis())
    }

    /** True when every cell is empty — an empty table is drawn, not hidden. */
    val isEmpty: Boolean get() = cells.isEmpty()

    /**
     * A stable identity for the render cache, and for a remote client's frame.
     *
     * Two constraints, both learned the hard way:
     *
     *  - **Order-independent.** Not `hashCode()` of the map: map iteration order
     *    is not part of the contract, and a key that misses every request would
     *    re-render constantly.
     *  - **ASCII only.** This string travels as an HTTP header (`X-MB-Scene`),
     *    and headers are ASCII by definition. A cell holding "高数" made every
     *    scene identity unquotable — the client received `??`, sent it back, and
     *    the hub correctly judged it stale. The month renderer already hashes
     *    its titles for exactly this reason; a table has more text, so this
     *    hashes each cell's text rather than appending it.
     */
    fun contentKey(): String = buildString {
        append(id).append('|').append(kind.id).append('|')
        append(rowAxis.id).append('/').append(colAxis.id).append('|')
        append(rows).append('/').append(cols).append('|')
        append(rowCount()).append('x').append(colCount()).append('|')
        cells.entries.sortedWith(compareBy({ it.key.row }, { it.key.col })).forEach { (k, v) ->
            append(k.row).append(':').append(k.col).append('=')
            append(fnv1a(v.text)).append(':').append(v.colorIndex).append(';')
        }
    }

    companion object {
        /** Above anything a wall can draw; matches the protocol's cell bound. */
        const val MAX_DIMENSION = 200

        /**
         * FNV-1a as hex, over UTF-8 bytes.
         *
         * Not `String.hashCode()`: that is a stable JVM value but a 32-bit one
         * with no mixing, and two adjacent characters differing in the low bits
         * would collide on a short cell. FNV-1a is a few lines, has no
         * allocation, and its output is fixed-width hex — which is what keeps
         * the header ASCII.
         */
        fun fnv1a(text: String): String {
            if (text.isEmpty()) return "0"
            var hash = -0x340d631b7bdddcdbL // 14695981039346656037 as a signed Long
            for (b in text.encodeToByteArray()) {
                hash = hash xor (b.toLong() and 0xFFL)
                hash *= 0x100000001b3L
            }
            return hash.toULong().toString(16)
        }
    }

    /**
     * Row count as the grid must draw it.
     *
     * Three sources, in this order of authority:
     *
     *  1. an explicit resize ([rows]) — "I removed the last period" has to
     *     override the preset, or shrinking is impossible on any table whose
     *     axis carries a default;
     *  2. the lowest cell — a table gains a row by having something in it,
     *     which is how a person adds one;
     *  3. the axis default — what a never-resized table starts with.
     */
    fun rowCount(): Int {
        val lowest = cells.keys.maxOfOrNull { it.row + 1 } ?: 0
        return maxOf(lowest, if (rows > 0) rows else rowAxis.defaultRows)
    }

    fun colCount(): Int {
        val rightmost = cells.keys.maxOfOrNull { it.col + 1 } ?: 0
        return maxOf(rightmost, if (cols > 0) cols else colAxis.defaultCols)
    }

    /**
     * Resized to [rows] x [cols], dropping cells outside the new shape.
     *
     * Dropping rather than keeping is deliberate: a cell the grid cannot show is
     * a cell the user cannot see to delete, and keeping it would make the data
     * disagree with the picture. The cap is what stops a shrink from being
     * silently reversible in a confusing way.
     */
    fun resized(rows: Int, cols: Int): Table {
        val r = rows.coerceIn(1, MAX_DIMENSION)
        val c = cols.coerceIn(1, MAX_DIMENSION)
        val kept = cells.filterKeys { it.row < r && it.col < c }
        return copy(cells = kept, rows = r, cols = c, updatedAt = System.currentTimeMillis())
    }

    /** Header text for a row, from the axis — never stored per table. */
    fun rowLabel(row: Int): String = rowAxis.label(row)

    fun colLabel(col: Int): String = colAxis.label(col)
}

/** Sparse map key. A data class so it has value equality — see [Table.contentKey]. */
data class CellKey(val row: Int, val col: Int)

/**
 * One cell.
 *
 * [text] is the whole content on purpose. A meal plan cell is a dish name, a
 * timetable cell is a subject and maybe a room, a chore chart is a person. The
 * moment a table needs structured content it needs a different editor, and a
 * generic "value + type + metadata" would hide that rather than surface it.
 */
data class Cell(
    val text: String,
    /**
     * Which member/feed colour this cell draws with, -1 for the default ink.
     *
     * A timetable colours by subject, a chore chart by who it belongs to, and
     * both are "the writer picked a colour from the palette" — the same thing
     * the calendar uses for feeds, so it is the same index.
     */
    val colorIndex: Int = -1,
)

/**
 * What a table's rows or columns represent.
 *
 * Each kind carries its own labels and default size, because those are the only
 * things that differ between "a timetable" and "a meal plan": both are a grid of
 * cells, one is labelled by period and the other by meal.
 */
enum class Axis(val id: String, val defaultRows: Int, val defaultCols: Int) {
    /** 周一…周日 for columns; weeks or dates for rows. */
    WEEKDAY("weekday", 1, 7),
    /** 第 1…N 节 for rows; 周一…周日 for columns. */
    PERIOD("period", 8, 7),
    /** 早/午/晚 for rows; 周一…周日 for columns. */
    MEAL("meal", 3, 7),
    DATE("date", 7, 1),
    /** 1…N, for a table that is just a list of lists. */
    NUMBER("number", 6, 4);

    fun label(index: Int): String = when (this) {
        WEEKDAY -> DAY_NAMES.getOrElse(index) { (index + 1).toString() }
        PERIOD -> "第${index + 1}节"
        MEAL -> MEAL_NAMES.getOrElse(index) { "${index + 1}" }
        DATE -> (index + 1).toString()
        NUMBER -> (index + 1).toString()
    }

    companion object {
        private val DAY_NAMES = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        private val MEAL_NAMES = listOf("早餐", "午餐", "晚餐")
        fun from(id: String?): Axis? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The shapes people actually hang on a wall.
 *
 * A named kind is *only* a preset for axes and a title — it changes nothing
 * about how the grid is stored or edited. That is deliberate: the moment a kind
 * gets its own storage the codebase has five table features instead of one.
 */
enum class Kind(
    val id: String,
    val defaultTitle: String,
    val rowAxis: Axis,
    val colAxis: Axis,
) {
    TIMETABLE("timetable", "课程表", Axis.PERIOD, Axis.WEEKDAY),
    MEAL("meal", "每周食谱", Axis.MEAL, Axis.WEEKDAY),
    CHORE("chore", "家务表", Axis.NUMBER, Axis.WEEKDAY),
    CUSTOM("custom", "表格", Axis.NUMBER, Axis.NUMBER);

    companion object {
        fun from(id: String?): Kind = entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

/**
 * Where a timetable or meal plan is "now", for highlighting.
 *
 * Separate from the grid because it depends on the clock, and the grid must be
 * drawable from a snapshot with no clock at all — a render is a pure function of
 * its input, and `LocalDate.now()` inside a renderer makes a cached frame wrong
 * a minute later.
 */
data class TablePosition(val row: Int, val col: Int)

object TableClock {
    /**
     * Column of [today] in a weekday-columned table, 0-based.
     *
     * A timetable is Monday-first because that is how every Chinese school
     * prints one; a `week_start` of Sunday would put Sunday in column 0 and make
     * the timetable disagree with its own printed header.
     */
    fun columnFor(today: LocalDate): Int = today.dayOfWeek.value - DayOfWeek.MONDAY.value

    /** Row of [now] in a meal table, or -1 when the hour belongs to no meal. */
    fun mealRow(hour: Int): Int = when (hour) {
        in 5..10 -> 0
        in 11..14 -> 1
        in 17..21 -> 2
        else -> -1
    }

    /**
     * Rough period row for a school-day timetable, or -1 outside school hours.
     *
     * Eight periods with no configurable bell schedule: the highlight says "you
     * are around period three", and a household with a real timetable knows its
     * own bells. Being an hour off is a mis-highlighted row, not a wrong event.
     */
    fun periodRow(hour: Int): Int = when (hour) {
        in 8..8 -> 0
        in 9..9 -> 1
        in 10..10 -> 2
        in 11..12 -> 3
        in 13..13 -> 4
        in 14..14 -> 5
        in 15..15 -> 6
        in 16..17 -> 7
        else -> -1
    }

    /**
     * The row a table's "now" marks, derived from its own row axis.
     *
     * Lives here so the wall screen and the remote renderer cannot disagree
     * about which row is highlighted — the same reason the column rule does.
     */
    fun rowFor(axis: Axis, hour: Int): Int = when (axis) {
        Axis.MEAL -> mealRow(hour)
        Axis.PERIOD -> periodRow(hour)
        else -> -1
    }

    /** The column a table's "now" marks; only a weekday axis has one. */
    fun columnFor(axis: Axis, today: LocalDate): Int =
        if (axis == Axis.WEEKDAY) columnFor(today) else -1
}
