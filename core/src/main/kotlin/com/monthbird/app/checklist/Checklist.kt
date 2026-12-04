package com.monthbird.app.checklist

/**
 * A checklist on the wall: shopping list, chores, packing list.
 *
 * ## List, task, event — one record, three readings
 *
 * A household's real case:
 *
 *     "买菜"  (a checklist)
 *        ├ 牛奶          <- what to buy, ticked one by one
 *        ├ 鸡蛋
 *        └ 青菜
 *
 *     …and then someone says *Saturday*. The same record now means
 *     "go shopping on Saturday" — a **task** whose body is the list.
 *
 * So the date is a property of the **list**, not of each line. That is the
 * whole design:
 *
 *  - A **checklist** has a title and items and no date. It is true until it is
 *    emptied; nothing schedules it.
 *  - A **task** is the same record with a [due] day. The task is the *list*
 *    ("买菜"), and its items are the checklist you work through, which is why
 *    a task can be "done" while some items are still unticked (you went, they
 *    were out of eggs) and why the wall can show "3 of 5" against one task.
 *  - An **event** has a *time* and occupies a slot. A task is "due Saturday";
 *    an event is "Saturday 09:00–10:00". A task never draws a timeline block,
 *    because it does not claim a slot — it claims a day.
 *
 * Items may *also* carry their own [Item.due] for lists that span days (a
 * weekly chore chart where the bins go out Tuesday and the floors are
 * Saturday). That is a refinement, not the main mechanism.
 *
 * Splitting these into two stores would mean a shopping list "becomes" a task
 * by being copied between them, with two revisions and a window where it exists
 * as both. One record with an optional date cannot get out of sync with itself.
 *
 * ## How much time it was given
 *
 * "When" is not one thing, and the wall draws each answer differently:
 *
 *  - no [due]            → a checklist. Nothing on the calendar.
 *  - [due] only          → a task on that day, drawn as an all-day item.
 *  - [due] + [remindMinute] → a task that pings at a time. Still all-day on the
 *    calendar (it claims the day, not a slot), with the time shown so
 *    "09:00 提醒" is readable at a glance.
 *  - [due] + [startMinute] → a task with a slot: drawn like an event's block but
 *    marked as a task. This is the case that needs a start *and* a duration.
 *
 * The distinction matters because a task claims a day and may also occupy part
 * of it; an event only ever occupies a slot. Keeping [startMinute] optional is
 * what lets one record be a shopping list on Monday and "Saturday 09:00–10:00,
 * 去超市" without becoming a second kind of record.
 *
 * Items never carry a time. A big task that needs timed sub-steps is more than
 * one list (the user's own rule): "装修" is a list whose items are "约工长",
 * and each of those is expensive enough to be its own record.
 *
 * ## Why it is not a one-column table
 *
 * Three things separate this from a [com.monthbird.app.table.Table], and all
 * three are why it is not just a one-column table:
 *
 *  - **Rows are items, not cells.** A table's cell is a slot in a grid that
 *    exists whether or not it holds anything; a list has no empty tail, and
 *    deleting an entry shifts the ones below it. A 3-item shopping list is not
 *    a 3x1 table with two blank rows.
 *  - **Every item carries state.** "Done" is a property of the item, not a
 *    colour and not a separate column. That is the whole point of a chore
 *    chart: the interesting thing on the wall is what is *left*.
 *  - **Order is the user's, not geometry's.** A shopping list is walked in the
 *    order the aisles are; a table's row 3 means "period 3". Reordering is a
 *    normal edit here, and meaningless there.
 *
 * What a checklist shares with a table is the storage argument: it is content,
 * so the wall owns it, an edit bumps a revision, and a cell edit writes one row.
 *
 * An item has its own id rather than an index so that adding or removing one
 * does not renumber the rest — and so a paired phone's tick of item 3 still
 * means the same item after someone deletes item 1.
 */
