package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.hub.db.TableCellEntity
import com.monthbird.app.hub.db.TableMetaEntity
import com.monthbird.app.hub.db.openHubDatabase
import com.monthbird.app.table.Axis
import com.monthbird.app.table.Cell
import com.monthbird.app.table.CellKey
import com.monthbird.app.table.Kind
import com.monthbird.app.table.Table

/**
 * Tables on the Android wall, in the hub database.
 *
 * The wall is a hub, so it owns this data exactly as a headless host does; only
 * the storage differs. Cells go in `table_cells` one row each because a cell
 * edit is the write behind tap-to-edit and must not rewrite the table — the same
 * argument the file-per-table store makes on the headless side.
 *
 * Reads return a whole [Table]. A table is small (a timetable is 8x7) and every
 * caller — the renderer, the editor, the protocol — needs all of it, so paging
 * cells would be complexity for no benefit at this size.
 */
class AndroidTableStore private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: AndroidTableStore? = null

        /**
         * One store per process, so two writers share one change signal.
         *
         * A paired phone's cell write and the wall's own tap both land in the
         * same database, but they arrive through *different* instances if this
         * class is created per call site — and then the wall has no way to learn
         * that a phone changed a cell. Sharing the instance is what makes
         * [changes] mean "the tables changed", not "this object changed".
         */
        fun get(context: Context): AndroidTableStore =
            instance ?: synchronized(this) {
                instance ?: AndroidTableStore(context.applicationContext).also { instance = it }
            }
    }

    private val db = context.openHubDatabase()
    private val dao get() = db.tables()

    /**
     * Bumped after every write, whoever made it.
     *
     * A `MutableStateFlow<Long>` rather than a `SharedFlow`: a reader that
     * subscribes late must still see the current value, or a screen opened after
     * an edit would show the table as it was. The number itself is not
     * meaningful; only "it moved" is — the same contract as the LAN revision.
     */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    private fun notifyChanged() {
        changes.value = changes.value + 1L
    }

    suspend fun tables(): List<Table> =
        dao.metas().map { meta ->
            // The menu needs titles, not cells, but a caller showing a preview
            // needs one cell. Loading both here is simpler than two shapes and
            // costs one indexed query per table.
            val cells = dao.cells(meta.id)
            meta.toModel(cells)
        }

    suspend fun table(id: String): Table? {
        val meta = dao.meta(id) ?: return null
        return meta.toModel(dao.cells(id))
    }

    suspend fun upsert(table: Table) {
        dao.upsertMeta(table.toMeta())
        // Cells are the content: a wholesale upsert (import, restore) replaces
        // them, an ordinary edit goes through writeCell instead.
        for ((key, cell) in table.cells) {
            dao.upsertCell(
                TableCellEntity(table.id, key.row, key.col, cell.text, cell.colorIndex)
            )
        }
        notifyChanged()
    }

    suspend fun delete(id: String) {
        dao.delete(id)
        notifyChanged()
    }

    suspend fun writeCell(tableId: String, row: Int, col: Int, text: String, colorIndex: Int) {
        // The DAO turns "empty and uncoloured" into a delete, so an erased cell
        // does not keep the grid extended forever.
        dao.writeCell(tableId, row, col, text, colorIndex)
        dao.meta(tableId)?.let {
            dao.upsertMeta(it.copy(updatedAt = System.currentTimeMillis()))
        }
        // After the write, not before: an observer that reloads on the signal
        // must read the new cell, or it caches the old one and never hears about
        // the change again.
        notifyChanged()
    }

    private fun TableMetaEntity.toModel(cells: List<TableCellEntity>): Table {
        val map = HashMap<CellKey, Cell>(cells.size)
        for (c in cells) {
            map[CellKey(c.row, c.col)] = Cell(c.text, c.colorIndex)
        }
        return Table(
            id = id,
            title = title,
            // Unknown ids fall back rather than throwing: the database can hold
            // a row written by a build with an axis this one no longer has.
            rowAxis = Axis.from(rowAxis) ?: Axis.NUMBER,
            colAxis = Axis.from(colAxis) ?: Axis.NUMBER,
            cells = map,
            kind = Kind.from(kind),
            rows = rows,
            cols = cols,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    private fun Table.toMeta() = TableMetaEntity(
        id = id,
        title = title,
        rowAxis = rowAxis.id,
        colAxis = colAxis.id,
        kind = kind.id,
        rows = rows,
        cols = cols,
        ord = 0,
        createdAt = createdAt,
        updatedAt = System.currentTimeMillis(),
    )
}
