package com.monthbird.app.layout

/**
 * The wall's home as one or more pages of widgets.
 *
 * A page is a [WidgetGrid] board — twelve by eight cells — and a household that
 * wants more than fits on one page gets a second. The reason this is a separate
 * type rather than "a longer list of widgets" is that the two questions are
 * separate and fail separately: within a page an overlap must be resolved, and
 * across pages nothing may overlap because pages are not visible together.
 *
 * ```
 * page 0                 page 1
 * +--------+--------+    +------------------+
 * | month  | agenda |    | clock            |
 * +--------+        |    +------------------+
 * | weather         |    | note             |
 * +-----------------+    +------------------+
 * ```
 *
 * Three decisions worth stating:
 *
 *  - **A page is never empty.** Removing the last widget from the last page is
 *    refused; the alternative is a swipe that lands on a blank wall.
 *  - **The current page is part of the state, not a preference of the renderer.**
 *    It is stored alongside the layout so the wall comes back to the page it was
 *    left on, which is the same promise `state_memory` makes for the month.
 *  - **Encoding is backwards compatible.** A stored value with no page separator
 *    is a single page, so a layout written by an earlier build keeps working and
 *    a layout written now is readable by a build that only knows one page (it
 *    sees the first).
 */
object WidgetPages {

    /** One page: a legal board. */
    data class Page(val widgets: List<WidgetGrid.Widget>)

    /**
     * A whole board: its pages and which one is showing.
     *
     * `index` is clamped by the accessors rather than trusted, because it comes
     * from a settings string that a phone can write and a person can edit.
     */
    data class Board(
        val pages: List<Page>,
        val index: Int = 0,
    ) {
        val current: Page
            get() = pages[index.coerceIn(pages.indices)]

        /** The widget board of the page being shown. */
        val currentWidgets: List<WidgetGrid.Widget> get() = current.widgets

        fun pageCount(): Int = pages.size
    }

    /**
     * The separator between pages.
     *
     * `|` because `WidgetGrid.encode` already uses `:` and `,` and `;`. A kind id
     * can never contain it, so there is no escaping rule to get wrong.
     */
    private const val PAGE_SEP = "|"

    /** The marker that says "this is a multi-page board, index N". */
    private const val INDEX_PREFIX = "@"

    fun default(wide: Boolean): Board =
        Board(listOf(Page(WidgetGrid.normalize(WidgetGrid.default(wide)))), index = 0)

    /** A one-page board around an existing layout. */
    fun of(layout: List<WidgetGrid.Widget>): Board =
        Board(listOf(Page(WidgetGrid.normalize(layout))), 0)

    fun encode(board: Board): String {
        val pages = board.pages.joinToString(PAGE_SEP) { WidgetGrid.encode(it.widgets) }
        // The index only appears when it matters. A single-page board encodes
        // exactly like a legacy value so an older build reading it is not
        // confused by a prefix it does not know.
        return if (board.pages.size <= 1) pages
        else "$INDEX_PREFIX${board.index.coerceIn(board.pages.indices)}$PAGE_SEP$pages"
    }

    /**
     * Reads a stored board, or the default when it cannot be read.
     *
     * Accepts three shapes, in order of age: a bare single-page layout, a
     * `@index|page|page` board, and anything else, which falls back to the
     * default rather than to a blank wall.
     */
    fun parse(raw: String, wide: Boolean): Board {
        if (raw.isBlank()) return default(wide)
        val parts = raw.split(PAGE_SEP)
        var index = 0
        val pageParts = if (parts.firstOrNull()?.startsWith(INDEX_PREFIX) == true) {
            index = parts.first().removePrefix(INDEX_PREFIX).toIntOrNull() ?: 0
            parts.drop(1)
        } else {
            parts
        }
        val pages = pageParts
            .filter { it.isNotBlank() }
            .map { Page(WidgetGrid.parse(it, wide)) }
            .ifEmpty { return default(wide) }
        return Board(pages, index.coerceIn(pages.indices))
    }

    // ---- editing ----------------------------------------------------------

    /** Adds a widget kind to the current page. */
    fun add(board: Board, kind: WidgetGrid.Kind): Board {
        val page = board.current
        val next = WidgetGrid.add(page.widgets, kind)
        if (next === page.widgets) return board
        return board.copy(pages = board.pages.replace(board.index, Page(next)))
    }

    /** Removes a widget from the current page, refusing the last one. */
    fun remove(board: Board, kind: WidgetGrid.Kind): Board {
        val page = board.current
        val next = WidgetGrid.remove(page.widgets, kind)
        if (next === page.widgets) return board
        return board.copy(pages = board.pages.replace(board.index, Page(next)))
    }

    /** Moves or resizes a widget on the current page. */
    fun update(
        board: Board,
        kind: WidgetGrid.Kind,
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
    ): Board {
        val next = WidgetGrid.update(board.current.widgets, kind, col, row, cols, rows)
        return board.copy(pages = board.pages.replace(board.index, Page(next)))
    }

    /** Appends a page holding just a month widget, so a swipe never lands on nothing. */
    fun addPage(board: Board): Board {
        // A new page is a full-width month grid rather than an empty board: an
        // empty page reads as a broken swipe, and there is no add-widget gesture
        // on the wall to fill it with.
        val fresh = WidgetGrid.normalize(
            listOf(
                WidgetGrid.Widget(
                    WidgetGrid.Kind.MONTH, 0, 0, WidgetGrid.COLS,
                    WidgetGrid.ROWS / 2,
                ),
            ),
        )
        return board.copy(pages = board.pages + Page(fresh), index = board.pages.size)
    }

    /**
     * Removes a page, refusing the last one.
     *
     * The index follows the removal so the same page stays in front wherever
     * possible: removing a page before the current one shifts it left rather
     * than jumping to a different page.
     */
    fun removePage(board: Board, pageIndex: Int): Board {
        if (board.pages.size <= 1) return board
        if (pageIndex !in board.pages.indices) return board
        val pages = board.pages.filterIndexed { i, _ -> i != pageIndex }
        val index = when {
            pageIndex < board.index -> board.index - 1
            pageIndex == board.index -> board.index.coerceAtMost(pages.lastIndex)
            else -> board.index
        }
        return Board(pages, index.coerceIn(pages.indices))
    }

    /** Shows another page, clamped so an out-of-range request lands somewhere real. */
    fun goTo(board: Board, pageIndex: Int): Board =
        board.copy(index = pageIndex.coerceIn(board.pages.indices))

    fun next(board: Board): Board = goTo(board, board.index + 1)

    fun previous(board: Board): Board = goTo(board, board.index - 1)

    /** Replaces the current page wholesale, for a fullscreen round trip. */
    fun replaceCurrent(board: Board, widgets: List<WidgetGrid.Widget>): Board =
        board.copy(pages = board.pages.replace(board.index, Page(WidgetGrid.normalize(widgets))))

    private fun <T> List<T>.replace(index: Int, value: T): List<T> =
        mapIndexed { i, old -> if (i == index) value else old }
}
