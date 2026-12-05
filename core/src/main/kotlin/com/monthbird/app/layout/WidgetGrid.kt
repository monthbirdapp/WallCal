package com.monthbird.app.layout

/**
 * The wall's home screen as a grid of widgets.
 *
 * This replaces "two columns, agenda on the right" with what a person actually
 * describes when they say they want a split screen: place a few things, make one
 * bigger, let one take the whole panel. A desktop's widget board is the right
 * mental model, and the parts that make that model work are all pure decisions —
 * which is why this file has no Android types and every rule below has a test.
 *
 * The grid is stored in **cells**, not pixels. A household with a 1280x800 wall
 * and one with a 1920x1200 wall get the same arrangement scaled to fit; storing
 * pixel rectangles would break the layout the moment someone changed the panel
 * resolution, which is a setting this app offers.
 *
 * ```
 * cols = 12, rows = 8   (a 3:2 ratio, the common wall panel)
 *
 * +-------+-------+-------+
 * | month         | agenda|     month:  0,0 8x6
 * |               |       |     agenda: 8,0 4x6
 * +-------+-------+-------+
 * | weather | note        |     weather: 0,6 4x2
 * +---------+------------+     note:    4,6 8x2
 * ```
 *
 * Three rules the design enforces rather than documents:
 *
 *  - **Every widget has a minimum size.** A month grid squeezed into 2x2 cells is
 *    not a small calendar, it is noise; `minFor` says the smallest size at which
 *    a widget is still itself, and [normalize] refuses anything smaller.
 *  - **Overlaps are resolved, not rejected.** Dragging one widget onto another is
 *    a normal thing to do, and failing the whole layout because a drag ended
 *    badly loses every other change too. [normalize] clamps each widget into the
 *    grid and pushes it off whatever it landed on.
 *  - **There is always a valid layout.** An empty or corrupt stored layout must
 *    produce the default, not a blank wall. [parse] never returns fewer than one
 *    widget.
 */
object WidgetGrid {

    /** How many cells across and down. Fixed, so an arrangement survives a panel change. */
    const val COLS = 12
    const val ROWS = 8

    /** What a cell can contain. */
    enum class Kind(val id: String) {
        MONTH("month"),
        AGENDA("agenda"),
        TABLE("table"),
        CHECKLIST("checklist"),
        CLOCK("clock"),
        WEATHER("weather"),
        NOTE("note"),
        ;

        companion object {
            fun from(raw: String?): Kind? = entries.firstOrNull { it.id.equals(raw, true) }
        }
    }

    /** A widget placed on the grid. Cell coordinates are zero-based. */
    data class Widget(
        val kind: Kind,
        val col: Int,
        val row: Int,
        val colSpan: Int,
        val rowSpan: Int,
    )

    /** The smallest a widget may be and still be itself. */
    data class MinSize(val cols: Int, val rows: Int)

    /**
     * Minimum sizes, in cells.
     *
     * These are judgements about legibility, not arbitrary numbers:
     *
     *  - MONTH needs 3x2 — a 7-column week at less than three cells per day is
     *    dots with no numbers, which the LX04 already proved unreadable.
     *  - AGENDA needs 3x2 — a title plus one or two rows.
     *  - TABLE 4x3 — a timetable needs its header row and a column per weekday.
     *  - CHECKLIST 3x2 — a title and a few lines.
     *  - CLOCK 2x1, WEATHER 2x1, NOTE 3x1 — one line of text each.
     */
    fun minFor(kind: Kind): MinSize = when (kind) {
        Kind.MONTH -> MinSize(3, 2)
        Kind.AGENDA -> MinSize(3, 2)
        Kind.TABLE -> MinSize(4, 3)
        Kind.CHECKLIST -> MinSize(3, 2)
        Kind.CLOCK -> MinSize(2, 1)
        Kind.WEATHER -> MinSize(2, 1)
        Kind.NOTE -> MinSize(3, 1)
    }

