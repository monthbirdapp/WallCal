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
    )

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

    fun publish(model: MonthGridView.Model, palette: GridPalette, panelSize: Pair<Int, Int>? = null) {
        current = Snapshot(model, palette, panelSize)
    }

    /** Cheap identity for the render cache; see `MonthModelBuilder.contentKey`. */
    fun contentKey(): String? = current?.let {
        MonthModelBuilder.contentKey(it.model)
    }
}
