package com.monthbird.app.hub.lan

import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.table.Axis
import com.monthbird.app.table.Kind
import com.monthbird.app.table.Table
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * `/tables`: the wall's timetables, meal plans and chore charts.
 *
 * A table is content rather than a projection, so this is a normal CRUD surface
 * and not a page like `/occurrences`: the cell *is* the record. That is the whole
 * architectural difference between a calendar and a table, and it shows up here
 * as "one cell write" instead of "an event with a time and a recurrence".
 *
 * Two deliberate choices:
 *
 *  - **Writes are per cell.** [tableCell] exists so tapping a wall cell is one
 *    small write. A "replace the whole table" endpoint would have been simpler
 *    to write and would have made every keystroke rewrite every cell — on the
 *    1 GB panel that is a visible hitch, and it is also how two controllers
 *    editing different cells would overwrite each other.
 *  - **No revision bump on a cell write beyond the hub's own.** A table edit is
 *    a real data change unlike a day selection, so the revision does move; a
 *    controller showing the table refetches, and one showing the calendar is
 *    unaffected because a table is not part of an occurrence page.
 */
class TableRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): LanResponse {
        // Reading is a VIEWER capability: a paired viewer is someone the owner
        // let look at the household's wall, and a timetable is on that wall.
        denied(ControllerRole.VIEWER)?.let { return it }
        val tables = runBlocking { ctx.store.tables() }
        val builder = HubApi.TableListResponse.newBuilder()
        tables.forEach { builder.addTables(view(it)) }
        return respond(builder.build())
    }

    fun write(request: HubApi.TableWrite): LanResponse {
        denied(ControllerRole.EDITOR)?.let { return it }
        val id = request.id.trim()
        if (id.isEmpty()) return badRequest("id is required")
        // Constrained here rather than in each backend: an id becomes a filename
        // on the headless host, and validating it in one place is the difference
        // between a rule and a habit.
        if (!id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            return badRequest("id may only contain letters, digits, '-' and '_'")
        }

        val store = ctx.store
        val existing = runBlocking { store.table(id) }
        // The gate makes a retransmitted create idempotent. A table write is a
        // data change, so unlike a day selection it moves the revision — that is
        // what invalidates a cached /render frame and tells a controller its
        // copy is stale.
        return withGate(request.context) { opId ->
        if (request.remove) {
            if (existing == null) return@withGate ack()
            runBlocking { store.deleteTable(id) }
            ctx.bump(type = "table", action = "delete", opId = opId)
            return@withGate ack()
        }

        val title = request.title.trim().ifEmpty {
            existing?.title ?: Kind.from(request.kind).defaultTitle
        }
        val kind = if (request.kind.isNotEmpty()) Kind.from(request.kind) else existing?.kind ?: Kind.CUSTOM

        val rowAxis = Axis.from(request.rowAxis) ?: existing?.rowAxis ?: kind.rowAxis
        val colAxis = Axis.from(request.colAxis) ?: existing?.colAxis ?: kind.colAxis

        // Refuse an id that does not exist when the caller is not creating one
        // on purpose. Without this a typo in a table id silently creates a
        // second table, and the wall shows two of them with the same name.
        if (existing == null && request.title.isEmpty() && request.kind.isEmpty()) {
            return@withGate badRequest("no such table '$id'")
        }

        var next = Table(
            id = id,
            title = title,
            rowAxis = rowAxis,
            colAxis = colAxis,
            // Preserved on edit: a table write must not wipe the content it is
            // not carrying.
            cells = existing?.cells ?: emptyMap(),
            kind = kind,
            rows = if (request.rows > 0) request.rows else existing?.rows ?: 0,
            cols = if (request.cols > 0) request.cols else existing?.cols ?: 0,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        // A resize is explicit: only when the request carries a size do cells
        // outside it get dropped, so an unrelated title edit cannot silently
        // truncate a table.
        if (request.rows > 0 || request.cols > 0) {
            val rows = if (request.rows > 0) request.rows else next.rowCount()
            val cols = if (request.cols > 0) request.cols else next.colCount()
            if (rows > Table.MAX_DIMENSION || cols > Table.MAX_DIMENSION) {
                return@withGate badRequest("table may not exceed ${Table.MAX_DIMENSION}x${Table.MAX_DIMENSION}")
            }
            next = next.resized(rows, cols)
        }
        runBlocking { store.upsertTable(next) }
        ctx.bump(
            type = "table",
            action = if (existing == null) "create" else "update",
            opId = opId,
        )
        ack()
        }
    }

    fun writeCell(request: HubApi.TableCellWrite): LanResponse {
        denied(ControllerRole.EDITOR)?.let { return it }
        val id = request.tableId.trim()
        if (id.isEmpty()) return badRequest("table_id is required")
        val store = ctx.store
        if (runBlocking { store.table(id) } == null) {
            return badRequest("no such table '$id'")
        }
        if (request.row < 0 || request.row > MAX_INDEX || request.col < 0 || request.col > MAX_INDEX) {
            return badRequest("row and col must be within 0..$MAX_INDEX")
        }
        // Text is bounded because this arrives from the network and is drawn on
        // a wall: an unbounded string is a memory problem on a 1 GB panel and an
        // unreadable cell in any case.
        if (request.text.length > MAX_TEXT) {
            return badRequest("cell text may not exceed $MAX_TEXT characters")
        }
        return withGate(request.context) { opId ->
            runBlocking {
                store.writeTableCell(id, request.row, request.col, request.text, request.colorIndex)
            }
            ctx.bump(type = "table", action = "cell", opId = opId)
            ack()
        }
    }

    private fun view(t: Table): HubApi.TableView {
        val b = HubApi.TableView.newBuilder()
            .setId(t.id)
            .setTitle(t.title)
            .setRowAxis(t.rowAxis.id)
            .setColAxis(t.colAxis.id)
            .setKind(t.kind.id)
            .setRows(t.rowCount())
            .setCols(t.colCount())
        t.cells.entries
            .sortedWith(compareBy({ it.key.row }, { it.key.col }))
            .forEach { (k, v) ->
                b.addCells(
                    HubApi.TableCell.newBuilder()
                        .setRow(k.row)
                        .setCol(k.col)
                        .setText(v.text)
                        .setColorIndex(v.colorIndex)
                )
            }
        return b.build()
    }

    private companion object {
        /**
         * Above anything a wall can draw. A 200x200 table is already absurd; the
         * bound exists so a malformed request cannot make one.
         */
        const val MAX_INDEX = 199

        /** Longer than a wall cell can show; a bound, not a recommendation. */
        const val MAX_TEXT = 200
    }
}
