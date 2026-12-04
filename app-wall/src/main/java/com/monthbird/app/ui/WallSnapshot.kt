package com.monthbird.app.ui

import com.monthbird.app.ui.theme.GridPalette

/**
 * The wall's current display snapshot, published by the composition.
 *
 * `/render` has to draw *what is on the wall right now* — the selected day, the
 * month the user swiped to, the font scale — not a fresh default. Those values
 * live in Compose state, which has no accessor from a background request, so
 * the composable publishes them here on every update and the renderer reads the
 * latest.
 *
 * Deliberately tiny and lock-free: one immutable value behind `@Volatile`,
 * written on the main thread and read on a network thread. It is a cache of UI
 * intent, not a source of truth — if the wall has never composed (headless, or
 * before first frame) it is null and the renderer says so instead of inventing
 * a month.
 */
object WallSnapshot {

    data class Snapshot(
        val model: MonthGridView.Model,
        val palette: GridPalette,
        /**
         * Panel pixels the wall is showing this snapshot at, when that is a
         * meaningful local size.
         *
         * Null when the wall has not measured itself yet. Kept with the snapshot
         * because the geometry a tap resolves against is the geometry of the
         * frame it was measured on — the same reason `/render` and `/tap` share
         * one coordinate space.
         */
        val panelSize: Pair<Int, Int>? = null,
        /**
         * Every occurrence of the published month, for the remote panel's agenda
         * column.
         *
         * The whole month rather than the selected day, because the selection a
         * frame is drawn with is not always the wall's: a remote `/tap` changes
         * `model.selectedDay` in [forRendering], and a pre-filtered day list
         * would then describe a different day than the one highlighted. The
         * agenda showed the wall's day while the grid ringed the tapped day —
         * a frame that contradicted itself.
         *
         * Filtering here is one pass over a list the wall already holds; the
         * alternative is publishing a map of day → events, which is the same
         * data with more ways to go stale.
         */
        val monthEvents: List<com.monthbird.app.ics.Occurrence> = emptyList(),
        val today: java.time.LocalDate = java.time.LocalDate.now(),
        val weekStart: java.time.LocalDate = java.time.LocalDate.now(),
        val prefs: com.monthbird.app.data.DisplayPrefs =
            com.monthbird.app.data.DisplayPrefs.DEFAULT,
        /**
         * The table on the wall, when the wall is in table mode.
         *
         * Carried as a whole value, cells included, because a remote panel draws
         * it: re-reading the database per frame would make a render a side
         * effectful operation, and the wall has already resolved which table it
         * is showing (including the "first in menu order" fallback).
         */
        val table: com.monthbird.app.table.Table? = null,
        /**
         * The checklist on the wall, when the wall is in checklist mode.
         *
         * Whole value, like [table]: a remote panel draws it, and re-reading the
         * database per frame would make rendering side-effectful. A list with a
         * due day is a task — the consumer decides how to label it, not this
         * snapshot.
         */
        val checklist: com.monthbird.app.checklist.Checklist? = null,
    ) {
        /**
         * Events of the day this snapshot highlights.
         *
         * Derived from the *drawn* model rather than from the wall's own
         * selection, so a remote tap's agenda matches the ringed cell. The
         * wall's Compose list filters the same list the same way, which is why
         * this can live here instead of in each consumer.
         */
        fun selectedDayEvents(): List<com.monthbird.app.ics.Occurrence> {
            val day = model.selectedDay
            if (day < 1) return emptyList()
            val date = runCatching { model.month.atDay(day) }.getOrNull()
                ?: return emptyList()
            return monthEvents.filter { it.day == date }
        }
    }

    @Volatile
    var current: Snapshot? = null
        private set

    /**
     * The size of the most recent `/render` request, if any.
     *
     * A remote panel's coordinates are in *its* frame's space, which may not be
     * this device's panel. Recording the size the last frame was rendered at
     * lets `/tap` lay the view out in the same space instead of assuming the
     * hub's own screen size.
     */
    @Volatile
    var lastRenderSize: Pair<Int, Int>? = null
        internal set

    /**
     * A selection change made by a remote tap, overriding the composed one.
     *
     * The tap is dispatched into a detached `MonthGridView`, so its listener is
     * the only thing that observes the result — the wall's own composition never
     * sees it. Without somewhere to put that result, a remote tap would be
     * acknowledged and then have no effect on the next frame, which is worse than
     * refusing it.
     *
     * Kept separate from [current] so the wall's published state stays whatever
     * the wall is actually showing: this is "what a remote client asked for",
     * not a second source of truth. It resets whenever the wall publishes.
     */
    @Volatile
    private var remoteSelection: Pair<String, Int>? = null