    /**
     * The layout a panel gets before anyone arranges anything.
     *
     * A wide panel splits the month and the agenda; a narrow one stacks them, and
     * is the one case where the grid is really a single column — a phone-shaped
     * wall cannot honour a two-widget row at any cell size. Keeping this as data
     * rather than a special case in the UI means a narrow panel's layout is
     * editable like any other, and gets upgraded when the panel grows.
     */
    fun default(wide: Boolean): List<Widget> = if (wide) {
        listOf(
            Widget(Kind.MONTH, col = 0, row = 0, colSpan = 8, rowSpan = 6),
            Widget(Kind.AGENDA, col = 8, row = 0, colSpan = 4, rowSpan = 6),
            Widget(Kind.WEATHER, col = 0, row = 6, colSpan = 4, rowSpan = 2),
            Widget(Kind.NOTE, col = 4, row = 6, colSpan = 8, rowSpan = 2),
        )
    } else {
        listOf(
            Widget(Kind.MONTH, col = 0, row = 0, colSpan = COLS, rowSpan = 5),
            Widget(Kind.AGENDA, col = 0, row = 5, colSpan = COLS, rowSpan = 3),
        )
    }

    /**
     * Grows one widget to the whole panel and hides the rest.
     *
     * "Fullscreen" is not a mode the layout has to remember: it is a widget with
     * a span of the whole grid. Storing it that way means the widget keeps its
     * identity and its position through a fullscreen round trip — a mode flag
     * would need every other widget's geometry saved somewhere, and restoring it
     * is where "I pressed fullscreen and lost my layout" comes from.
     */
    fun fullscreen(widget: Widget): List<Widget> =
        listOf(widget.copy(col = 0, row = 0, colSpan = COLS, rowSpan = ROWS))

    /**
     * True when this layout is exactly one widget covering the panel, which the
     * UI reads as "fullscreen" for its own affordances.
     */
    fun isFullscreen(layout: List<Widget>): Boolean =
        layout.size == 1 && layout[0].col == 0 && layout[0].row == 0 &&
            layout[0].colSpan == COLS && layout[0].rowSpan == ROWS

    /**
     * Makes a layout legal: every widget has at least its minimum size and fits
     * inside the grid, and no two overlap.
     *
     * Order matters and is fixed: clamp size, clamp position, then resolve
     * overlaps in list order. The first widget in the list wins a collision,
     * because that is the one the caller placed first and the one most likely to
     * have been there already — pushing it out of the way would be the surprising
     * outcome.
     */
    fun normalize(layout: List<Widget>): List<Widget> {
        if (layout.isEmpty()) return default(wide = true)
        val placed = ArrayList<Widget>(layout.size)
        for (w in layout) {
            val min = minFor(w.kind)
            var cols = w.colSpan.coerceIn(min.cols, COLS)
            var rows = w.rowSpan.coerceIn(min.rows, ROWS)
            var col = w.col.coerceIn(0, COLS - cols)
            var row = w.row.coerceIn(0, ROWS - rows)
            // Push off anything already placed, scanning row-major. Bounded by
            // the grid's own size so a hopeless case terminates instead of
            // searching forever.
            var attempts = 0
            while (placed.any { overlaps(it, Widget(w.kind, col, row, cols, rows)) } &&
                attempts < COLS * ROWS
            ) {
                col += 1
                if (col + cols > COLS) {
                    col = 0
                    row += 1
                }
                if (row + rows > ROWS) {
                    row = 0
                    cols = (cols - 1).coerceAtLeast(min.cols)
                    rows = (rows - 1).coerceAtLeast(min.rows)
                    if (cols == min.cols && rows == min.rows) {
                        // The grid is full: drop this widget rather than looping.
                        // A panel that cannot fit its layout shows what fits.
                        col = -1
                        break
                    }
                }
                attempts++
            }
            if (col >= 0) placed.add(Widget(w.kind, col, row, cols, rows))
        }
        return placed.ifEmpty { default(wide = true) }
    }

    private fun overlaps(a: Widget, b: Widget): Boolean =
        a.col < b.col + b.colSpan && b.col < a.col + a.colSpan &&
            a.row < b.row + b.rowSpan && b.row < a.row + a.rowSpan

