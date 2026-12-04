package com.monthbird.app.hub.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One table's cells.
 *
 * Stored as **one row per cell**, not one row per table with a JSON blob. The
 * reason is the edit: a wall cell is edited by tapping it, which is a
 * single-cell write. With a blob, typing "西红柿炒蛋" into Tuesday's dinner
 * rewrites the whole table — and on the 1 GB panel where a write is the slow
 * part, that is a visible hitch on a gesture the user repeats.
 *
 * It also makes "which tables are non-empty" and "what changed" answerable with
 * a query rather than a scan-and-parse.
 *
 * The table's own shape (title, axes, kind) lives in [TableMetaEntity]; a cell
 * row always belongs to one.
 */
@Entity(
    tableName = "table_cells",
    primaryKeys = ["table_id", "row_index", "col_index"],
    indices = [Index(value = ["table_id"])],
)
data class TableCellEntity(
    @ColumnInfo(name = "table_id") val tableId: String,
    @ColumnInfo(name = "row_index") val row: Int,
    @ColumnInfo(name = "col_index") val col: Int,
    val text: String,
    /**
     * -1 for the default ink.
     *
     * A timetable colours by subject, a chore chart by person; both are "the
     * writer picked an index from the palette", which is the same thing a feed
     * colour is, so it is the same kind of value.
     */
    @ColumnInfo(name = "color_index") val colorIndex: Int = -1,
)

/**
 * A table's identity and shape, with no cells.
 *
 * Separate from the cells so listing `tables` for a menu or a `/tables` response
 * is a small query that does not touch the content rows.
 */
@Entity(tableName = "tables")
data class TableMetaEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "row_axis") val rowAxis: String,
    @ColumnInfo(name = "col_axis") val colAxis: String,
    val kind: String,
    /**
     * Explicit shape, or 0 to derive it from the cells.
     *
     * See [com.monthbird.app.table.Table.rows]: a resized table has an empty
     * last row that no cell can represent.
     */
    @ColumnInfo(name = "row_count") val rows: Int = 0,
    @ColumnInfo(name = "col_count") val cols: Int = 0,
    /** Stable order for the menu; a new table goes to the end. */
    val ord: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
