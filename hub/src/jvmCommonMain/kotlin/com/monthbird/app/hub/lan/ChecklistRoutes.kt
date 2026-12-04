package com.monthbird.app.hub.lan

import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Item
import com.monthbird.app.checklist.Kind
import com.monthbird.app.checklist.Leftover
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.time.LocalDate

/**
 * `/checklists`: the wall's shopping lists, chores and packing lists.
 *
 * A checklist is content, like a table, so this is CRUD rather than a page. What
 * makes it different from a table — and from a calendar — is one thing:
 *
 * > a list with a due day **is** a task.
 *
 * That is why [schedule] exists instead of a separate `/tasks` surface. "买菜"
 * and "周六买菜" are the same record; promoting one to a task is setting a date,
 * not moving it between stores. A second endpoint would mean a copy, two
 * revisions, and a window where the list exists as both.
 *
 * Three deliberate choices:
 *
 *  - **Writes are per item.** [writeItem] is what a phone's tick and the wall's
 *    tap both produce; a "replace the list" endpoint would make one tick rewrite
 *    every line and overwrite a concurrent edit to another line.
 *  - **Items are addressed by id, not index.** Deleting item 2 must not
 *    renumber item 3, or a tick sent a second earlier lands on the wrong line.
 *  - **Closing is its own endpoint with an explicit leftover choice.** The three
 *    answers to "what about the lines nobody ticked" are different products;
 *    defaulting would silently lose something the user typed.
 */
class ChecklistRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): LanResponse {
        // A timetable can be read by a viewer; so can a shopping list.
        denied(ControllerRole.VIEWER)?.let { return it }
        val lists = runBlocking { ctx.store.checklists() }
        val builder = HubApi.ChecklistListResponse.newBuilder()
        lists.forEach { builder.addLists(view(it)) }
        // Which list the wall shows, so a controller can offer "edit what is on
        // screen" without a second request.
        val current = runBlocking {
            ctx.store.settingsFlow.first()["checklist_id"].orEmpty()
        }
        if (current.isNotEmpty()) builder.setCurrentId(current)
        return respond(builder.build())
    }

    fun write(request: HubApi.ChecklistWrite): LanResponse {
        denied(ControllerRole.EDITOR)?.let { return it }
        val id = request.id.trim()
        if (id.isEmpty()) return badRequest("id is required")
        // Constrained here, not in each backend: an id becomes a filename on the
        // headless host and a path segment on the wire.
        if (!id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            return badRequest("id may only contain letters, digits, '-' and '_'")
        }

        val store = ctx.store
        val existing = runBlocking { store.checklist(id) }
        return withGate(request.context) { opId ->
            if (request.remove) {
                if (existing == null) return@withGate ack()
                runBlocking { store.deleteChecklist(id) }
                ctx.bump(type = "checklist", action = "delete", opId = opId)
                return@withGate ack()
            }

            // Refuse a typo rather than creating a second list with the same
            // name: an id that does not exist has to be created on purpose.
            if (existing == null && request.title.isEmpty() && request.kind.isEmpty()) {
                return@withGate badRequest("no such list '$id'")
            }

            val now = System.currentTimeMillis()
            val title = request.title.trim().ifEmpty {
                existing?.title ?: Kind.from(request.kind).defaultTitle
            }
            val kind = if (request.kind.isNotEmpty()) Kind.from(request.kind)
            else existing?.kind ?: Kind.CUSTOM

            val next = Checklist(
                id = id,
                title = title,
                items = existing?.items ?: emptyList(),
                kind = kind,
                // A title edit must not reschedule the list. `due` is optional on
                // the wire precisely so absent means "leave alone".
                due = if (request.hasDue()) {
                    request.due.takeIf { it.isNotEmpty() }
                        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                } else {
                    existing?.due
                },
                // Same "absent means leave alone" rule for the three time fields.
                // A negative minute is the wire's way of saying "clear it" —
                // protobuf optional scalars cannot distinguish "unset" from 0,
                // and 0 is midnight, which is a real time.
                startMinute = if (request.hasStartMinute()) {
                    request.startMinute.takeIf { it >= 0 }
                } else {
                    existing?.startMinute
                },
                durationMinutes = if (request.hasDurationMinutes() &&
                    request.durationMinutes > 0
                ) {
                    request.durationMinutes.coerceIn(5, 24 * 60)
                } else {
                    existing?.durationMinutes ?: 60
                },
                remindMinute = if (request.hasRemindMinute()) {
                    request.remindMinute.takeIf { it >= 0 }
                } else {
                    existing?.remindMinute
                },
                assignee = if (request.hasAssignee()) request.assignee.trim().take(64)
                else existing?.assignee.orEmpty(),
                done = existing?.done ?: false,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
            )
            // A slot or reminder with no day cannot be placed: drop them rather
            // than persisting a record the calendar would then have to skip.
            val scheduled = if (next.due == null) {
                next.copy(startMinute = null, remindMinute = null)
            } else {
                next
            }
            runBlocking { store.upsertChecklist(scheduled) }
            ctx.bump(
                type = "checklist",
                action = if (existing == null) "create" else "update",
                opId = opId,
            )
            ack()
        }
    }

    /**
     * One item: append, tick, rename or remove.
     *
     * @param replyItemId when appending, the minted id comes back in the ack
     */
    fun writeItem(request: HubApi.ChecklistItemWrite): LanResponse {
        denied(ControllerRole.EDITOR)?.let { return it }
        val listId = request.listId.trim()
        if (listId.isEmpty()) return badRequest("list_id is required")
        val store = ctx.store
        if (runBlocking { store.checklist(listId) } == null) {
            return badRequest("no such list '$listId'")
        }
        if (request.textOrEmpty().length > MAX_TEXT) {
            return badRequest("item text may not exceed $MAX_TEXT characters")
        }

        return withGate(request.context) { opId ->
            val itemId = request.itemId.trim()
            if (itemId.isEmpty()) {
                // An append: the store mints the id because two writers can append
                // at once and an id from a list the route read would be handed to
                // both.
                val text = request.textOrEmpty()
                if (text.isBlank()) return@withGate badRequest("text is required to add an item")
                val newId = runBlocking {
                    store.addChecklistItem(listId, text, request.colorIndex)
                } ?: return@withGate badRequest("list '$listId' is full or missing")
                ctx.bump(type = "checklist", action = "add", opId = opId)
                return@withGate respond(
                    HubApi.ChecklistItemAck.newBuilder()
                        .setOk(true)
                        .setItemId(newId)
                        .build()
                )
            }

            runBlocking {
                store.writeChecklistItem(
                    listId = listId,
                    itemId = itemId,
                    // Absent fields mean "leave alone": a tick must not be a
                    // rename with old text, and an edit must not untick.
                    text = if (request.hasText()) request.text else null,
                    done = if (request.hasDone()) request.done else null,
                    colorIndex = request.colorIndex,
                    remove = request.remove,
                )
            }
            ctx.bump(type = "checklist", action = "item", opId = opId)
            ack()
        }
    }

    /**
     * Closes a task, applying the chosen fate to the lines never ticked.
     *
     * No default for the choice: see the class doc. Whatever the caller picks,
     * the finished list and the carried copy are written in one step, so an item
     * is never in neither of them.
     */
    fun close(request: HubApi.ChecklistClose): LanResponse {
        denied(ControllerRole.EDITOR)?.let { return it }
        val listId = request.listId.trim()
        if (listId.isEmpty()) return badRequest("list_id is required")
        val leftover = when (request.leftover) {
            HubApi.ChecklistClose.Leftover.LEFTOVER_KEEP -> Leftover.KEEP
            HubApi.ChecklistClose.Leftover.LEFTOVER_NEXT_TIME -> Leftover.NEXT_TIME
            HubApi.ChecklistClose.Leftover.LEFTOVER_DELETE -> Leftover.DELETE
            else -> return badRequest(
                "leftover is required: KEEP, NEXT_TIME or DELETE"
            )
        }
        val store = ctx.store
        if (runBlocking { store.checklist(listId) } == null) {
            return badRequest("no such list '$listId'")
        }
        return withGate(request.context) { opId ->
            val carried = runBlocking {
                store.closeChecklist(
                    listId,
                    leftover,
                    request.carryTitle.trim().ifEmpty { null },
                )
            }
            ctx.bump(type = "checklist", action = "close", opId = opId)
            respond(
                HubApi.ChecklistItemAck.newBuilder()
                    .setOk(true)
                    .setCarriedListId(carried.orEmpty())
                    .build()
            )
        }
    }

    private fun view(list: Checklist): HubApi.ChecklistView {
        val b = HubApi.ChecklistView.newBuilder()
            .setId(list.id)
            .setTitle(list.title)
            .setKind(list.kind.id)
            .setDue(list.due?.toString().orEmpty())
            .setDone(list.done)
            .setProgress(list.progress)
            .setDurationMinutes(list.durationMinutes)
            .setAssignee(list.assignee)
        // Optional scalars set only when they mean something: a controller that
        // sees "start=0" would draw a midnight block for what is really an
        // undated-in-time task, so absent is the only honest encoding.
        list.startMinute?.let { b.setStartMinute(it) }
        list.remindMinute?.let { b.setRemindMinute(it) }
        list.items.forEach { item ->
            b.addItems(
                HubApi.ChecklistItemView.newBuilder()
                    .setId(item.id)
                    .setText(item.text)
                    .setDone(item.done)
                    .setColorIndex(item.colorIndex)
                    .setDue(item.due?.toString().orEmpty())
            )
        }
        return b.build()
    }

    private fun HubApi.ChecklistItemWrite.textOrEmpty(): String =
        if (hasText()) text else ""

    private companion object {
        /** Longer than a wall line can show; a bound, not a recommendation. */
        const val MAX_TEXT = 200
    }
}
