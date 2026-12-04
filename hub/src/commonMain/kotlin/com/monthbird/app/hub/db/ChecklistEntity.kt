package com.monthbird.app.hub.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One checklist item.
 *
 * One row per item, for the same reason a table stores one row per cell: a tick
 * is a single-row write, and on the 1 GB panel the write is the slow part of the
 * gesture.
 *
 * Different from a table cell in what identifies it: [id] is an opaque string,
 * not a position. A list is walked in the order a person typed, so deleting the
 * second item must not renumber the third — a phone that ticked "i4" one second
 * ago must still be ticking "i4" now. [ord] carries the display order so the id
 * can stay stable.
 */
@Entity(
    tableName = "checklist_items",
    primaryKeys = ["list_id", "item_id"],
    indices = [Index(value = ["list_id"])],
)
data class ChecklistItemEntity(
    @ColumnInfo(name = "list_id") val listId: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    val text: String,
    /**
     * Ticked off.
     *
     * A ticked item is kept, not removed: unticking has to put it back where it
     * was, and a shopping list that lost its order on a mis-tap is worse than a
     * row that stays in the database.
     */
    val done: Boolean = false,
    @ColumnInfo(name = "color_index") val colorIndex: Int = -1,
    /**
     * Due day as an ISO date string, or empty for an undated list line.
     *
     * Empty string rather than null: Room's primitive columns and the JVM host
     * share this schema, and a nullable TEXT compares unreliably across the two
     * drivers. The domain type is `LocalDate?`; only the column is flat.
     *
     * An item with a date *is* a task — see [com.monthbird.app.checklist.Item].
     */
    val due: String = "",
    /** Position in the list; the whole point of a list over a table. */
    val ord: Int = 0,
)

/**
 * A checklist's identity, with no items.
 *
 * Split from the items so listing lists for the menu is a small query, exactly
 * as [TableMetaEntity] is split from its cells.
 */
@Entity(tableName = "checklists")
data class ChecklistMetaEntity(
    @PrimaryKey val id: String,
    val title: String,
    val kind: String,
    /**
     * The day the whole list is due, as an ISO date, or "" for none.
     *
     * A list with a date is a task: "买菜" is a checklist, "买菜 on Saturday" is
     * a task whose body is that checklist. Empty string rather than NULL for
     * the same reason as the item column — one representation across both hosts.
     */
    val due: String = "",
    /** The list was closed as a whole, which is not the same as all items ticked. */
    val done: Boolean = false,
    /**
     * Minutes since midnight the task starts, or null for a whole-day task.
     *
     * Nullable on purpose, unlike [due]: here null *is* the meaning ("no slot"),
     * and there is no second driver that needs a flat representation. A row with
     * a start is drawn as a block; without it the task claims only the day.
     */
    @ColumnInfo(name = "start_minute") val startMinute: Int? = null,
    /** Slot length in minutes; only meaningful with [startMinute]. */
    @ColumnInfo(name = "duration_minutes") val durationMinutes: Int = 60,
    /**
     * Minutes since midnight to remind, or null for none.
     *
     * Independent of [startMinute]: "put the bins out, remind at 09:00" has a
     * reminder and no slot.
     */
    @ColumnInfo(name = "remind_minute") val remindMinute: Int? = null,
    /**
     * Who does it, as a member fingerprint, or "" for nobody in particular.
     *
     * A field and not a foreign key: a member can be removed from the wall while
     * the task stays, and a dangling fingerprint that draws as "unassigned" is
     * better than a cascaded delete of the household's shopping list.
     */
    val assignee: String = "",
    /** Stable order for the menu; a new list goes to the end. */
    val ord: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
