package com.monthbird.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.monthbird.app.data.DisplayPrefs
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.GridPalette
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * One frame of the whole wall, drawn offscreen.
 *
 * `/render` used to draw `MonthGridView` alone, which is one component of the
 * wall rather than the wall. A remote panel saw a bare grid with no date, no
 * weekday row and no agenda, which is not what a customer sees on the device —
 * so "the remote frame is the wall's own frame" was a claim the code did not
 * support.
 *
 * The composites here are the two real Views (`MonthGridView`, `AgendaListView`)
 * plus the chrome the Compose screen paints around them: the status bar, the
 * month header, the weekday row and the day-list card. Reusing the Views rather
 * than re-drawing them means the grid geometry, the event-line fonts and the
 * press feedback cannot drift; only the chrome is duplicated, and it is a few
 * `drawText` calls.
 *
 * Deliberately *not* a general Compose host. Composing a `ComposeView` offscreen
 * needs a window; this class is a `ViewGroup` so `measure`/`layout`/`draw` work
 * with no window at all. See HEADLESS_RENDER.md §4.2 for why that boundary is
 * where it is.
 */
@SuppressLint("ViewConstructor")
class WallPanelView(context: Context) : ViewGroup(context) {

    /**
     * Everything the panel draws, as one immutable value.
     *
     * The day list is derived here rather than by the caller: the wall filters
     * occurrences to the selected day, and a remote panel must not be handed a
     * different filter.
     */
    data class Model(
        val month: MonthGridView.Model,
        val palette: GridPalette,
        /** Occurrences for the selected day, already sorted the way the wall sorts them. */
        val selectedDayEvents: List<Occurrence>,
        val today: LocalDate,
        val weekStart: LocalDate,
        val prefs: DisplayPrefs,
        /** Right-hand column shown when the panel is wide enough. */
        val twoPane: Boolean,
        val fontScale: Float = 1f,
        val uiScale: Float = 1f,
        /**
         * "提醒" / "remind": what marks a reminder-only task's time as a ping
         * rather than a start.
         *
         * Passed in rather than looked up here: a View has no resource context
         * of its own, and the same model is drawn into an offscreen frame for a
         * remote panel, where the string must be the one the device would use.
         */
        val remindMark: String = "",
        /**
         * Set when the wall is in table mode.
         *
         * A table is not a projection of the month, so when this is present the
         * frame is the table and nothing else: no weekday strip, no agenda
         * column, and the header title is the table's own. A remote panel must
         * see the same choice the wall made — showing a month grid while the
         * device shows a timetable would be the one thing a remote frame must
         * never do.
         */
        val table: TableGridView.Model? = null,
        /**
         * Set when the wall is in checklist mode.
         *
         * Same rule as [table]: a list is not a projection of the month, so the
         * frame is the list and nothing else. Exactly one of these is set, and
         * the frame shows whichever the wall is in — a remote panel must never
         * show a month grid while the device shows a shopping list.
         */
        val checklist: ChecklistView.Model? = null,
    )

    enum class Region { PREV, NEXT, TODAY, DAY_GRID, AGENDA, NONE }

    /** Reported for a tap that lands on chrome rather than on a child view. */
    interface Listener {
        fun onPrevMonth()
        fun onNextMonth()
        fun onToday()
        fun onDaySelected(day: Int)
        fun onEventClick(occurrence: Occurrence)
        /** A table cell was tapped in table mode. */
        fun onTableCellTap(row: Int, col: Int) {}
        /** A tap inside the frame's edge strip; the wall ignores these. */
        fun onEdgeTap() {}
    }

    var listener: Listener? = null

    private var model: Model? = null

    private val grid = MonthGridView(context).apply {
        listener = object : MonthGridView.Listener {
            override fun onDaySelected(day: Int) { this@WallPanelView.listener?.onDaySelected(day) }
            override fun onSwipeMonth(direction: Int) {
                if (direction > 0) this@WallPanelView.listener?.onNextMonth()
                else this@WallPanelView.listener?.onPrevMonth()
            }
        }
    }

