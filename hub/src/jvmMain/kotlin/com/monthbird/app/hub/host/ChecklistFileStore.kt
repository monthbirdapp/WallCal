package com.monthbird.app.hub.host

import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Item
import com.monthbird.app.checklist.Kind
import com.monthbird.app.checklist.Leftover
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * Checklists for the headless host.
 *
 * A file per list, for the same reason [TableFileStore] uses one per table: this
 * host has no database and rewrites a whole file per write, so the *file* has to
 * be the unit of granularity. Ticking the eggs rewrites the shopping list, not
 * every list the household owns.
 *
 * The id discipline is the same too — ids arrive from the wire and become
 * filenames, so they are constrained before they reach a path.
 *
 * This is a backend for [com.monthbird.app.hub.lan.HubStore], not a second
 * implementation of it: the routes cannot tell which host they are on.
 */
class ChecklistFileStore(private val dir: File) {

    private val lock = Any()
    private val listsDir = File(dir, "checklists").apply { mkdirs() }

    // ---- reads --------------------------------------------------------------

    fun lists(): List<Checklist> = synchronized(lock) {
        listsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                // One unreadable list must not hide the others: it is reported by
                // being absent, and the rest still draw.
                runCatching { read(file) }.getOrNull()
            }
            .sortedWith(compareBy({ kindOrder(it.kind) }, { it.createdAt }))
    }

    fun list(id: String): Checklist? = synchronized(lock) {
        if (!isSafeId(id)) return null
        val file = file(id)
        if (!file.isFile) null else runCatching { read(file) }.getOrNull()
    }

    fun upsert(list: Checklist) {
        synchronized(lock) {
            if (!isSafeId(list.id)) return
            write(file(list.id), list)
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            if (!isSafeId(id)) return
            file(id).delete()
        }
    }

    /** Sets or clears the whole list's day; with one, the record is a task. */
    fun schedule(id: String, due: LocalDate?) {
        synchronized(lock) {
            val current = list(id) ?: return
            write(file(id), current.scheduledFor(due))
        }
    }

    /**
     * Puts the task in a slot, or takes it out of one.
     *
     * Refused without a day, the same rule the Android store applies — a slot
     * with no date cannot be drawn, and the two hosts must not disagree about
     * whether such a record is legal.
     */
    fun setSlot(id: String, startMinute: Int?, durationMinutes: Int) {
        synchronized(lock) {
            val current = list(id) ?: return
            write(file(id), current.withSlot(startMinute, durationMinutes))
        }
    }

    /** Sets or clears "ping me at", leaving any slot alone. */
    fun setReminder(id: String, minute: Int?) {
        synchronized(lock) {
            val current = list(id) ?: return
            write(file(id), current.withReminder(minute))
        }
    }

    /** Assigns the task to a member fingerprint, or clears it with "". */
    fun setAssignee(id: String, assignee: String) {
        synchronized(lock) {
            val current = list(id) ?: return
            write(file(id), current.assignedTo(assignee))
        }
    }

    /**
     * Appends an item and returns its id.
     *
     * Minted inside the lock: two concurrent appends would otherwise read the
     * same list and be handed the same id.
     */
    fun addItem(listId: String, text: String, colorIndex: Int): String? = synchronized(lock) {
        val current = list(listId) ?: return null
        val trimmed = text.trim()
        if (trimmed.isEmpty() || current.items.size >= Checklist.MAX_ITEMS) return null
        val id = Checklist.newItemId(current.items)
        write(
            file(listId),
            current.withItems(current.items + Item(id = id, text = trimmed, colorIndex = colorIndex)),
        )
        id
    }

    /**
     * One item: tick, rename, re-day or remove.
     *
     * Read-modify-write of a single list, which is what a file per list buys.
     */
    fun writeItem(
        listId: String,
        itemId: String,
        text: String?,
        done: Boolean?,
        remove: Boolean,
    ) {
        synchronized(lock) {
            val current = list(listId) ?: return
            val item = current.item(itemId) ?: return
            val next = when {
                remove -> current.removing(itemId)
                // Empty text removes, the same rule the wall's editor applies.
                text != null && text.trim().isEmpty() -> current.removing(itemId)
                else -> current.withItems(
                    current.items.map {
                        if (it.id != itemId) {
                            it
                        } else {
                            it.copy(
                                text = text?.trim() ?: item.text,
                                done = done ?: item.done,
                            )
                        }
                    }
                )
            }
            write(file(listId), next)
        }
    }

    /**
     * Closes a list, applying [leftover] to the lines never ticked.
     *
     * Written as one operation: the finished list and the carried copy must both
     * land or neither, or an item exists in neither list for a moment.
     */
    fun close(listId: String, leftover: Leftover, carryTitle: String?): String? = synchronized(lock) {
        val current = list(listId) ?: return null
        val nextId = if (leftover == Leftover.NEXT_TIME && current.remaining.isNotEmpty()) {
            freshId("${current.kind.id}_next")
        } else {
            null
        }
        val closing = current.closing(leftover, nextTimeId = nextId, nextTimeTitle = carryTitle)
        write(file(listId), closing.finished)
        closing.carried?.let { write(file(it.id), it) }
        closing.carried?.id
    }

    // ---- serialisation ------------------------------------------------------

    private fun read(file: File): Checklist {
        val o = JSONObject(file.readText())
        val items = ArrayList<Item>()
        val arr = o.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val it = arr.getJSONObject(i)
            items.add(
                Item(
                    id = it.getString("id"),
                    text = it.optString("text"),
                    done = it.optBoolean("done", false),
                    // A malformed date reads as "no date" rather than throwing:
                    // a list is not worth crashing over, and the line is still
                    // usable without its day.
                    due = it.optString("due").takeIf { s -> s.isNotEmpty() }
                        ?.let { s -> runCatching { LocalDate.parse(s) }.getOrNull() },
                    colorIndex = it.optInt("color", -1),
                )
            )
        }
        return Checklist(
            id = o.getString("id"),
            title = o.optString("title"),
            items = items,
            kind = Kind.from(o.optString("kind")),
            due = o.optString("due").takeIf { it.isNotEmpty() }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            // 0 is not a legal minute count for "no slot" — absent means absent
            // — so the JSON stores -1 for none and the reader maps it to null.
            startMinute = o.optInt("start_minute", -1).takeIf { it >= 0 },
            durationMinutes = o.optInt("duration_minutes", 60),
            remindMinute = o.optInt("remind_minute", -1).takeIf { it >= 0 },
            assignee = o.optString("assignee"),
            done = o.optBoolean("done", false),
            createdAt = o.optLong("created_at"),
            updatedAt = o.optLong("updated_at"),
        )
    }

    private fun write(file: File, list: Checklist) {
        val items = JSONArray()
        list.items.forEach { item ->
            items.put(
                JSONObject()
                    .put("id", item.id)
                    .put("text", item.text)
                    .put("done", item.done)
                    .put("color", item.colorIndex)
                    .put("due", item.due?.toString().orEmpty())
            )
        }
        val o = JSONObject()
            .put("id", list.id)
            .put("title", list.title)
            .put("kind", list.kind.id)
            .put("due", list.due?.toString().orEmpty())
            .put("start_minute", list.startMinute ?: -1)
            .put("duration_minutes", list.durationMinutes)
            .put("remind_minute", list.remindMinute ?: -1)
            .put("assignee", list.assignee)
            .put("done", list.done)
            .put("created_at", list.createdAt)
            .put("updated_at", list.updatedAt)
            .put("items", items)

        // Temp file + rename: a power cut leaves the old list or the new one,
        // never half of either.
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(o.toString())
            tmp.delete()
        }
    }

    /** An id not already taken: "shopping_next", then "shopping_next_2". */
    private fun freshId(base: String): String {
        if (!file(base).exists()) return base
        var n = 2
        while (file("${base}_$n").exists()) n++
        return "${base}_$n"
    }

    /**
     * Ids come from the wire, so they are constrained before they reach a path.
     *
     * Without this an id of `../../hub-state` would let a controller write
     * anywhere the process can.
     */
    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    private fun file(id: String) = File(listsDir, "$id.json")

    /** Menu order: shopping first, then chores, packing, todo, the rest. */
    private fun kindOrder(kind: Kind): Int = when (kind) {
        Kind.SHOPPING -> 0
        Kind.CHORES -> 1
        Kind.PACKING -> 2
        Kind.TODO -> 3
        Kind.CUSTOM -> 4
    }
}