    /** Records a remote selection for the month identified by [monthKey]. */
    fun applyRemoteSelection(monthKey: String, day: Int) {
        remoteSelection = monthKey to day
    }

    fun publish(
        model: MonthGridView.Model,
        palette: GridPalette,
        panelSize: Pair<Int, Int>? = null,
        monthEvents: List<com.monthbird.app.ics.Occurrence> = emptyList(),
        today: java.time.LocalDate = java.time.LocalDate.now(),
        weekStart: java.time.LocalDate = java.time.LocalDate.now(),
        prefs: com.monthbird.app.data.DisplayPrefs = com.monthbird.app.data.DisplayPrefs.DEFAULT,
        table: com.monthbird.app.table.Table? = null,
        checklist: com.monthbird.app.checklist.Checklist? = null,
    ) {
        // A fresh composition supersedes any remote selection: the wall is now
        // showing what the user did, and a stale remote override would fight it.
        remoteSelection = null
        current = Snapshot(
            model, palette, panelSize, monthEvents, today, weekStart, prefs, table, checklist,
        )
        // Tell `/stream` subscribers. Published from here rather than from the
        // composable so *every* path that changes the wall — a swipe, a day tap,
        // a settings change, a sync — reaches a remote screen, including ones
        // added later.
        listener?.invoke(frameKey())
    }

    /**
     * Called when a remote tap moves the selection.
     *
     * Separate from [publish] because a tap does not re-compose the wall: it
     * changes what the *next frame* shows, which is exactly the kind of change a
     * `/stream` subscriber must hear about. Without this a screen would wait for
     * the next local interaction to see the result of its own tap.
     */
    fun notifyRemoteChange() {
        listener?.invoke(contentKey())
    }

    /** Set by the host so scene changes reach `/stream`. */
    @Volatile
    var listener: ((String) -> Unit)? = null

    /**
     * The snapshot to draw, or an empty month when the wall has not composed.
     *
     * With no calendars the wall shows a setup card, and in that state the month
     * grid never composes — so nothing publishes a snapshot. A remote panel then
     * sees "not drawn yet" forever, which reads as a broken hub rather than an
     * empty calendar.
     *
     * An empty month is the honest answer instead: a wall with no events really
     * is a month with no events. Rendering and tapping both use this, so a
     * client that can see the empty month can also page it.
     */
    fun forRendering(): Snapshot {
        val base = current ?: emptyMonth()
        val override = remoteSelection ?: return base
        val (monthKey, day) = override
        // Only apply to the month it was made for: a remote tap on December must
        // not select a day in a January the wall has since swiped to.
        if (monthKey != base.model.month.toString()) return base
        if (day == base.model.selectedDay) return base
        return base.copy(model = base.model.copy(selectedDay = day))
    }

    /**
     * Cheap identity for the render cache; never null, see [forRendering].
     *
     * In table mode the identity is the table's content key, *not* the month's:
     * a household typing into Tuesday changes what the wall shows without the
     * month model moving at all, so a month-derived key would serve a stale
     * cached frame for every cell edit.
     */
    fun contentKey(): String = frameKey()

    private fun frameKey(): String {
        val s = forRendering()
        // Each mode's frame identity comes from its own content. The checklist
        // branch must come first: a list and a table can both be present in a
        // snapshot only during a switch, and which one the frame *shows* is
        // decided by the mode, not by which field happens to be non-null.
        s.checklist?.let { return "checklist|" + it.contentKey() }
        s.table?.let { return "table|" + it.contentKey() }
        return MonthModelBuilder.contentKey(s.model)
    }

    private fun emptyMonth(): Snapshot {
        val prefs = com.monthbird.app.data.DisplayPrefs.DEFAULT
        val today = java.time.LocalDate.now(prefs.zone)
        val model = MonthModelBuilder.build(
            month = java.time.YearMonth.from(today),
            occurrences = emptyList(),
            selected = today,
            today = today,
            prefs = prefs,
        )
        // The default skin is a design token, not wall state, so it exists before
        // the first composition.
        val palette = com.monthbird.app.ui.theme.gridPaletteOf(
            com.monthbird.app.ui.theme.Skin.CLASSIC.spec.light
        )
        val weekStart = today.minusDays(
            (today.dayOfWeek.value - prefs.firstDayOfWeek.value + 7) % 7L
        )
        return Snapshot(
            model = model,
            palette = palette,
            today = today,
            weekStart = weekStart,
            prefs = prefs,
        )
    }
}