    private val agenda = AgendaListView(context).apply {
        listener = object : AgendaListView.Listener {
            override fun onEventClick(occurrence: Occurrence) {
                this@WallPanelView.listener?.onEventClick(occurrence)
            }
        }
    }

    /** The table grid, laid out in the same band as the month grid when used. */
    private val tableGrid = TableGridView(context).apply {
        listener = object : TableGridView.Listener {
            override fun onCellTap(row: Int, col: Int) {
                this@WallPanelView.listener?.onTableCellTap(row, col)
            }
        }
    }

    /** The checklist, laid out in the same band as the month grid when used. */
    private val checklistView = ChecklistView(context)

    /** The full-band rect used when a checklist is the content. */
    private val checklistRect = RectF()

    /** Which child holds the content band; a list and a table never coexist. */
    private fun listChild(): View = checklistView

    private val chrome = ChromePaint(context)

    init {
        // The panel paints its own paper, unlike the grid alone: a wall frame is
        // a complete screen, so a transparent background would show through as
        // black in a PNG.
        setBackgroundColor(0xFFFFFFFF.toInt())
        addView(grid)
        addView(agenda)
        addView(tableGrid)
        addView(checklistView)
    }

    fun setModel(model: Model) {
        this.model = model
        chrome.palette = model.palette
        chrome.fontScale = model.fontScale
        chrome.uiScale = model.uiScale
        setBackgroundColor(model.palette.paper)
        grid.setPalette(model.palette)
        grid.setModel(model.month)
        tableGrid.setPalette(model.palette)
        model.table?.let { tableGrid.setModel(it) }
        checklistView.setPalette(model.palette)
        model.checklist?.let { checklistView.setModel(it) }
        // Exactly one child is visible: a frame is a calendar, a table or a list,
        // never two painted on top of each other.
        val contentShown = model.table != null || model.checklist != null
        grid.visibility = if (contentShown) View.GONE else View.VISIBLE
        tableGrid.visibility = if (model.table != null) View.VISIBLE else View.GONE
        checklistView.visibility = if (model.checklist != null) View.VISIBLE else View.GONE
        agenda.setPalette(model.palette)
        // Visible in both layouts. It was `GONE` when the panel was narrow,
        // which contradicted `onMeasure`: the single-column branch reserves the
        // bottom band for the day list and then drew nothing in it, so a
        // 1280x800 frame showed a grid, a blank half-screen, and no agenda —
        // while the wall at the same width shows the grid and the list stacked.
        agenda.visibility = if (contentShown) View.GONE else View.VISIBLE
        agenda.setModel(
            AgendaListView.Model(
                rows = model.selectedDayEvents.take(24).map { occ ->
                    AgendaListView.Row(
                        label = OccurrenceText.label(occ, model.prefs, model.remindMark),
                        feedIndex = occ.feedIndex,
                        reminder = occ.reminderMinutes.isNotEmpty(),
                        task = occ.isTask,
                        occurrence = occ,
                    )
                },
                total = model.selectedDayEvents.size,
                more = null,
                fontScale = model.fontScale,
                uiScale = model.uiScale,
            )
        )
        requestLayout()
        invalidate()
    }

    // ---- layout ------------------------------------------------------------

    private val density get() = resources.displayMetrics.density

    private fun dp(v: Float) = v * density

    /**
     * Height of the header block above the grid, in pixels.
     *
     * Two lines on a narrow panel: the date and clock stack on the left and the
     * month title needs its own row, because a portrait phone leaves about
     * 260 px between the clock and the first chevron and neither title fits
     * there at a readable size. 112 dp is what the two rows actually need —
     * 96 dp put the title's descenders on top of the weekday strip.
     */
    private fun headerH(widthPx: Int): Float =
        dp(if (isNarrow(widthPx)) 112f else 56f) * (model?.uiScale ?: 1f)

