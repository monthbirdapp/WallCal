package com.monthbird.app.ui

import com.monthbird.app.PerfTrace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.min

/**
 * Traditional-View month grid. The hot rendering path of the wall unit:
 * one View, one onDraw pass over 42 cells, no recomposition, no runtime
 * codegen — cheap on JIT-bound low-end devices. Business state lives in
 * the ViewModel (:core + data layers); this class only projects it.
 *
 * Usage: [setModel] replaces the full display state (idempotent, cheap
 * diff via invalidate); [onDaySelected] reports taps back upward.
 */
class MonthGridView(context: Context) : View(context), RegionSource {

    interface Listener {
        /** Day numbers outside 1..daysInMonth are leading blanks. */
        fun onDaySelected(day: Int)

        /**
         * A tap on a leading/trailing cell that belongs to an adjacent month
         * (反馈 2026-12-06): the dim days are real dates, and tapping one
         * switches the grid to that month with the day selected.
         */
        fun onAdjacentDay(date: LocalDate) {}

        /**
         * SIDE_PANEL §5.3 (v1.1): a tap on a drawn chip — the caller selects
         * the day and asks the side panel to highlight [eventKey]; no
         * detail window opens from the grid.
         */
        fun onChipSelected(day: Int, eventKey: String) {}

        /** Horizontal fling on the grid: -1 = swipe right (previous), +1 = next. */
        fun onSwipeMonth(direction: Int) {}
    }

    /** Up to three event lines per day: title + source colour index. */
    data class DayEvent(
        val title: String,
        val feedIndex: Int,
        /**
         * Identity for the §5.3 highlight (SIDE_PANEL v1.1): a chip tap
         * selects the day AND washes this row in the side panel for 1s —
         * no detail window. uid/localId/title so either store feeds it.
         */
        val occKey: String = "",
        /** A scheduled checklist; its dot is a square, same as the agenda. */
        val task: Boolean = false,
        /** "09:00" (or "09:00 提醒") drawn in the chip's time colour; empty for all-day. */
        val time: String = "",
    )

    /** Everything the grid draws, delivered as one immutable snapshot. */
    data class Model(
        val month: YearMonth,
        val leadingBlanks: Int,
        val selectedDay: Int,
        val today: Int?, // day-of-month if the grid month is the current month, else null
        /** day -> dot color indices (feed colors), max 3 shown. */
        val dots: Map<Int, List<Int>> = emptyMap(),
        /**
         * NAVBAR_CONTENT §15.3 (v1.9): days carrying an important-day mark —
         * birthday / anniversary (yearly, so the mark recurs) and a countdown
         * NOT yet past. One Ø6 accent disc above the numeral, ONE kind for
         * every source: the dot says "this day is worth noting"; the sidebar
         * answers "what".
         */
        val importantDays: Set<Int> = emptySet(),
        /** day -> event titles, max 3 drawn under the day number. */
        val events: Map<Int, List<DayEvent>> = emptyMap(),
        /**
         * Total events per day. [events] is capped at the number the grid can
         * draw, so "+N" must use the real count, not the list size.
         */
        val counts: Map<Int, Int> = emptyMap(),
        /** User font-size multiplier, same knob the Compose typography uses. */
        val fontScale: Float = 1.0f,
        /** Whole-UI scale from the display-size picker. The View's own pixel
         *  size already reflects it via Compose density; this keeps the dp
         *  floors (minimum glyph sizes) consistent with that scaling. */
        val uiScale: Float = 1.0f,
        /** Draw event titles (two-pane). Single-column grids show dot rows:
         *  a 114dp-wide cell fits about six characters, which is noise. */
        val showTitles: Boolean = true,
        /** Columns (0..6) tinted as weekend (DESIGN §4); depends on the
         *  user's first-day-of-week, so it arrives with the model. */
        val weekendCols: Set<Int> = setOf(5, 6),
    )

    companion object {
        private const val COLS = 7

        /** Rows are fixed at six so a 5-row month never reflows the grid. */
        private const val ROWS_TOTAL = 6

        /** Day numbers as text, built once instead of 42 allocations per draw. */
        private val DAY_TEXT = Array(32) { it.toString() }
    }

    var listener: Listener? = null

    private val flingDetector = android.view.GestureDetector(
        context,
        object : android.view.GestureDetector.SimpleOnGestureListener() {
            // Required for the detector to track the gesture through to a fling.
            override fun onDown(e: android.view.MotionEvent): Boolean = true

            override fun onFling(
                e1: android.view.MotionEvent?,
                e2: android.view.MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                // With the glide on, the drag path below owns month changes —
                // it follows the finger and animates the flip itself, so an
                // immediate switch here would jump ahead of the slide.
                if (!glideEnabled &&
                    kotlin.math.abs(velocityX) > kotlin.math.abs(velocityY) * 1.2f
                ) {
                    listener?.onSwipeMonth(if (velocityX < 0) 1 else -1)
                    return true
                }
                return false
            }
        },
    )

    private var model: Model? = null

