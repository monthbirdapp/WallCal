package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Item
import com.monthbird.app.checklist.Kind
import com.monthbird.app.hub.db.ChecklistItemEntity
import com.monthbird.app.hub.db.ChecklistMetaEntity
import com.monthbird.app.hub.db.openHubDatabase
import java.time.LocalDate

/**
 * Checklists on the Android wall, in the hub database.
 *
 * Everything here is a one-row write where the gesture is a one-item gesture:
 * a tick is `setDone`, a rename is `setText`, adding is one insert. Only a
 * reorder rewrites rows, and that is a single transaction so observers see one
 * consistent order rather than a half-swapped list.
 *
 * The whole-list writes ([upsert]) exist for import and restore. They are not
 * on any tap path.
 */
class AndroidChecklistStore private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: AndroidChecklistStore? = null

        /**
         * One store per process, so a phone's tick and the wall's tap share one
         * change signal — the same argument as [AndroidTableStore.get].
         */
        fun get(context: Context): AndroidChecklistStore =
            instance ?: synchronized(this) {
                instance ?: AndroidChecklistStore(context.applicationContext).also { instance = it }
            }
    }

    private val db = context.openHubDatabase()
    private val dao get() = db.checklists()

    /** Bumped after every write, whoever made it. See [AndroidTableStore.changes]. */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    private fun notifyChanged() {
        changes.value = changes.value + 1L
    }

    suspend fun lists(): List<Checklist> =
        dao.metas().map { meta -> meta.toModel(dao.items(meta.id)) }

    suspend fun list(id: String): Checklist? {
        val meta = dao.meta(id) ?: return null
        return meta.toModel(dao.items(id))
    }

    /** Replaces a whole list. For import/restore only — not a tap path. */
    suspend fun upsert(list: Checklist) {
        dao.upsertMeta(list.toMeta(ord = 0))
        dao.deleteItems(list.id)
        list.items.forEachIndexed { index, item ->
            dao.upsertItem(item.toEntity(list.id, ord = index))
        }
        notifyChanged()
    }

    suspend fun delete(id: String) {
        dao.delete(id)
        notifyChanged()
    }

    /**
     * Appends one item and returns its id.
     *
     * The id is minted here rather than in the UI because two writers can append
     * at once (a wall tap and a phone), and minting from a list read in the
     * screen would hand both the same id.
     */
    suspend fun addItem(listId: String, text: String, colorIndex: Int = -1): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val existing = dao.items(listId)
        if (existing.size >= Checklist.MAX_ITEMS) return null
        val id = Checklist.newItemId(existing.map { Item(it.itemId, it.text) })
        val ord = (dao.maxOrd(listId) ?: -1) + 1
        dao.upsertItem(
            ChecklistItemEntity(listId, id, trimmed, false, colorIndex, "", ord)
        )
        touch(listId)
        notifyChanged()
        return id
    }

    suspend fun toggle(listId: String, itemId: String, done: Boolean) {
        dao.setDone(listId, itemId, done)
        touch(listId)
        notifyChanged()
    }

    /**
     * Renames an item; blanking it removes the item.
     *
     * The removal lives here so the wall and a phone cannot disagree about what
     * an empty line means — the same rule [Checklist.renaming] applies in the
     * pure model.
     */
    suspend fun renameItem(listId: String, itemId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            dao.deleteItem(listId, itemId)
        } else {
            dao.setText(listId, itemId, trimmed)
        }
        touch(listId)
        notifyChanged()
    }

    suspend fun removeItem(listId: String, itemId: String) {
        dao.deleteItem(listId, itemId)
        touch(listId)
        notifyChanged()
    }

    /** Sets or clears an item's due day: with one it is a task, without one a line. */
    suspend fun setDue(listId: String, itemId: String, due: LocalDate?) {
        dao.setDue(listId, itemId, due?.toString().orEmpty())
        touch(listId)
        notifyChanged()
    }

    /** Moves an item by [delta] slots and rewrites the order in one transaction. */
    suspend fun move(listId: String, itemId: String, delta: Int) {
        val items = dao.items(listId).sortedBy { it.ord }
        val from = items.indexOfFirst { it.itemId == itemId }
        if (from < 0) return
        val to = (from + delta).coerceIn(0, items.lastIndex)
        if (to == from) return
        val ids = items.map { it.itemId }.toMutableList()
        ids.add(to, ids.removeAt(from))
        dao.reorder(listId, ids)
        touch(listId)
        notifyChanged()
    }

    suspend fun clearDone(listId: String) {
        dao.clearDone(listId)
        touch(listId)
        notifyChanged()
    }

    /**
     * Schedules or unschedules the whole list.
     *
     * With a date the list is a task ("买菜 on Saturday"); without one it is a
     * plain checklist. One column, so the two cannot drift apart.
     *
     * Clearing the day clears the slot and the reminder too — a time with no day
     * cannot be placed, and leaving one behind would bring back a block the next
     * time this list is scheduled.
     */
    suspend fun schedule(listId: String, due: LocalDate?) {
        val meta = dao.meta(listId) ?: return
        dao.setSchedule(
            id = listId,
            due = due?.toString().orEmpty(),
            startMinute = if (due == null) null else meta.startMinute,
            durationMinutes = meta.durationMinutes,
            remindMinute = if (due == null) null else meta.remindMinute,
            now = System.currentTimeMillis(),
        )
        notifyChanged()
    }

    /**
     * Puts the task in a slot, or takes it out of one.
     *
     * Refused without a day: "09:00" with no date cannot be drawn, and inventing
     * today would move the record without being asked.
     */
    suspend fun setSlot(listId: String, startMinute: Int?, durationMinutes: Int = 60) {
        val meta = dao.meta(listId) ?: return
        if (meta.due.isEmpty()) return
        dao.setSchedule(
            id = listId,
            due = meta.due,
            startMinute = startMinute?.coerceIn(0, 23 * 60 + 59),
            durationMinutes = durationMinutes.coerceIn(5, 24 * 60),
            remindMinute = meta.remindMinute,
            now = System.currentTimeMillis(),
        )
        notifyChanged()
    }

    /** Sets or clears "ping me at", leaving any slot alone. */
    suspend fun setReminder(listId: String, minute: Int?) {
        val meta = dao.meta(listId) ?: return
        if (meta.due.isEmpty() && minute != null) return
        dao.setSchedule(
            id = listId,
            due = meta.due,
            startMinute = meta.startMinute,
            durationMinutes = meta.durationMinutes,
            remindMinute = minute?.coerceIn(0, 23 * 60 + 59),
            now = System.currentTimeMillis(),
        )
        notifyChanged()
    }

    /** Assigns the task to a member fingerprint, or clears it with "". */
    suspend fun setAssignee(listId: String, assignee: String) {
        dao.setAssignee(listId, assignee.trim().take(64))
        notifyChanged()
    }

    /** Closes or reopens the list as a whole. */
    suspend fun finish(listId: String, done: Boolean) {
        val meta = dao.meta(listId) ?: return
        dao.upsertMeta(meta.copy(done = done, updatedAt = System.currentTimeMillis()))
        notifyChanged()
    }

    /**
     * Closes a task, applying the caller's choice for the lines never ticked.
     *
     * The carried-forward copy and the finished record are written together:
     * a window where the same item is in neither list is exactly when someone
     * looks at the wall.
     *
     * @param leftover what to do with unticked lines
     * @param carryTitle title for the carried copy; defaults to the same title
     * @return the id of the carried copy, or null when there is none
     */
    suspend fun close(
        listId: String,
        leftover: com.monthbird.app.checklist.Leftover,
        carryTitle: String? = null,
    ): String? {
        val current = list(listId) ?: return null
        // The carried copy needs an id that does not exist yet; only storage
        // knows what does, which is why this is minted here and not in the model.
        val nextId = if (leftover == com.monthbird.app.checklist.Leftover.NEXT_TIME &&
            current.remaining.isNotEmpty()
        ) {
            freshId(current.kind.id)
        } else {
            null
        }
        val closing = current.closing(leftover, nextTimeId = nextId, nextTimeTitle = carryTitle)

        dao.upsertMeta(closing.finished.toMeta(ord = 0))
        // Delete the rows that left this list before writing what stayed: an
        // item moved to the carried copy must not exist in both.
        val keptIds = closing.finished.items.mapTo(HashSet()) { it.id }
        for (item in current.items) {
            if (item.id !in keptIds) dao.deleteItem(listId, item.id)
        }
        closing.finished.items.forEachIndexed { index, item ->
            dao.upsertItem(item.toEntity(listId, ord = index))
        }
        closing.carried?.let { carried ->
            dao.upsertMeta(carried.toMeta(ord = 99))
            carried.items.forEachIndexed { index, item ->
                dao.upsertItem(item.toEntity(carried.id, ord = index))
            }
        }
        notifyChanged()
        return closing.carried?.id
    }

    /** A list id not already taken: "shopping_next", then "shopping_next_2". */
    private suspend fun freshId(base: String): String {
        val used = dao.metas().mapTo(HashSet()) { it.id }
        val first = "${base}_next"
        if (first !in used) return first
        var n = 2
        while ("${first}_$n" in used) n++
        return "${first}_$n"
    }

    suspend fun rename(listId: String, title: String) {
        val meta = dao.meta(listId) ?: return
        dao.upsertMeta(meta.copy(title = title, updatedAt = System.currentTimeMillis()))
        notifyChanged()
    }

    private suspend fun touch(listId: String) {
        dao.meta(listId)?.let {
            dao.upsertMeta(it.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    private fun ChecklistMetaEntity.toModel(items: List<ChecklistItemEntity>): Checklist =
        Checklist(
            id = id,
            title = title,
            items = items.sortedBy { it.ord }.map { it.toModel() },
            kind = Kind.from(kind),
            due = due.takeIf { it.isNotEmpty() }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            startMinute = startMinute,
            durationMinutes = durationMinutes,
            remindMinute = remindMinute,
            assignee = assignee,
            done = done,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    private fun ChecklistItemEntity.toModel(): Item = Item(
        id = itemId,
        text = text,
        done = done,
        // A malformed date reads as "no date" rather than throwing: the row was
        // written by some build, and a list is not worth crashing over.
        due = due.takeIf { it.isNotEmpty() }?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
        },
        colorIndex = colorIndex,
    )

    private fun Checklist.toMeta(ord: Int) = ChecklistMetaEntity(
        id = id,
        title = title,
        kind = kind.id,
        due = due?.toString().orEmpty(),
        done = done,
        startMinute = startMinute,
        durationMinutes = durationMinutes,
        remindMinute = remindMinute,
        assignee = assignee,
        ord = ord,
        createdAt = createdAt,
        updatedAt = System.currentTimeMillis(),
    )

    private fun Item.toEntity(listId: String, ord: Int) = ChecklistItemEntity(
        listId = listId,
        itemId = id,
        text = text,
        done = done,
        colorIndex = colorIndex,
        due = due?.toString().orEmpty(),
        ord = ord,
    )
}