    private fun isNarrow(widthPx: Int): Boolean = (widthPx / density) < 600f

    /** Height of the weekday strip, in pixels. */
    private val weekdayH get() = dp(28f) * (model?.uiScale ?: 1f)

    private val margin get() = dp(12f) * (model?.uiScale ?: 1f)

    /** Right column width, following the wall's own breakpoints. */
    private fun listWidth(totalW: Int): Int {
        val widthDp = totalW / density
        val listDp = if (widthDp >= 1600f) 420f else 320f
        return (listDp * density * (model?.uiScale ?: 1f)).toInt()
    }

    /** Height of the agenda card's own header, in pixels. */
    private fun cardHeaderH(): Float = dp(64f) * (model?.uiScale ?: 1f)

    private val gridRect = RectF()
    private val tableRect = RectF()
    private val listRect = RectF()
    /** The child list's band: [listRect] minus the card's header. */
    private val agendaRect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)

        val m = model
        if (m == null) {
            grid.measure(exactly(0), exactly(0))
            agenda.measure(exactly(0), exactly(0))
            return
        }

        val header = headerH(w)
        val contentTop = margin + header + weekdayH
        val contentBottom = h - margin
        val contentH = (contentBottom - contentTop).coerceAtLeast(1f)

        if (m.table != null || m.checklist != null) {
            // A table or a list takes the whole band: there is no agenda column
            // because neither points at a day, and no weekday strip because the
            // columns are not days.
            val band = RectF()
            band.set(margin, margin + header, w - margin.toFloat(), contentBottom)
            val child = if (m.checklist != null) listChild() else tableGrid
            if (m.checklist != null) checklistRect.set(band) else tableRect.set(band)
            child.measure(
                exactly(band.width().toInt().coerceAtLeast(1)),
                exactly(band.height().toInt().coerceAtLeast(1)),
            )
            child.layout(
                band.left.toInt(), band.top.toInt(),
                band.right.toInt(), band.bottom.toInt(),
            )
            // Zero-size the calendar children so a stale measurement cannot draw.
            grid.measure(exactly(0), exactly(0))
            agenda.measure(exactly(0), exactly(0))
            return
        }

        if (m.twoPane) {
            val listW = listWidth(w)
            val gap = dp(16f) * m.uiScale
            gridRect.set(margin, contentTop, w - margin - listW - gap, contentBottom)
            listRect.set(w - margin - listW, contentTop, w - margin.toFloat(), contentBottom)
            agendaRect.set(
                listRect.left, listRect.top + cardHeaderH(),
                listRect.right, listRect.bottom,
            )
            agenda.measure(
                exactly(agendaRect.width().toInt().coerceAtLeast(1)),
                exactly(agendaRect.height().toInt().coerceAtLeast(1)),
            )
        } else {
            // Single column: the wall gives the agenda a share of the remaining
            // height and the grid the rest, with a gap between them. The weight
            // is 0.45 on a tall window and 0.8 on a short one so a phone-sized
            // panel still shows a few agenda rows.
            val shortWindow = (h / density) < 700f
            val agendaWeight = if (shortWindow) 0.8f else 0.45f
            val gap = dp(12f) * m.uiScale
            val total = (contentH - gap).coerceAtLeast(2f)
            // agenda gets agendaWeight/(1+agendaWeight) of `total`.
            val agendaH = total * agendaWeight / (1f + agendaWeight)
            val gridH = total - agendaH
            gridRect.set(margin, contentTop, w - margin.toFloat(), contentTop + gridH)
            listRect.set(
                margin,
                contentTop + gridH + gap,
                w - margin.toFloat(),
                contentBottom,
            )
            // The card's own header (weekday, date, distance line) sits above
            // the rows, exactly as the wall's Compose card has it. Passing the
            // whole card height to the child would draw row zero underneath the
            // header text.
            agendaRect.set(
                listRect.left, listRect.top + cardHeaderH(),
                listRect.right, listRect.bottom,
            )
            agenda.measure(
                exactly(agendaRect.width().toInt().coerceAtLeast(1)),
                exactly(agendaRect.height().toInt().coerceAtLeast(1)),
            )
        }

        grid.measure(
            exactly(gridRect.width().toInt().coerceAtLeast(1)),
            exactly(gridRect.height().toInt().coerceAtLeast(1)),
        )
        grid.layout(
            gridRect.left.toInt(), gridRect.top.toInt(),
            gridRect.right.toInt(), gridRect.bottom.toInt(),
        )
        agenda.layout(
            agendaRect.left.toInt(), agendaRect.top.toInt(),
            agendaRect.right.toInt(), agendaRect.bottom.toInt(),
        )
    }

    private fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Children were laid out in onMeasure; a ViewGroup still has to record
        // it, and doing it here keeps a re-layout without a re-measure correct.
        checklistView.layout(
            checklistRect.left.toInt(), checklistRect.top.toInt(),
            checklistRect.right.toInt(), checklistRect.bottom.toInt(),
        )
        tableGrid.layout(
            tableRect.left.toInt(), tableRect.top.toInt(),
            tableRect.right.toInt(), tableRect.bottom.toInt(),
        )
        grid.layout(
            gridRect.left.toInt(), gridRect.top.toInt(),
            gridRect.right.toInt(), gridRect.bottom.toInt(),
        )
        agenda.layout(
            agendaRect.left.toInt(), agendaRect.top.toInt(),
            agendaRect.right.toInt(), agendaRect.bottom.toInt(),
        )
    }

    // ---- drawing -----------------------------------------------------------

    override fun dispatchDraw(canvas: Canvas) {
        val m = model ?: return
        val header = headerH(width)
        chrome.drawHeader(canvas, width, margin, header, m)
        if (m.table != null) {
            // No weekday strip in table mode: the columns are the table's axis,
            // not the week, and drawing Mon..Sun over a meal plan's columns
            // would label them wrongly.
            super.dispatchDraw(canvas)
            return
        }
        chrome.drawWeekdays(canvas, margin + header, weekdayH, m, gridRect)
        // The card is drawn in both layouts: wide panels put it beside the grid,
        // narrow ones below it, exactly as the wall does. The two-pane case used
        // to be the only one with an outline, which made a stacked panel look
        // like an unstyled list floating under the calendar.
        chrome.drawCard(canvas, listRect, m)
        chrome.drawCardHeader(canvas, listRect, m)
        super.dispatchDraw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        // Background is painted by the View's own background drawable.
    }

    // ---- touch -------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val m = model ?: return false
        if (event.actionMasked != MotionEvent.ACTION_UP) {
            return event.actionMasked == MotionEvent.ACTION_DOWN
        }
        val x = event.x
        val y = event.y

        // The frame's edge strip belongs to the device shell, not to the app —
        // the same rule the wall applies. A remote tap in that strip must be
        // ignored rather than resolved to whatever is underneath.
        val edge = com.monthbird.app.ui.theme.EdgeInsets.Default.left.value * density * m.uiScale
        if (x < edge || y < edge || x > width - edge || y > height - edge) {
            listener?.onEdgeTap()
            return true
        }

        // Header controls first: they sit above everything else.
        val controls = chrome.controlRects(width, margin, headerH(width), m)
        when {
            controls[Region.PREV]!!.contains(x, y) -> { listener?.onPrevMonth(); return true }
            controls[Region.NEXT]!!.contains(x, y) -> { listener?.onNextMonth(); return true }
            controls[Region.TODAY]!!.contains(x, y) -> { listener?.onToday(); return true }
        }

        if (m.table != null) {
            if (!tableRect.contains(x, y)) return true
            return tableGrid.dispatchTouchEvent(
                MotionEvent.obtain(event).apply {
                    setLocation(x - tableRect.left, y - tableRect.top)
                }
            )
        }

        // Then the children, through their real hit-testing.
        if (gridRect.contains(x, y)) {
            return grid.dispatchTouchEvent(
                MotionEvent.obtain(event).apply {
                    // Children expect coordinates in their own space.
                    setLocation(x - gridRect.left, y - gridRect.top)
                }
            )
        }
        if (m.twoPane && listRect.contains(x, y)) {
            return agenda.dispatchTouchEvent(
                MotionEvent.obtain(event).apply {
                    setLocation(x - listRect.left, y - listRect.top)
                }
            )
        }
        return true
    }

    /** Bounds of a day cell in panel coordinates, for tests and diagnostics. */
    fun dayCellBounds(day: Int): android.graphics.Rect? {
        val m = model ?: return null
        val met = com.monthbird.app.hub.render.MonthGridLayout.measure(
            widthPx = gridRect.width().toInt(),
            heightPx = gridRect.height().toInt(),
            leadingBlanks = m.month.leadingBlanks,
            daysInMonth = m.month.month.lengthOfMonth(),
            densityPx = density,
            uiScale = m.uiScale,
            fontScale = m.fontScale,
        ) ?: return null
        val cell = met.cellFor(
            day = day,
            leadingBlanks = m.month.leadingBlanks,
            daysInMonth = m.month.month.lengthOfMonth(),
        ) ?: return null
        return android.graphics.Rect(
            (gridRect.left + cell.left).toInt(),
            (gridRect.top + cell.top).toInt(),
            (gridRect.left + cell.left + cell.width).toInt(),
            (gridRect.top + cell.top + cell.height).toInt(),
        )
    }


    /**
     * The chrome the Compose screen paints: status bar, month title, arrows and
     * the weekday initials.
     *
     * Split out so `WallPanelView` only decides *where* things go. None of this
     * is a font decision the wall makes in Compose — the sizes are derived from
     * the panel height so a TV and a photo frame read the same.
     */
    private class ChromePaint(context: Context) {
        var palette: GridPalette = DUMMY
        var fontScale: Float = 1f
        var uiScale: Float = 1f

        private val density = context.resources.displayMetrics.density
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        private val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val card = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val rounded = RectF()

        private fun dp(v: Float) = v * density * uiScale

        /** Draws date+time on the left and the month title with arrows. */
        fun drawHeader(canvas: Canvas, width: Int, margin: Float, headerH: Float, m: Model) {
            val cy = margin + headerH / 2f
            val base = margin + headerH * 0.55f

            // Left: the wall's date + clock, in the display zone.
            text.color = palette.muted
            text.textSize = dp(13f) * fontScale
            val dateText = m.today.format(
                DateTimeFormatter.ofPattern("yyyy/M/d (EEEE)", Locale.getDefault())
            )
            canvas.drawText(dateText, margin, base - dp(4f), text)

            text.color = palette.text
            text.textSize = dp(22f) * fontScale
            val now = java.time.LocalTime.now(m.prefs.zone)
                .format(DateTimeFormatter.ofPattern(if (m.prefs.clock24) "HH:mm" else "h:mm"))
            canvas.drawText(now, margin, base + dp(24f) * fontScale, text)

            // Right: prev / next / today, hit-testable. Laid out before the
            // title because the title has to fit in what is left.
            //
            // In table mode they are not drawn at all. A table has no months to
            // page and no "today" to jump to, and the touch handler already
            // ignores them there — drawing controls that do nothing would be a
            // promise the frame cannot keep.
            val controls = controlRects(width, margin, headerH, m)
            if (m.table != null) {
                bold.color = palette.text
                bold.textSize = dp(20f) * fontScale
                val tableTitle = m.table.table.title
                val w = bold.measureText(tableTitle)
                canvas.drawText(tableTitle, width / 2f - w / 2f, cy + dp(7f), bold)
                return
            }
            stroke.color = palette.text
            stroke.strokeWidth = dp(2f)
            for (region in listOf(Region.PREV, Region.NEXT)) {
                val r = controls[region]!!
                val cx = r.centerX()
                val half = dp(6f)
                val dir = if (region == Region.PREV) -1 else 1
                canvas.drawLine(
                    cx - dir * half / 2f, cy - half,
                    cx + dir * half / 2f, cy,
                    stroke,
                )
                canvas.drawLine(
                    cx + dir * half / 2f, cy,
                    cx - dir * half / 2f, cy + half,
                    stroke,
                )
            }
            val todayRect = controls[Region.TODAY]!!
            text.color = palette.accent
            text.textSize = dp(14f) * fontScale
            val todayLabel = "今天"
            canvas.drawText(
                todayLabel,
                todayRect.centerX() - text.measureText(todayLabel) / 2f,
                cy + dp(5f),
                text,
            )

            // The date, the title and the controls used to be placed
            // independently — left margin, width/2, right edge — and on a
            // portrait phone the date text and the title drew on top of each
            // other. Measured first, then either clamped into the gap the side
            // blocks leave (one row) or moved to its own row (two rows).
            bold.color = palette.text
            bold.textSize = dp(20f) * fontScale
            // In table mode the title is the table's own. It is the one piece
            // of chrome that survives the switch, because a bare grid with no
            // name does not say what it is.
            val title = m.table?.table?.title ?: m.month.month.atDay(1).format(
                DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())
            )
            val titleW = bold.measureText(title)
            if (headerH > dp(70f) * uiScale) {
                // Two-row header: the title owns the second row, centred, with
                // room between its descenders and the weekday strip below.
                val secondRowY = margin + headerH - dp(18f) * uiScale
                canvas.drawText(title, width / 2f - titleW / 2f, secondRowY, bold)
            } else {
                val leftEdge = margin + maxOf(
                    text.measureText(dateText),
                    // The clock is larger than the date line beside it.
                    dp(22f) * fontScale * 2.6f,
                ) + dp(8f)
                val rightEdge = controls[Region.PREV]!!.left - dp(8f)
                val x = (width / 2f - titleW / 2f).coerceIn(leftEdge, rightEdge - titleW)
                canvas.drawText(title, x, cy + dp(7f), bold)
            }
        }

        /**
         * The seven weekday initials above the grid.
         *
         * The first column's weekday is derived from the *grid's* own
         * `leadingBlanks`, not from `prefs.firstDayOfWeek`.
         *
         * Those two normally agree, but they are separate values travelling
         * through separate paths — the model is built from the wall's snapshot
         * and the prefs ride alongside it. When a reinstall reset the prefs to
         * MONDAY while the published month still had SUNDAY leading blanks, the
         * strip and the grid disagreed by one column and every label sat over
         * the wrong day. A remote frame cannot show a contradiction the wall
         * does not have, so the header takes its answer from the grid it labels.
         */
        fun drawWeekdays(canvas: Canvas, top: Float, h: Float, m: Model, gridRect: RectF) {
            val colW = gridRect.width() / 7f
            text.color = palette.muted
            text.textSize = dp(12f) * fontScale
            val base = top + h * 0.75f

            // Day of week of the first cell: the 1st is at column `leadingBlanks`,
            // so column 0 is (dayOfWeek of the 1st) minus that many days.
            val firstOfMonth = m.month.month.atDay(1)
            val columnZero = firstOfMonth.dayOfWeek.minus(m.month.leadingBlanks.toLong())

            for (i in 0 until 7) {
                val day = columnZero.plus(i.toLong())
                val label = day.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    .uppercase(Locale.getDefault())
                val cx = gridRect.left + colW * i + colW / 2f
                canvas.drawText(label, cx - text.measureText(label) / 2f, base, text)
            }
        }

        /** The agenda card's outline, so the right column reads as a panel. */
        fun drawCard(canvas: Canvas, rect: RectF, m: Model) {
            card.color = palette.outline
            card.strokeWidth = dp(1f)
            rounded.set(rect)
            canvas.drawRoundRect(rounded, dp(10f), dp(10f), card)
        }

        /**
         * The card's own header: weekday, date and how far that day is from today.
         *
         * The distance line is the state-memory/countdown feature ("已过去 2 天" /
         * "还有 16 天"), and it belongs here rather than in a grid cell because
         * the number is about the *selected* day and a cell has no room for a
         * sentence. A remote panel that omitted it would be missing the one
         * thing a person looks at this card for.
         *
         * The strings are literal Chinese rather than resources: this renderer
         * draws a fixed frame for the wall's own language, and a `Resources`
         * lookup would need the panel's language, which is wall state the model
         * does not carry yet.
         */
        fun drawCardHeader(canvas: Canvas, rect: RectF, m: Model) {
            val left = rect.left + dp(14f) * uiScale
            val top = rect.top + dp(18f) * uiScale

            // `m.month` is the MonthGridView model: its `month` is the YearMonth
            // and its `selectedDay` the highlighted day.
            val selected = if (m.month.selectedDay >= 1) {
                runCatching { m.month.month.atDay(m.month.selectedDay) }.getOrNull()
            } else null

            if (selected != null) {
                text.color = palette.muted
                text.textSize = dp(12f) * fontScale
                canvas.drawText(
                    selected.format(
                        java.time.format.DateTimeFormatter.ofPattern("EEEE", Locale.getDefault())
                    ),
                    left, top, text,
                )

                bold.color = palette.text
                bold.textSize = dp(18f) * fontScale
                canvas.drawText(
                    selected.format(
                        java.time.format.DateTimeFormatter
                            .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                            .withLocale(Locale.getDefault())
                    ),
                    left, top + dp(26f) * uiScale, bold,
                )

                val distance = com.monthbird.app.calendar.DayDistance.read(m.today, selected)
                val label = when (distance.direction) {
                    com.monthbird.app.calendar.DayDistance.Direction.TODAY -> "今天"
                    com.monthbird.app.calendar.DayDistance.Direction.FUTURE ->
                        "还有 ${distance.days} 天"
                    com.monthbird.app.calendar.DayDistance.Direction.PAST ->
                        "已过去 ${distance.days} 天"
                }
                text.color = palette.accent
                text.textSize = dp(13f) * fontScale
                canvas.drawText(label, left, top + dp(48f) * uiScale, text)
            }
        }

        /**
         * Hit boxes for the header controls in panel coordinates.
         *
         * Sizes come from [Touch.minTarget], not from the glyph: a 20 dp chevron
         * with a 20 dp hit box is unusable at arm's length, which is the rule
         * the wall itself follows.
         */
        fun controlRects(width: Int, margin: Float, headerH: Float, m: Model): Map<Region, RectF> {
            val size = Touch.minTargetPx(density, uiScale)
            // A two-row header puts the controls on the first row, next to the
            // clock: centring them in a 96 dp block would leave them floating
            // between the two rows with no row of text they belong to.
            val cy = if (headerH > dp(70f) * uiScale) {
                margin + dp(28f) * uiScale
            } else {
                margin + headerH / 2f
            }
            val top = cy - size / 2f
            val right = width - margin
            val todayW = dp(56f) * fontScale
            return mapOf(
                Region.TODAY to RectF(right - todayW, top, right, top + size),
                Region.NEXT to RectF(right - todayW - size, top, right - todayW, top + size),
                Region.PREV to RectF(
                    right - todayW - size * 2, top, right - todayW - size, top + size,
                ),
            )
        }

        companion object {
            private val DUMMY = GridPalette(
                selectedBg = 0, todayBg = 0, onFill = 0,
                text = 0, accent = 0, muted = 0,
                dots = emptyList(), paper = -1, outline = 0, dim = 0, todayStroke = 0,
            )
        }    }
}