    /** A widget's rectangle as fractions of the panel, for a renderer. */
    data class RectF(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun rectOf(widget: Widget): RectF = RectF(
        left = widget.col.toFloat() / COLS,
        top = widget.row.toFloat() / ROWS,
        right = (widget.col + widget.colSpan).toFloat() / COLS,
        bottom = (widget.row + widget.rowSpan).toFloat() / ROWS,
    )

    /**
     * Serializes a layout for the settings store.
     *
     * `kind:col,row,cols,rows` per widget, semicolon separated — short enough to
     * read in a log and to type by hand in a support case, and it needs no JSON
     * dependency in `:core`.
     */
    fun encode(layout: List<Widget>): String =
        layout.joinToString(";") {
            "${it.kind.id}:${it.col},${it.row},${it.colSpan},${it.rowSpan}"
        }

    /**
     * Reads a stored layout, or the default when it cannot be read.
     *
     * Never throws and never returns an empty list: a wall that lost its layout
     * must still show a calendar, and the failure mode of "blank panel" is the
     * one thing the home screen cannot do.
     */
    fun parse(raw: String, wide: Boolean): List<Widget> {
        if (raw.isBlank()) return default(wide)
        val widgets = raw.split(';').mapNotNull { part ->
            val colon = part.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            val kind = Kind.from(part.substring(0, colon)) ?: return@mapNotNull null
            val nums = part.substring(colon + 1).split(',').mapNotNull { it.trim().toIntOrNull() }
            if (nums.size != 4) return@mapNotNull null
            Widget(kind, nums[0], nums[1], nums[2], nums[3])
        }
        if (widgets.isEmpty()) return default(wide)
        return normalize(widgets)
    }

    /**
     * True when [layout] mentions [kind], for a caller deciding whether a widget
     * has anything to show.
     */
    fun contains(layout: List<Widget>, kind: Kind): Boolean =
        layout.any { it.kind == kind }

    /**
     * Finds the first place a widget of [kind] fits without overlapping.
     *
     * Row-major at the widget's minimum size, because that is what a person
     * expects when they tap "add": the new thing appears in reading order, not
     * wherever there happens to be a gap. Null when the page is genuinely full at
     * that size — the caller says so rather than silently shrinking the widget
     * below the size at which it is readable.
     */
    fun firstFree(layout: List<Widget>, kind: Kind): Widget? {
        val min = minFor(kind)
        for (row in 0..ROWS - min.rows) {
            for (col in 0..COLS - min.cols) {
                val candidate = Widget(kind, col, row, min.cols, min.rows)
                if (layout.none { overlaps(it, candidate) }) return candidate
            }
        }
        return null
    }

    /** Adds [kind] at the first free place; returns the layout unchanged when full. */
    fun add(layout: List<Widget>, kind: Kind): List<Widget> {
        if (layout.any { it.kind == kind }) return layout
        val spot = firstFree(layout, kind) ?: return layout
        return normalize(layout + spot)
    }

    /** Removes the widget of [kind]. The last widget on a page is never removed. */
    fun remove(layout: List<Widget>, kind: Kind): List<Widget> {
        val next = layout.filterNot { it.kind == kind }
        // A page with nothing on it is a blank wall, which is the one state the
        // home screen must not reach. Removing the last widget is refused rather
        // than replaced with a default, so the refusal is visible in the UI.
        return if (next.isEmpty()) layout else next
    }

    /**
     * Moves and resizes one widget.
     *
     * The requested geometry is applied to that widget, then the whole layout is
     * normalized: growing a widget pushes its neighbours aside rather than
     * failing, and shrinking it leaves a gap rather than pulling others in. Both
     * are what a person expects from a board — the change they made is the change
     * that wins.
     */
    fun update(
        layout: List<Widget>,
        kind: Kind,
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
    ): List<Widget> {
        val index = layout.indexOfFirst { it.kind == kind }
        if (index < 0) return layout
        val moved = layout[index].copy(col = col, row = row, colSpan = cols, rowSpan = rows)
        // The edited widget goes first so it wins collisions against the
        // neighbours it was dragged over; `normalize` gives the first-placed
        // widget priority.
        val reordered = listOf(moved) + layout.filterIndexed { i, _ -> i != index }
        return normalize(reordered)
    }
}