data class Checklist(
    val id: String,
    val title: String,
    /** In display order; the position in this list *is* the order. */
    val items: List<Item>,
    val kind: Kind = Kind.CUSTOM,
    /**
     * The day this whole list must be dealt with, or null for an undated list.
     *
     * Setting it is what turns a checklist into a task: "买菜" is a list, and
     * "买菜 on Saturday" is a task. A *date*, not an instant — the time of day,
     * when there is one, lives in [startMinute] and [remindMinute].
     */
    val due: java.time.LocalDate? = null,
    /**
     * Minutes since midnight the task starts, or null for a whole-day task.
     *
     * Present, the task claims a slot and is drawn like an event's block (marked
     * as a task). Absent, it claims only the day. Only meaningful with [due].
     */
    val startMinute: Int? = null,
    /** How long the slot lasts, when [startMinute] is set. */
    val durationMinutes: Int = 60,
    /**
     * Minutes since midnight to remind, or null for none.
     *
     * Separate from [startMinute] on purpose: "remind me at 09:00" is a thing
     * people want for a whole-day task ("put the bins out"), and folding the two
     * would force every reminder to also become an occupied slot. When both are
     * set the reminder is simply the reminder *for* the slot.
     */
    val remindMinute: Int? = null,
    /**
     * Who does it, keyed by [com.monthbird.app.hub.model.MemberProfile.fingerprint].
     *
     * Empty means "nobody in particular". Assignment is what makes a record read
     * as *a task for Dad* rather than *the household's list*, but it changes no
     * storage and no placement: a list assigned to someone without a date is
     * still just a list, which is exactly why this is a field and not a store.
     */
    val assignee: String = "",
    /**
     * The list itself is finished, as opposed to all its items being ticked.
     *
     * Both are possible and they mean different things: you went shopping and
     * bought almost everything, so the task is done while one item stays
     * unticked; or every item is ticked and the task is therefore done. Kept
     * explicit because "done" is a decision, not a sum.
     */
    val done: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val key: String get() = "checklist:$id"

    /** Items still to do. What the wall summarises, and what a "hide done" shows. */
    val remaining: List<Item> get() = items.filter { !it.done }

    val doneCount: Int get() = items.count { it.done }

    val isEmpty: Boolean get() = items.isEmpty()

    /** True when everything on a non-empty list is ticked. */
    val allDone: Boolean get() = items.isNotEmpty() && doneCount == items.size

    /**
     * A list with a date is a task.
     *
     * The single predicate the wall, the protocol and a paired phone all use to
     * decide whether this record belongs on a calendar day. Having one name for
     * it is what stops "is this a task?" being answered differently in two
     * places.
     */
    val isTask: Boolean get() = due != null

    /**
     * True when the task also claims a time of day and is drawn as a block.
     *
     * A task without one still appears on its day — it is a task the moment it
     * has a date — but only an explicit start gives it a slot in the timeline.
     */
    val hasSlot: Boolean get() = due != null && startMinute != null

    /**
     * True for "remind me at 09:00" with no occupied slot.
     *
     * The wall shows the reminder time next to an all-day task rather than
     * drawing a block, because nothing is being held for that hour.
     */
    val isReminderOnly: Boolean get() = due != null && startMinute == null && remindMinute != null

    /** End of the slot in minutes from midnight; only meaningful with [startMinute]. */
    val endMinute: Int? get() = startMinute?.let { (it + durationMinutes).coerceAtMost(24 * 60) }

    /** Finished either way — the list was closed, or every line is ticked. */
    val isCompleted: Boolean get() = done || allDone

    /** "3 / 5" for a task badge, without the caller counting. */
    val progress: String get() = "$doneCount / ${items.size}"

    /**
     * Items that carry a date — the tasks, as opposed to the plain list lines.
     *
     * Not a separate store: this is a view of the same items. A chore chart with
     * no dates is a checklist; give three of its lines a due day and those three
     * also appear on the calendar, while the rest stay a list.
     */
    val tasks: List<Item> get() = items.filter { it.due != null }

    /** Undated items: what is left when the tasks are taken out. */
    val notes: List<Item> get() = items.filter { it.due == null }

    /** Unticked items due on or before [day], for a "today" band on the wall. */
    fun dueBy(day: java.time.LocalDate): List<Item> =
        items.filter { !it.done && it.due != null && !it.due.isAfter(day) }

    /**
     * Schedules or unschedules the whole list.
     *
     * With a day it is a task on that day; clearing the day turns it back into a
     * plain checklist. Nothing else about the record changes, which is the point
     * of keeping one model.
     */
    fun scheduledFor(day: java.time.LocalDate?): Checklist =
        copy(
            due = day,
            // Clearing the date clears the time with it. A slot with no day is
            // not a thing anyone means, and leaving it would resurrect at the
            // next scheduling as a surprise block.
            startMinute = if (day == null) null else startMinute,
            remindMinute = if (day == null) null else remindMinute,
            updatedAt = System.currentTimeMillis(),
        )

    /**
     * Puts the task in a slot, or takes it out of one.
     *
     * [start] is minutes since midnight. Setting it requires a [due] day — a slot
     * without a day cannot be placed — so this refuses rather than inventing
     * "today", which would move the record behind the user's back.
     */
    fun withSlot(start: Int?, durationMinutes: Int = this.durationMinutes): Checklist {
        if (due == null) return this
        return copy(
            startMinute = start?.coerceIn(0, 23 * 60 + 59),
            durationMinutes = durationMinutes.coerceIn(5, 24 * 60),
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Sets or clears the reminder time, leaving any slot alone.
     *
     * Kept separate from [withSlot] so "remind me at 08:00 but do it whenever
     * Saturday" stays expressible.
     */
    fun withReminder(minute: Int?): Checklist = copy(
        remindMinute = minute?.coerceIn(0, 23 * 60 + 59),
        updatedAt = System.currentTimeMillis(),
    )

    /** Assigns the task, or unassigns it with a blank fingerprint. */
    fun assignedTo(fingerprint: String): Checklist =
        copy(assignee = fingerprint.trim().take(64), updatedAt = System.currentTimeMillis())

    /** Closes or reopens the list as a whole. */
    fun finishing(done: Boolean = true): Checklist =
        copy(done = done, updatedAt = System.currentTimeMillis())

    /**
     * Closes the list, deciding what happens to lines that were never ticked.
     *
     * This is the moment the two meanings of "done" collide, so the product
     * asks instead of guessing. You went shopping: most things bought, the shop
     * was out of eggs. Now what?
     *
     *  - [Leftover.KEEP] — the task is finished, the unticked lines stay on it
     *    as a record of what was missed. Nothing is lost, and the list is not
     *    reopened by a tidy-up.
     *  - [Leftover.DELETE] — finished, and the leftovers go. A one-off list
     *    ("packing for the trip") has no second use.
     *  - [Leftover.NEXT_TIME] — finished *and* carried forward: the unticked
     *    lines move to a fresh, undated copy for next time. This is the case
     *    that makes a checklist feel like it belongs to a household rather than
     *    a to-do app — the eggs you did not get are already on next week's list.
     *
     * [nextTimeTitle] names the carried-forward copy; [nextTimeId] gives it its
     * identity. Both are supplied by the caller because minting an id needs to
     * know what already exists, which is storage's question, not this object's.
     */
    fun closing(
        leftover: Leftover,
        nextTimeId: String? = null,
        nextTimeTitle: String? = null,
    ): Closing = when (leftover) {
        Leftover.KEEP -> Closing(this.finishing(true), carried = null)
        Leftover.DELETE -> Closing(
            copy(items = items.filter { it.done }, done = true,
                updatedAt = System.currentTimeMillis()),
            carried = null,
        )
        Leftover.NEXT_TIME -> {
            val left = items.filterNot { it.done }
            val carried = if (left.isEmpty() || nextTimeId == null) {
                null
            } else {
                Checklist(
                    id = nextTimeId,
                    title = nextTimeTitle ?: title,
                    // Unticked lines keep their ids so a phone still referring
                    // to "the eggs" keeps referring to the eggs.
                    items = left,
                    kind = kind,
                    // A carried-forward copy is a fresh undated list: the whole
                    // point of "next time" is that it has no time yet. The
                    // assignee rides along — it is still Dad's job.
                    due = null,
                    startMinute = null,
                    remindMinute = null,
                    assignee = assignee,
                    done = false,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                )
            }
            // The finished list drops the lines that moved, so the same item is
            // never in two lists at once.
            Closing(
                copy(items = items.filter { it.done }, done = true,
                    updatedAt = System.currentTimeMillis()),
                carried = carried,
            )
        }
    }

    /** Sets or clears one item's own due date, for lists that span days. */
    fun settingItemDue(itemId: String, due: java.time.LocalDate?): Checklist = withItems(
        items.map { if (it.id == itemId) it.copy(due = due) else it }
    )

    fun item(id: String): Item? = items.firstOrNull { it.id == id }

    fun withItems(next: List<Item>): Checklist =
        copy(items = next, updatedAt = System.currentTimeMillis())

    /** Appends an item unless the list already reached [MAX_ITEMS]. */
    fun adding(text: String): Checklist {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || items.size >= MAX_ITEMS) return this
        return withItems(items + Item(id = newItemId(items), text = trimmed))
    }

    fun removing(itemId: String): Checklist =
        withItems(items.filterNot { it.id == itemId })

    /**
     * Ticks or unticks one item.
     *
     * Unticking is not "delete a tick" — it restores the item to the list in
     * the position it had, which is why the item stays in [items] and only
     * [Item.done] changes. A list that moved a re-opened item to the bottom
     * would lose the shopping order the user typed.
     */
    fun toggling(itemId: String): Checklist = withItems(
        items.map { if (it.id == itemId) it.copy(done = !it.done) else it }
    )

    fun renaming(itemId: String, text: String): Checklist {
        val trimmed = text.trim()
        // An emptied item is a removed item: a blank row is not something
        // anyone means to keep, and leaving it would make the list look like it
        // has an entry the user already cleared.
        if (trimmed.isEmpty()) return removing(itemId)
        return withItems(items.map { if (it.id == itemId) it.copy(text = trimmed) else it })
    }

    /** Moves item [itemId] by [delta] slots, clamped to the ends. */
    fun moving(itemId: String, delta: Int): Checklist {
        val from = items.indexOfFirst { it.id == itemId }
        if (from < 0) return this
        val to = (from + delta).coerceIn(0, items.lastIndex)
        if (to == from) return this
        val next = items.toMutableList()
        next.add(to, next.removeAt(from))
        return withItems(next)
    }

    /** Clears the tick marks, leaving the items. "Start the week again." */
    fun clearingDone(): Checklist =
        withItems(items.filterNot { it.done })

    /**
     * Stable identity for the render cache and a remote client's frame.
     *
     * Same two constraints as a table, and the same twice-learned reasons:
     * order-independent hashing would be *wrong* here (order is the data), so
     * this walks the list in order; and the result must be ASCII because it
     * travels as an HTTP header.
     */
    fun contentKey(): String = buildString {
        append(id).append('|').append(kind.id).append('|')
        append(title.hashCodeSafe()).append('|')
        // The list's own date and state are part of what is drawn: a task on
        // Saturday and the same list without a day look different on the wall.
        append(due?.toString()?.replace("-", "") ?: "0").append('|')
        // The time of day is part of what is drawn — moving a task from 09:00 to
        // 10:00 must redraw the block, and a frame cache keyed without it would
        // keep serving the old slot.
        append(startMinute ?: -1).append(':').append(durationMinutes).append(':')
        append(remindMinute ?: -1).append(':')
        append(if (done) '1' else '0').append('|')
        items.forEach { item ->
            append(item.id.hashCodeSafe()).append(':')
            append(if (item.done) '1' else '0').append(':')
            append(item.due?.toString()?.replace("-", "")?.hashCodeSafe() ?: "0").append(':')
            append(item.text.hashCodeSafe()).append(';')
        }
    }

    private fun String.hashCodeSafe(): String =
        com.monthbird.app.table.Table.fnv1a(this)

    companion object {
        /** Past this a wall panel cannot show it and a person does not read it. */
        const val MAX_ITEMS = 200

        /**
         * A short id unique within one list.
         *
         * Position-based ids (like a table's row/col) would be cheaper, but an
         * item is addressed by id over the protocol: a phone that ticked item 3
         * and then added an item must not have its tick apply to a different
         * entry. `size` is not enough either — delete one and add one and it
         * collides — so the id carries a counter that skips ids already used.
         */
        fun newItemId(existing: List<Item>): String {
            val used = existing.mapTo(HashSet()) { it.id }
            var n = existing.size
            while (true) {
                val candidate = "i$n"
                if (candidate !in used) return candidate
                n++
            }
        }
    }
}

/**
 * What happens to the lines that were never ticked when a task is closed.
 *
 * A separate type rather than a boolean because the three answers are genuinely
 * different products, not variations of one: keep them as a record, delete them,
 * or carry them to the next run.
 */
enum class Leftover { KEEP, DELETE, NEXT_TIME }

/**
 * The result of closing a list: the finished record, and optionally the copy
 * carried forward.
 *
 * Returned together because they must be written in one step. Persisting the
 * finished list and the carried copy separately leaves a window where the eggs
 * are in neither list, and on a wall that a family is looking at, that window is
 * exactly when someone checks.
 */
data class Closing(val finished: Checklist, val carried: Checklist?)

/**
 * One line of a checklist.
 *
 * [id] is stable for the life of the item; [text] is the whole content, as with
 * a table cell — a shopping item is "牛奶", a chore is "倒垃圾", and the moment
 * an item needs a due date or an assignee it is an *event*, not a checklist
 * line. Keeping that line sharp is what stops this becoming a second calendar.
 */
data class Item(
    val id: String,
    val text: String,
    val done: Boolean = false,
    /**
     * The day this must be done by, or null for an undated list line.
     *
     * A *date*, not an instant: a task is "due Saturday", not "due at 09:00".
     * Anything that needs a time is an event, and an event already exists. This
     * is also why it is not `LocalDateTime` — one field meaning both would make
     * the timeline ask whether a block is a task or an event.
     */
    val due: java.time.LocalDate? = null,
    /**
     * Who this item belongs to, as a feed/member colour index, -1 for none.
     *
     * A chore chart assigns chores by colour on the wall. Same palette as feeds
     * and tables so one household has one notion of "whose colour is that".
     */
    val colorIndex: Int = -1,
)

/**
 * The lists people actually keep on a wall.
 *
 * Like [com.monthbird.app.table.Kind], a kind is only a title and a starting
 * shape — it changes nothing about storage, so the five built-ins do not
 * become five features.
 */
enum class Kind(val id: String, val defaultTitle: String) {
    SHOPPING("shopping", "购物清单"),
    CHORES("chores", "家务清单"),
    PACKING("packing", "出门清单"),
    TODO("todo", "待办"),
    CUSTOM("custom", "清单");

    companion object {
        fun from(id: String?): Kind = entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}
