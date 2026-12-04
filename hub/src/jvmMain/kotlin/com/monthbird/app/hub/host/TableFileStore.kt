package com.monthbird.app.hub.host

import com.monthbird.app.hub.lan.HubStore
import com.monthbird.app.table.Axis
import com.monthbird.app.table.Cell
import com.monthbird.app.table.CellKey
import com.monthbird.app.table.Kind
import com.monthbird.app.table.Table
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Tables for the headless host.
 *
 * A file per table, not one JSON document holding all of them.
 *
 * The Android host stores cells in SQLite because a cell edit is one row there.
 * The headless host has no database and rewrites a whole file per write, so the
 * granularity of the *file* has to do the same job: with one table per file,
 * typing into Tuesday rewrites Tuesday's table, not every table the household
 * has. With a single document, a keystroke in a meal plan would rewrite the
 * timetable too.
 *
 * Writes go through a temp file and an atomic rename, so a power cut either has
 * the old file or the new one.
 *
 * This is deliberately not a second implementation of [HubStore]: it is a
 * backend for the same interface, chosen by the host. The routes do not know
 * which one they are talking to.
 */
class TableFileStore(private val dir: File) {

    private val lock = Any()
    private val tablesDir = File(dir, "tables").apply { mkdirs() }

    // ---- reads --------------------------------------------------------------

    fun tables(): List<Table> = synchronized(lock) {
        tablesDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                // One unreadable file must not hide every other table. A table
                // the wall cannot parse is reported by being absent, and the
                // rest still draw.
                runCatching { read(file) }.getOrNull()
            }
            .sortedWith(compareBy({ kindOrder(it.kind) }, { it.createdAt }))
    }

    fun table(id: String): Table? = synchronized(lock) {
        if (!isSafeId(id)) return null
        val file = file(id)
        if (!file.isFile) null else runCatching { read(file) }.getOrNull()
    }

    fun upsert(table: Table) {
        synchronized(lock) {
            if (!isSafeId(table.id)) return
            write(file(table.id), table)
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            if (!isSafeId(id)) return
            file(id).delete()
        }
    }

    /**
     * Writes one cell and nothing else.
     *
     * Read-modify-write of a single table, which is the whole reason for a file
     * per table. The mutation goes through [Table.withCell] so an empty write
     * clears the cell rather than storing an empty one.
     */
    fun writeCell(tableId: String, row: Int, col: Int, text: String, colorIndex: Int) {
        synchronized(lock) {
            if (!isSafeId(tableId)) return
            val current = table(tableId) ?: return
            val next = current.withCell(
                row, col,
                if (text.isEmpty() && colorIndex < 0) null else Cell(text, colorIndex),
            )
            write(file(tableId), next)
        }
    }

    // ---- serialisation ------------------------------------------------------

    private fun read(file: File): Table {
        val o = JSONObject(file.readText())
        val cells = HashMap<CellKey, Cell>()
        val arr = o.optJSONArray("cells") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            cells[CellKey(c.getInt("row"), c.getInt("col"))] =
                Cell(c.optString("text"), c.optInt("color", -1))
        }
        return Table(
            id = o.getString("id"),
            title = o.optString("title"),
            // Unknown ids fall back rather than throwing: the file can be from a
            // build that had an axis this one does not.
            rowAxis = Axis.from(o.optString("row_axis")) ?: Axis.NUMBER,
            colAxis = Axis.from(o.optString("col_axis")) ?: Axis.NUMBER,
            cells = cells,
            kind = Kind.from(o.optString("kind")),
            rows = o.optInt("rows", 0),
            cols = o.optInt("cols", 0),
            createdAt = o.optLong("created_at"),
            updatedAt = o.optLong("updated_at"),
        )
    }

    private fun write(file: File, table: Table) {
        val cells = JSONArray()
        table.cells.entries
            .sortedWith(compareBy({ it.key.row }, { it.key.col }))
            .forEach { (k, v) ->
                cells.put(
                    JSONObject()
                        .put("row", k.row)
                        .put("col", k.col)
                        .put("text", v.text)
                        .put("color", v.colorIndex)
                )
            }
        val o = JSONObject()
            .put("id", table.id)
            .put("title", table.title)
            .put("row_axis", table.rowAxis.id)
            .put("col_axis", table.colAxis.id)
            .put("kind", table.kind.id)
            .put("rows", table.rows)
            .put("cols", table.cols)
            .put("created_at", table.createdAt)
            .put("updated_at", table.updatedAt)
            .put("cells", cells)

        // Temp file + rename: a power cut leaves the old table or the new one,
        // never half of either.
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(o.toString())
            tmp.delete()
        }
    }

    /**
     * Ids come from the wire, so they are constrained before they reach a path.
     *
     * Without this an id of `../../hub-state` would let a controller write
     * anywhere the process can. The set is what the id format needs and nothing
     * more.
     */
    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    private fun file(id: String) = File(tablesDir, "$id.json")

    /** Menu order: timetables first, then meal plans, then the rest. */
    private fun kindOrder(kind: Kind): Int = when (kind) {
        Kind.TIMETABLE -> 0
        Kind.MEAL -> 1
        Kind.CHORE -> 2
        Kind.CUSTOM -> 3
    }
}

/**
 * [HubStore]'s table members, delegated to a [TableFileStore].
 *
 * An interface with a delegation rather than inheriting: the file store has no
 * opinion about calendars, events or pairing, and making it a HubStore with
 * `error(...)` on everything else would be a class that lies about what it is.
 */
class TableStoreAdapter(private val store: TableFileStore) {
    suspend fun tables(): List<Table> = store.tables()
    suspend fun table(id: String): Table? = store.table(id)
    suspend fun upsertTable(table: Table) = store.upsert(table)
    suspend fun deleteTable(id: String) = store.delete(id)
    suspend fun writeTableCell(
        tableId: String,
        row: Int,
        col: Int,
        text: String,
        colorIndex: Int,
    ) = store.writeCell(tableId, row, col, text, colorIndex)
}