    /**
     * Cell geometry, delegated to [MonthGridLayout].
     *
     * The arithmetic used to live here, which meant it could only be checked by
     * looking at a screen. It now lives in `:hub` as a pure function with its
     * own tests, and every renderer — this View, the headless rasteriser, a
     * firmware — consumes the same numbers. This class keeps only what needs a
     * `Canvas`.
     *
     * Row scheme (设计修正 2026-12-07): rows fill the room actually left
     * under the weekday header (cellH = height/rows), with a ~120 design-px
     * per-row floor below which the canvas scrolls instead ([maxScroll]).
     * The design scale comes from the *screen* width so a two-pane column
     * cannot shrink the glyphs.
     */
    private data class Dm(val widthPx: Int, val heightPx: Int, val density: Float)

    /** Physical display size; see realDisplayMetrics in this file. */
    private fun realDisplayMetrics(res: android.content.res.Resources): Dm {
        val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE)
            as android.view.WindowManager
        return if (android.os.Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            Dm(b.width(), b.height(), res.displayMetrics.density)
        } else {
            @Suppress("DEPRECATION")
            val d = wm.defaultDisplay
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(m)
            Dm(m.widthPixels, m.heightPixels, m.density)
        }
    }

    private fun metrics(): com.monthbird.app.hub.render.MonthGridLayout.Metrics? {
        val m = model ?: return null
        return metricsFor(m)
    }

    private fun metricsFor(m: Model): com.monthbird.app.hub.render.MonthGridLayout.Metrics? {
        val density = resources.displayMetrics.density
        // DESIGN_BASELINE §4: the scale is a *screen* quantity — a pane must
        // not shrink the picture because its own box is shorter. Real glass
        // metrics: displayMetrics still carves out hidden system-bar insets
        // (1056 of 1080 on the bench), which shrinks every design value ~5%
        // (see realDisplayMetrics, 2026-12-07).
        val dm = realDisplayMetrics(resources)
        val screenScale = com.monthbird.app.hub.render.DesignBaseline
            .designScale(dm.widthPx, dm.heightPx)
        // 行高 scheme (设计修正 2026-12-07, supersedes 反馈 2026-12-06): rows
        // FILL the viewport — cellH = height/usedRows, a 5-row month must show
        // all five rows, never park the last week below the fold. The old 180
        // design-px floor did exactly that on the bench: the canvas grew to
        // 900px and row 5 scrolled under the nav bar. Only a truly short
        // panel (rows would drop under ~120 design px, where the number zone
        // + one chip stop fitting) keeps the scroll fallback.
        val screenUi = screenScale * m.uiScale
        val minRowH = 120f * screenUi
        val sizedRows = maxOf(
            (m.leadingBlanks + m.month.lengthOfMonth() + 6) / 7,
            com.monthbird.app.hub.render.MonthGridLayout.MIN_SIZED_ROWS,
        )
        return com.monthbird.app.hub.render.MonthGridLayout.measure(
            widthPx = width,
            heightPx = maxOf(height.toFloat(), sizedRows * minRowH).toInt(),
            leadingBlanks = m.leadingBlanks,
            daysInMonth = m.month.lengthOfMonth(),
            densityPx = density,
            uiScale = m.uiScale,
            fontScale = m.fontScale,
            designScale = screenScale,
        )
    }

    /** How much of the fixed-height grid hides below the fold right now. */
    private fun maxScroll(): Float {
        val met = metrics() ?: return 0f
        val contentH = met.usedRows * met.cellH
        return (contentH - height).coerceAtLeast(0f)
    }

    private var scrollY = 0f

    /**
     * Grid cell under a point, cross-month days included.
     *
     * The hit test is padded to the minimum touch target by growing a cell
     * outwards from its centre — a full-width cell is already far larger than
     * 48 dp, but the last column and the short final row are not guaranteed
     * to be, especially in portrait. Padded cells are then resolved by nearest
     * centre so an ambiguous point between two of them is stable.
     *
     * 反馈 2026-12-06: the dim leading/trailing numerals are real dates and
     * their cells answer taps — callers resolve them via [Listener.onAdjacentDay].
     */
    override fun regionAt(x: Float, y: Float): Int? {
        val m = model ?: return null
        val met = metrics() ?: return null
        val col = (x / met.cellW).toInt().coerceIn(0, COLS - 1)
        val row = ((y + scrollY - met.gridTop) / met.cellH).toInt()
        if (row < 0 || row >= met.usedRows) return null
        return row * COLS + col - m.leadingBlanks + 1
    }

    override fun regionBounds(id: Int): Rect? = cellBounds(id)

    override fun isRegionClickable(id: Int): Boolean {
        val m = model ?: return false
        val met = metrics() ?: return false
        val index = id + m.leadingBlanks - 1
        return index in 0 until met.usedRows * COLS
    }

    /** Kept as the a11y/hit-test entry point so one geometry serves both. */
    private fun dayAt(x: Float, y: Float): Int? = regionAt(x, y)

    private fun cellBounds(day: Int): Rect? {
        val m = model ?: return null
        val met = metrics() ?: return null
        val index = m.leadingBlanks + day - 1
        if (index < 0) return null
        val row = index / COLS
        val col = index % COLS
        return Rect(
            (col * met.cellW).toInt(),
            (met.gridTop + row * met.cellH).toInt(),
            ((col + 1) * met.cellW).toInt(),
            (met.gridTop + (row + 1) * met.cellH).toInt(),
        )
    }

    /**
     * The grid is a canvas, so TalkBack would otherwise see one unlabeled
     * view. Every day is exposed as a virtual button with its date and the
     * number of events; activating it selects the day like a tap does.
     */
    private val a11yHelper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = dayAt(x, y) ?: HOST_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            val m = model ?: return
            for (day in 1..m.month.lengthOfMonth()) virtualViewIds.add(day)
        }

        override fun onPopulateNodeForVirtualView(
            id: Int,
            node: AccessibilityNodeInfoCompat,
        ) {
            val m = model
            val bounds = cellBounds(id)
            if (m == null || bounds == null) {
                // The framework requires non-empty text and bounds.
                node.contentDescription = ""
                node.setBoundsInParent(Rect())
                return
            }
            val date = m.month.atDay(id)
            val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
                .withLocale(Locale.getDefault())
            val eventCount = m.events[id]?.size ?: 0
            node.contentDescription = if (eventCount > 0) {
                date.format(formatter) + ", " + context.getString(
                    com.monthbird.app.R.string.events_count, eventCount
                )
            } else {
                date.format(formatter)
            }
            node.className = "android.widget.Button"
            node.isClickable = true
            node.isFocusable = true
            node.isSelected = id == m.selectedDay
            node.setBoundsInParent(bounds)
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(
            id: Int,
            action: Int,
            arguments: android.os.Bundle?,
        ): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                selectDay(id)
                return true
            }
            return false
        }
    }

    init {
        ViewCompat.setAccessibilityDelegate(this, a11yHelper)
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFF1C1B1F.toInt()
    }

    /** ARGB mix: fraction [f] of [a]'s channels over [b], alpha kept from [a]. */
    private fun mix(a: Int, b: Int, f: Float): Int {
        val ar = (a shr 16) and 0xFF
        val ag = (a shr 8) and 0xFF
        val ab = a and 0xFF
        val br = (b shr 16) and 0xFF
        val bg = (b shr 8) and 0xFF
        val bb = b and 0xFF
        fun ch(ca: Int, cb: Int) = (cb + (ca - cb) * f).toInt().coerceIn(0, 255)
        return (a and 0xFF000000.toInt()) or
            (ch(ar, br) shl 16) or
            (ch(ag, bg) shl 8) or
            ch(ab, bb)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val cellBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Event-chip fill (feed colour at [chipAlphaF]) — separate paint so the
     *  per-chip alpha never fights the press wash sharing [cellBgPaint]. */
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Resolved per draw, from the design tokens (same spec the Compose skin
    // uses).
    private var selectedBg = 0xFFE8DEFF.toInt()
    /**
     * Pressed-cell wash. A low-alpha version of the accent reads as "held"
     * on both skins without inventing a colour outside the palette; the
     * classic-View path has no ripple to fall back on.
     */
    private var pressBg = 0x1A3E5A4B
    private var todayBg = 0xFFE7F2EC.toInt()
    private var onBg = 0xFF1C1B1F.toInt()
    private var baseColor = 0xFF1C1B1F.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var dotColors = intArrayOf()
    private var importantDays: Set<Int> = emptySet()
    private var mutedColor = 0xFF6B675E.toInt()
    private var weekendSurface = 0xFFFFFFFF.toInt()
    private var onSurfaceColor = 0xFF1C1B1F.toInt()
    /** DESIGN §5/§8: chip tint over the page — 10% light, 18% dark. */
    private var chipAlphaF = 0.10f

    /** Printed facsimile skin: serif numerals and hairline rules between cells. */
    private var facsimile = false
    /**
     * CLAY-style cells: kept for palette compatibility; the DESIGN v1.1
     * month states (§4) replaced the block drawing itself.
     */
    private var blockCells = false
    private var todayStroke = 0
    private var cellRadiusPx = 0f
    private var ruleColor = 0xFFB7B1A5.toInt()
    private var serifBold: Typeface = Typeface.DEFAULT_BOLD
    private var serifPlain: Typeface = Typeface.DEFAULT
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    /** Cached so a rule is one `drawLine`, not a per-frame allocation. */
    private val ruleWidth = 1f

    /**
     * Whole palette from the design tokens (same spec the Compose skin uses).
     * Skinning the classic View is therefore a data swap, never a code change.
     */
    fun setPalette(p: com.monthbird.app.ui.theme.GridPalette) {
        selectedBg = p.selectedBg
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        todayBg = p.todayBg
        onBg = p.onFill
        baseColor = p.text
        accentColor = p.accent
        textPaint.color = baseColor
        dotColors = p.dots.toIntArray()
        mutedColor = p.muted
        // WEEK v1.2: month row lines follow the hairline floor — @40%
        // (1.50:1), the @18% variant measured below 1.2:1 and read as none.
        ruleColor = p.muted and 0x00FFFFFF or (0x66 shl 24)
        facsimile = p.facsimile
        blockCells = p.blockCells
        weekendSurface = p.surface
        onSurfaceColor = p.onSurface
        chipAlphaF = p.chipAlpha
        todayStroke = p.todayStroke
        cellRadiusPx = 12f * resources.displayMetrics.density
        // The facsimile skin's whole point is printed-looking numerals, and the
        // difference between DEFAULT and SERIF at a grid cell's size is the
        // difference between "a screen with brown text" and "a calendar".
        serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        serifPlain = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        invalidate()
    }

    private var lastPerfMonth: YearMonth? = null
    private var lastDrawnModel: Model? = null

    fun setModel(model: Model) {
        if (this.model == model) return
        if (model.month != lastPerfMonth) {
            lastPerfMonth = model.month
            // A new month starts at its first row, never mid-scroll.
            scrollY = 0f
            // Pager flip (反馈 2026-12-06): the drag left dragX at the flipped
            // position and the neighbour page was already drawing this month
            // at rest — resetting to 0 here lands the new model exactly where
            // that page sat, with no pop. A flip from the arrows had dragX at
            // 0 already, so this is a no-op for them.
            dragX = 0f
            glideAnim?.cancel()
            PerfTrace.start("month-draw")
        }
        this.model = model
        invalidate()
        a11yHelper.invalidateRoot()
    }

    override fun onDraw(canvas: Canvas) {
        val drawT0 = android.os.SystemClock.uptimeMillis()
        val m = model ?: return
        val freshModel = m !== lastDrawnModel
        if (freshModel) {
            lastDrawnModel = m
            PerfTrace.end("month-draw")
            PerfTrace.mark("grid-drawn")
            com.monthbird.app.perf.PerfBaseline.onFrameDrawn()
            com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("mode")
        }
        // Fixed-height scheme: the layout is taller than the viewport may be;
        // clamp and translate. Everything below draws in grid coordinates.
        scrollY = scrollY.coerceIn(0f, maxScroll())
        // 反馈 2026-12-06: the scrolled rows must stop at this View's top —
        // without an explicit clip they slid under the fixed weekday header.
        // (Compose's AndroidView host does not clip by default.)
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.save()
        // Glide (反馈 2026-12-06): the page slides horizontally while the
        // drag or its settle animation runs; 0f at rest.
        canvas.translate(dragX, -scrollY)
        drawGrid(canvas, m)
        // True pager (反馈 2026-12-06): the side the drag reveals draws the
        // adjacent month's page, offset by exactly one width so the two tile.
        if (dragX < -1f) {
            neighborNext?.let { n ->
                canvas.save()
                canvas.translate(width.toFloat(), 0f)
                drawGrid(canvas, n)
                canvas.restore()
            }
        } else if (dragX > 1f) {
            neighborPrev?.let { n ->
                canvas.save()
                canvas.translate(-width.toFloat(), 0f)
                drawGrid(canvas, n)
                canvas.restore()
            }
        }
        canvas.restore()
        if (freshModel) {
            PerfTrace.mark("grid-onDraw ${android.os.SystemClock.uptimeMillis() - drawT0}ms")
        }
    }

    /** Neighbour pages for the pager glide; null = blank panel behind. */
    var neighborPrev: Model? = null
    var neighborNext: Model? = null

    /** One month page drawn at the canvas origin (the caller translates). */
    private fun drawGrid(canvas: Canvas, m: Model) {
        val met = metricsFor(m) ?: return
        val contentH = met.usedRows * met.cellH
        val daysInMonth = m.month.lengthOfMonth()
        val usedRows = met.usedRows
        val density = resources.displayMetrics.density * m.uiScale
        val cellW = met.cellW
        val cellH = met.cellH
        val gridTop = met.gridTop
        // Every size below comes from MonthGridLayout: an AWT rasteriser or a
        // firmware reads the same fields, so a change here cannot leave them
        // behind.
        val textSize = met.dayTextPx
        textPaint.textSize = textSize
        val dotRadius = met.dotRadius
        val selRadius = met.selectedRadius
        ringPaint.strokeWidth = (textSize * 0.045f).coerceAtLeast(1.5f)
        // DESIGN §9.1: the whole picture scales with the *screen* width over
        // the 1920 design canvas (a two-pane column must not shrink it),
        // times the UI-scale picker; every design-px constant below goes
        // through it.
        // DESIGN_BASELINE §4: the scale is a *screen* quantity — a pane must
        // not shrink the picture because its own box is shorter.
        val dm = realDisplayMetrics(resources)
        val screenScale = com.monthbird.app.hub.render.DesignBaseline
            .designScale(dm.widthPx, dm.heightPx)
        val designScale = screenScale * m.uiScale
        val prevMonthDays = m.month.minusMonths(1).lengthOfMonth()
        if (facsimile) {
            rulePaint.color = ruleColor
            rulePaint.strokeWidth = ruleWidth
            for (r in 0..usedRows) {
                val y = gridTop + r * cellH
                canvas.drawLine(0f, y, COLS * cellW, y, rulePaint)
            }
            for (c in 0..COLS) {
                val x = c * cellW
                canvas.drawLine(x, gridTop, x, gridTop + usedRows * cellH, rulePaint)
            }
        } else {
            // DESIGN §4: weekend columns carry a full-height surface tint, no
            // rounding, drawn once before any cell content. Two rects.
            if (m.weekendCols.isNotEmpty() && weekendSurface != 0) {
                cellBgPaint.color = weekendSurface
                for (col in m.weekendCols) {
                    if (col in 0 until COLS) {
                        canvas.drawRect(
                            col * cellW, 0f, (col + 1) * cellW, contentH, cellBgPaint,
                        )
                    }
                }
            }
            // DESIGN §9.3: 1px horizontal row lines only, never vertical.
            rulePaint.color = ruleColor
            rulePaint.strokeWidth = ruleWidth
            for (r in 1 until usedRows) {
                val y = gridTop + r * cellH
                canvas.drawLine(0f, y, COLS * cellW, y, rulePaint)
            }
        }

        for (row in 0 until usedRows) {
            for (col in 0 until COLS) {
                val index = row * COLS + col
                val day = index - m.leadingBlanks + 1
                val cellT = gridTop + row * cellH
                val cellB = cellT + cellH
                val cellL = col * cellW
                val cellR = cellL + cellW
                val inMonth = day in 1..daysInMonth
                // The numeral's position: DESIGN §4 puts its centre 32/33 px
                // from the cell's top-left; the facsimile keeps its centred,
                // printed-table habit.
                val numberCx = if (facsimile) cellL + cellW / 2f else cellL + 32f * designScale
                val numberCy = cellT + met.dayBaselineOffset

                if (!inMonth) {
                    // DESIGN §4: cross-month cells draw their dim numeral and
                    // nothing else — no events. They do answer taps now (反馈
                    // 2026-12-06): selectAt resolves them to the adjacent
                    // month's real date.
                    val dimDay = if (day < 1) day + prevMonthDays else day - daysInMonth
                    if (dimDay in 1..31) {
                        textPaint.typeface = Typeface.DEFAULT
                        textPaint.color = mutedColor
                        canvas.drawText(DAY_TEXT[dimDay], numberCx, numberCy + textSize / 3f, textPaint)
                    }
                    continue
                }

                val isSelected = day == m.selectedDay
                val isToday = day == m.today
                // Pressed-cell wash, drawn under everything else. It is the
                // only feedback a low-end panel gets (no ripple, no spring),
                // and it is what tells a user the tap landed while the detail
                // card is still composing.
                if (press.isPressed(day)) {
                    // Rounded like every other state shape (产品反馈
                    // 2026-12-06): the press wash was a square rect and
                    // clashed with the circle language around the number.
                    cellBgPaint.color = pressBg
                    canvas.drawRoundRect(
                        cellL + 1f, cellT + 1f, cellR - 1f, cellB - 1f,
                        cellRadiusPx, cellRadiusPx,
                        cellBgPaint,
                    )
                }
                // DESIGN §4 states: today = solid primary disc (Ø43) with an
                // onPrimary numeral; selected = whole-cell 2px primary stroke,
                // radius 14, never a fill (a wash under the event colours was
                // rejected in 产品反馈 2026-12-06). Both compose: disc = time,
                // stroke = focus.
                if (isToday) {
                    cellBgPaint.color = accentColor
                    canvas.drawCircle(numberCx, numberCy, selRadius, cellBgPaint)
                }
                if (isSelected) {
                    ringPaint.color = accentColor
                    ringPaint.strokeWidth = (2f * designScale).coerceAtLeast(1.5f)
                    canvas.drawRoundRect(
                        cellL + 1f, cellT + 1f, cellR - 1f, cellB - 1f,
                        14f * designScale, 14f * designScale,
                        ringPaint,
                    )
                }
                // §15.3 (v1.9): ONE mark for every important-day source —
                // Ø6 accent disc above the numeral. Not distinguished by
                // source: the dot says "worth noting", the sidebar says what.
                if (day in m.importantDays) {
                    cellBgPaint.color = accentColor
                    canvas.drawCircle(
                        numberCx,
                        cellT + 10f * designScale,
                        3f * designScale,
                        cellBgPaint,
                    )
                }
                textPaint.typeface = when {
                    facsimile -> if (isSelected || isToday) serifBold else serifPlain
                    isSelected || isToday -> Typeface.DEFAULT_BOLD
                    else -> Typeface.DEFAULT
                }
                textPaint.color = when {
                    isToday -> onBg // onPrimary: the numeral sits on the disc
                    else -> baseColor
                }
                canvas.drawText(DAY_TEXT[day], numberCx, numberCy + textSize / 3f, textPaint)

                // Event chips (DESIGN §5): fixed-height rounded capsules with
                // a feed-tinted ground and a solid feed bar, time prefix in a
                // feed mix, title in onSurface. The chip count is what gives
                // way on a short row, never the glyph size.
                val events = m.events[day]
                // 设计 2026-12-06: a cell too narrow for a few characters of
                // text (portrait phones, dense weeks) keeps the dots row —
                // every chip would ellipsize to "…" anyway.
                val wideEnoughForText = cellW >= met.chipTextPx * 8f
                if (m.showTitles && wideEnoughForText && !events.isNullOrEmpty()) {
                    val capacity = met.chipCapacity()
                    val shownCount = min(events.size, capacity)
                    val chipH = met.chipH
                    val chipGap = met.chipGap
                    val chipL = cellL + 12f * designScale
                    val chipR = cellR - 12f * designScale
                    val chipRadius = 9f * designScale
                    val total = m.counts[day] ?: events.size
                    val hidden = total - shownCount
                    if (hidden > 0) {
                        // 反馈 2026-12-06 定式：溢出指示完整占一个 chip 槽位
                        // （第 4 槽）——3 条 chip + 1 条 "… +N" 正好铺满，
                        // 文字在该槽位内垂直居中，跟 chip 同一节奏。
                        val slotY = cellT + met.chipTop + shownCount * (chipH + chipGap)
                        val moreSize = 12f * designScale
                        val baseline = (slotY + chipH / 2f + moreSize / 3f)
                            .coerceAtMost(cellB - 2f)
                        titlePaint.textSize = moreSize
                        titlePaint.typeface = Typeface.DEFAULT
                        titlePaint.textAlign = Paint.Align.LEFT
                        titlePaint.color = mutedColor
                        canvas.drawText("… +$hidden", chipL + 16f * designScale, baseline, titlePaint)
                    }
                    var chipT = cellT + met.chipTop
                    events.take(shownCount).forEach { ev ->
                        val feed = dotColors[ev.feedIndex.mod(dotColors.size.coerceAtLeast(1))]
                        chipPaint.color = feed
                        chipPaint.alpha = (chipAlphaF * 255).toInt()
                        canvas.drawRoundRect(chipL, chipT, chipR, chipT + chipH, chipRadius, chipRadius, chipPaint)
                        chipPaint.alpha = 255
                        // Left colour bar: 4x13 solid feed, 5 px in.
                        dotPaint.color = feed
                        val barH = 13f * designScale
                        canvas.drawRoundRect(
                            chipL + 5f * designScale,
                            chipT + (chipH - barH) / 2f,
                            chipL + 9f * designScale,
                            chipT + (chipH + barH) / 2f,
                            1.5f * designScale, 1.5f * designScale,
                            dotPaint,
                        )
                        // Text baseline centred in the chip.
                        val textX = chipL + 16f * designScale
                        val baseline = chipT + chipH / 2f + met.chipTextPx / 3f
                        val timeW: Float
                        if (ev.time.isNotEmpty()) {
                            // Time prefix in the feed mix (§5: 78% feed over
                            // onSurface), bold; the title follows on the line.
                            titlePaint.textSize = met.chipTimePx
                            titlePaint.typeface = Typeface.DEFAULT_BOLD
                            titlePaint.color = mix(feed, onSurfaceColor, 0.78f)
                            canvas.drawText(ev.time, textX, baseline, titlePaint)
                            timeW = titlePaint.measureText(ev.time)
                        } else {
                            timeW = 0f
                        }
                        titlePaint.textSize = met.chipTextPx
                        titlePaint.typeface = Typeface.DEFAULT
                        titlePaint.color = onSurfaceColor
                        val titleX = textX + timeW + if (timeW > 0f) 4f * designScale else 0f
                        val avail = chipR - titleX - 4f * designScale
                        // Middle-ellipsize: the distinguishing tail (a time,
                        // an index) survives a tight cell; END-ellipsize
                        // turned every line into the same "Dec event..."
                        // (产品反馈 2026-12-06).
                        val shown = android.text.TextUtils.ellipsize(
                            ev.title, titlePaint, avail.coerceAtLeast(0f),
                            android.text.TextUtils.TruncateAt.MIDDLE,
                        )
                        canvas.drawText(shown, 0, shown.length, titleX, baseline, titlePaint)
                        chipT += chipH + chipGap
                    }
                } else {
                    // A single dot row still marks busy-but-untitled days.
                    val dots = m.dots[day]
                    val total = m.counts[day] ?: events?.size ?: dots?.size ?: 0
                    if (!dots.isNullOrEmpty() && dotColors.isNotEmpty()) {
                        val count = min(dots.size, 3)
                        val spacing = dotRadius * 3.2f
                        val startX = numberCx - (count - 1) * spacing / 2f
                        val dotY = numberCy + textSize * 0.78f
                        for (i in 0 until count) {
                            dotPaint.color = dotColors[dots[i].mod(dotColors.size)]
                            canvas.drawCircle(startX + i * spacing, dotY, dotRadius, dotPaint)
                        }
                        // Three dots look identical on every busy day; the
                        // number tells a two-event day from a twelve-event one.
                        //
                        // Drawn only when the cell can afford it. On a short
                        // cell (the LX04: ~24 px rows) the badge sat on top of
                        // the day number and the dots became an unreadable
                        // smear — three dots already say "busy", and a count
                        // nobody can read is worse than no count.
                        val badgeRoom = met.cellH - (dotY - (numberCy - textSize * 0.5f)) -
                            dotRadius * 2f
                        if (!m.showTitles && total > 3 && badgeRoom > 9f * density) {
                            val badgeSize = (textSize * 0.30f).coerceAtLeast(9f * density)
                            titlePaint.textSize = badgeSize
                            titlePaint.typeface = Typeface.DEFAULT
                            titlePaint.textAlign = Paint.Align.LEFT
                            titlePaint.color = mutedColor
                            canvas.drawText(
                                total.toString(),
                                startX + (count - 1) * spacing + dotRadius * 2.6f,
                                dotY + badgeSize * 0.35f,
                                titlePaint,
                            )
                            titlePaint.textAlign = Paint.Align.LEFT
                            titlePaint.color = baseColor
                        }
                    }
                }
            }
        }
    }

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragged = false
    /** Scroll position at finger-down, for the fixed-height vertical drag. */
    private var scrollStart = 0f
    private var verticalDrag = false

    // ---- 月滑动 glide (反馈 2026-12-06) -------------------------------------
    //
    // A ViewPager-like horizontal swipe: the page follows the finger, and on
    // release it either glides the rest of the way (and the new month slides
    // in from the far side) or rebounds to where it was. Toggleable — off, the
    // grid keeps the old instant flip on fling.

    /** Setting switch (month_swipe_anim); the Compose side keeps it current. */
    var glideEnabled = true

    /** Current horizontal page offset in px; drawn via canvas translate. */
    private var dragX = 0f
    private var horizontalDrag = false
    private var glideAnim: android.animation.ValueAnimator? = null
    /** Low-passed horizontal velocity in px/s, for the release decision. */
    private var velocityX = 0f
    private var lastX = 0f
    private var lastT = 0L

    /**
     * The page travels the full viewport: the side it reveals draws the
     * adjacent month (反馈 2026-12-06, 真正的 viewPager 效果), so there is no
     * blank behind and no rubber-band cap.
     */

    /** Commit thresholds: past a quarter page, or flicked harder than this. */
    private val commitVelocityPxS = 1800f

    private fun animateDrag(to: Float, onEnd: (() -> Unit)? = null) {
        glideAnim?.cancel()
        glideAnim = android.animation.ValueAnimator.ofFloat(dragX, to).apply {
            duration = if (kotlin.math.abs(to - dragX) >= width * 0.6f) 180L else 240L
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener {
                dragX = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.Animator.AnimatorListener {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd?.invoke()
                }
                override fun onAnimationStart(animation: android.animation.Animator) {}
                override fun onAnimationCancel(animation: android.animation.Animator) {}
                override fun onAnimationRepeat(animation: android.animation.Animator) {}
            })
        }.also { it.start() }
    }

    /** Slide the current page out to [dir] (+1 next, -1 prev), flip, glide in. */
    private fun glideCommit(dir: Int) {
        val prevMonth = model?.month
        animateDrag(-dir * width.toFloat()) {
            listener?.onSwipeMonth(dir)
            // dragX stays at the flipped position: when setModel receives the
            // new month (the page the neighbour drawing already showed) it
            // resets dragX, and the two pages tile seamlessly — no pop.
            //
            // If the flip never lands (nav refused, model unchanged) the page
            // would hang offscreen forever; spring it back.
            postDelayed({
                if (!horizontalDrag && model?.month == prevMonth && dragX != 0f) {
                    animateDrag(0f)
                }
            }, 250)
        }
    }

    /**
     * Settle a horizontal drag: commit to the next/prev month or rebound.
     * Shared by pointer-up, pointer-cancel and the second-finger arrival so a
     * multitouch sequence can never leave the drag stuck mid-air (反馈
     * 2026-12-06).
     */
    private fun finishDrag() {
        if (!horizontalDrag) return
        val dir = if (dragX < 0f) 1 else -1
        val farEnough = kotlin.math.abs(dragX) > width * 0.28f
        val flicked = velocityX != 0f &&
            (dragX < 0f) == (velocityX < 0f) &&
            kotlin.math.abs(velocityX) > commitVelocityPxS
        if (farEnough || flicked) {
            glideCommit(dir)
        } else {
            // Rebound: the page glides back to rest.
            animateDrag(0f)
        }
        horizontalDrag = false
    }

    /** Pressed-cell highlight; also the slide-off and cancel handling. */
    private val press = RegionPressTracker(this, this)

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        }
        // The fling detector still sees every event (it changes months), but
        // selection is decided here: a swipe must never pick a random day.
        flingDetector.onTouchEvent(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragged = false
                verticalDrag = false
                scrollStart = scrollY
                lastX = event.x
                lastT = event.eventTime
                velocityX = 0f
                glideAnim?.cancel()
                // Light the cell immediately: on a wall the user's finger is
                // often the only confirmation that the tap registered.
                press.onDown(event)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                // Fixed-height scheme: vertical drag scrolls the rows under
                // the fixed weekday header. Once it wins the gesture it stays
                // won — a scroll must never end by selecting a day.
                if (!verticalDrag && !horizontalDrag && maxScroll() > 0f &&
                    kotlin.math.abs(dy) > touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx)
                ) {
                    verticalDrag = true
                    dragged = true
                    press.onCancel()
                }
                // Glide: a horizontal drag takes the whole page with the
                // finger. Vertical scroll wins the axis race and stays won.
                if (!verticalDrag && !horizontalDrag &&
                    kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy)
                ) {
                    horizontalDrag = true
                    dragged = true
                    press.onCancel()
                }
                val dt = (event.eventTime - lastT).coerceAtLeast(1)
                val inst = (event.x - lastX) / dt * 1000f
                velocityX = velocityX * 0.7f + inst * 0.3f
                lastX = event.x
                lastT = event.eventTime
                when {
                    verticalDrag -> {
                        scrollY = (scrollStart - dy).coerceIn(0f, maxScroll())
                        invalidate()
                    }
                    horizontalDrag -> {
                        // Full follow: the revealed side draws the adjacent
                        // month, so the page can travel the whole viewport.
                        dragX = dx
                        invalidate()
                    }
                    else -> {
                        if (kotlin.math.abs(dx) > touchSlop ||
                            kotlin.math.abs(dy) > touchSlop
                        ) {
                            dragged = true
                        }
                        press.onMove(event)
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                val tapped = press.onUp(event, touchSlop.toFloat())
                // Guard against synthetic/coarse input that delivers no MOVE:
                // a release far from the press is a swipe, not a tap.
                val moved = kotlin.math.abs(event.x - downX) > touchSlop ||
                    kotlin.math.abs(event.y - downY) > touchSlop
                if (tapped && !dragged && !moved) selectAt(event.x, event.y)
                finishDrag()
                verticalDrag = false
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                // 反馈 2026-12-06: a second finger landing mid-swipe settles
                // the drag (commit or rebound) instead of leaving it stuck —
                // the first finger may then lift while the pointer stream
                // continues, and nothing would ever call ACTION_UP on the
                // drag's behalf.
                finishDrag()
            }
            android.view.MotionEvent.ACTION_POINTER_UP -> {
                // The tracked (first) finger lifting while another stays down
                // is a release for the drag; the remaining finger owns nothing.
                if (event.actionIndex == 0) {
                    finishDrag()
                    press.onCancel()
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                press.onCancel()
                if (horizontalDrag) animateDrag(0f)
                horizontalDrag = false
                verticalDrag = false
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        // A press in flight when the view goes away would leave the tracker
        // holding a stale region id.
        press.onCancel()
        super.onDetachedFromWindow()
    }

    private fun selectAt(x: Float, y: Float) {
        val m = model ?: return
        val day = regionAt(x, y) ?: return
        // SIDE_PANEL §5.3 (v1.1): a chip is a finer target than its cell —
        // same selection, plus the panel highlight. Same geometry as the
        // draw pass (chipL/R, chipTop, pitch), so hit and art never drift.
        val met = metrics()
        if (day in 1..m.month.lengthOfMonth() && met != null) {
            val evs = m.events[day]
            if (m.showTitles && !evs.isNullOrEmpty()) {
                val index = m.leadingBlanks + day - 1
                val col = index % COLS
                val row = index / COLS
                // Same scale the draw pass uses: screen width ÷ 1920 × uiScale.
                val dm = realDisplayMetrics(resources)
                val designScale = com.monthbird.app.hub.render.DesignBaseline
                    .designScale(dm.widthPx, dm.heightPx) * m.uiScale
                val cellT = met.gridTop + row * met.cellH
                val chipL = col * met.cellW + 12f * designScale
                val chipR = (col + 1) * met.cellW - 12f * designScale
                val capacity = met.chipCapacity()
                val shown = min(evs.size, capacity)
                var chipT = cellT + met.chipTop
                for (i in 0 until shown) {
                    if (y >= chipT && y < chipT + met.chipH) {
                        val key = evs[i].occKey
                        selectDay(day)
                        if (key.isNotEmpty()) listener?.onChipSelected(day, key)
                        return
                    }
                    chipT += met.chipH + met.chipGap
                }
            }
            selectDay(day)
        } else {
            // A dim leading/trailing numeral is a real date (反馈 2026-12-06):
            // tap it and the grid turns to that month with the day selected.
            val date = if (day < 1) {
                m.month.minusMonths(1).atDay(m.month.minusMonths(1).lengthOfMonth() + day)
            } else {
                m.month.plusMonths(1).atDay(day - m.month.lengthOfMonth())
            }
            listener?.onAdjacentDay(date)
        }
        performClick()
    }

    private fun selectDay(day: Int) {
        listener?.onDaySelected(day)
        a11yHelper.sendEventForVirtualView(day, AccessibilityEvent.TYPE_VIEW_CLICKED)
        a11yHelper.invalidateRoot()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ExploreByTouchHelper needs hover + key events to drive the virtual tree.
    override fun dispatchHoverEvent(event: android.view.MotionEvent): Boolean =
        a11yHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        a11yHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: Rect?,
    ) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        a11yHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }
}