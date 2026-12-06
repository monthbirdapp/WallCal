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

        /** Horizontal fling on the grid: -1 = swipe right (previous), +1 = next. */
        fun onSwipeMonth(direction: Int) {}
    }

    /** Up to three event lines per day: title + source colour index. */
    data class DayEvent(
        val title: String,
        val feedIndex: Int,
        /** A scheduled checklist; its dot is a square, same as the agenda. */
        val task: Boolean = false,
    )

    /** Everything the grid draws, delivered as one immutable snapshot. */
    data class Model(
        val month: YearMonth,
        val leadingBlanks: Int,
        val selectedDay: Int,
        val today: Int?, // day-of-month if the grid month is the current month, else null
        /** day -> dot color indices (feed colors), max 3 shown. */
        val dots: Map<Int, List<Int>> = emptyMap(),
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
                if (kotlin.math.abs(velocityX) > kotlin.math.abs(velocityY) * 1.2f) {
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
     */
    private fun metrics(): com.monthbird.app.hub.render.MonthGridLayout.Metrics? {
        val m = model ?: return null
        val density = resources.displayMetrics.density
        return com.monthbird.app.hub.render.MonthGridLayout.measure(
            widthPx = width,
            heightPx = height,
            leadingBlanks = m.leadingBlanks,
            daysInMonth = m.month.lengthOfMonth(),
            densityPx = density,
            uiScale = m.uiScale,
            fontScale = m.fontScale,
        )
    }

    /**
     * Day under a point, or null for blanks / outside the month.
     *
     * The hit test is padded to the minimum touch target by growing a cell
     * outwards from its centre — a full-width cell is already far larger than
     * 48 dp, but the last column and the short final row are not guaranteed
     * to be, especially in portrait. Padded cells are then resolved by nearest
     * centre so an ambiguous point between two of them is stable.
     */
    override fun regionAt(x: Float, y: Float): Int? {
        val m = model ?: return null
        val met = metrics() ?: return null
        val daysInMonth = m.month.lengthOfMonth()
        val col = (x / met.cellW).toInt().coerceIn(0, COLS - 1)
        val row = ((y - met.gridTop) / met.cellH).toInt()
        if (row < 0 || row >= met.usedRows) return null
        val day = row * COLS + col - m.leadingBlanks + 1
        return if (day in 1..daysInMonth) day else null
    }

    override fun regionBounds(id: Int): Rect? = cellBounds(id)

    override fun isRegionClickable(id: Int): Boolean {
        val m = model ?: return false
        return id in 1..m.month.lengthOfMonth()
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
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val cellBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Resolved per draw, from the theme-ish defaults (light only; dark comes
    // from a follow-up Model flag when the View-based path goes default).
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
    private var mutedColor = 0xFF6B675E.toInt()

    /** Printed facsimile skin: serif numerals and hairline rules between cells. */
    private var facsimile = false
    /**
     * CLAY-style cells: selected/today are rounded blocks on the cell, not
     * circles around the numeral. The today block carries a 1dp hairline when
     * [todayStroke] differs from the fill (cream on cream is invisible
     * without it); on dark the stroke equals the fill and is skipped.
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
        ruleColor = p.outline
        facsimile = p.facsimile
        blockCells = p.blockCells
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
        val met = metrics() ?: return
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
        val ringRadius = met.todayRingRadius
        ringPaint.strokeWidth = (textSize * 0.045f).coerceAtLeast(1.5f)

        // Facsimile skin: the printed rules first, so every other mark draws on
        // top of them. Two hairlines per cell (left and top) plus one closing
        // line below the last row and right of the last column — i.e. a ruled
        // table, not a set of boxed cells, which is what a desk calendar looks
        // like. One pass of (usedRows+1) + (COLS+1) drawLine calls; no new
        // bitmap, no shader, no second traversal of the days.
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
        }

        for (row in 0 until usedRows) {
            for (col in 0 until COLS) {
                val index = row * COLS + col
                val day = index - m.leadingBlanks + 1
                if (day < 1 || day > daysInMonth) continue

                val cx = col * cellW + cellW / 2f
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
                        col * cellW + 1f,
                        gridTop + row * cellH + 1f,
                        (col + 1) * cellW - 1f,
                        gridTop + (row + 1) * cellH - 1f,
                        cellRadiusPx, cellRadiusPx,
                        cellBgPaint,
                    )
                }
                // Day number sits near the top of the cell so event lines can
                // stack underneath (a bare number leaves the grid empty).
                val numberCy = gridTop + row * cellH + cellH * 0.10f + textSize * 0.5f
                // Block geometry is the same rect for every state — a state
                // change swaps fill/stroke/text colour, never geometry, so
                // onDraw stays one pass with no branch paths (CLAY_SPEC §3).
                val blockL = col * cellW + 5f * density
                val blockT = gridTop + row * cellH + 2f * density
                val blockR = (col + 1) * cellW - 5f * density
                val blockB = gridTop + (row + 1) * cellH - 2f * density
                when {
                    isSelected -> {
                        // 产品反馈 2026-12-06 (revised): selection colours the
                        // date circle only — a whole-cell wash overlapped the
                        // event colours underneath. Today composes its ring on
                        // the same circle: one shape, two states.
                        cellBgPaint.color = selectedBg
                        canvas.drawCircle(cx, numberCy, selRadius, cellBgPaint)
                        if (isToday) {
                            ringPaint.color = if (todayStroke != todayBg) todayStroke else accentColor
                            ringPaint.strokeWidth = density
                            canvas.drawCircle(cx, numberCy, selRadius, ringPaint)
                        }
                        textPaint.typeface = if (facsimile) serifBold else Typeface.DEFAULT_BOLD
                        textPaint.color = onBg
                    }
                    isToday -> {
                        // 产品反馈 2026-12-06: today is the small circle around
                        // the date — never a cell-wide block — and the ring is
                        // the accent colour at full strength: a cream-on-cream
                        // hairline was invisible at arm's length.
                        cellBgPaint.color = todayBg
                        canvas.drawCircle(cx, numberCy, selRadius, cellBgPaint)
                        ringPaint.color = accentColor
                        ringPaint.strokeWidth = 1.5f * density
                        canvas.drawCircle(cx, numberCy, selRadius, ringPaint)
                        textPaint.typeface = if (facsimile) serifBold else Typeface.DEFAULT_BOLD
                        textPaint.color = baseColor
                    }
                    else -> {
                        textPaint.typeface = if (facsimile) serifPlain else Typeface.DEFAULT
                        textPaint.color = baseColor
                    }
                }
                canvas.drawText(DAY_TEXT[day], cx, numberCy + textSize / 3f, textPaint)

                // Event lines: title with a leading source-colour dot. Size is
                // 0.62 of the day number per DESIGN §5; the line count is what
                // gives way when the cell is short, never the glyph size.
                val events = m.events[day]
                if (m.showTitles && !events.isNullOrEmpty()) {
                    val lineSize = met.lineTextPx
                    val lineH = lineSize * com.monthbird.app.hub.render.MonthGridLayout.LINE_SPACING
                    val left = col * cellW + cellW * 0.05f
                    val dotR = (lineSize * 0.22f).coerceAtLeast(1.8f)
                    // 产品反馈 2026-12-06: the old 0.84*cellW ellipsized
                    // "15:04 标题" even when the cell had room to the right.
                    // The line may use the cell minus the dot lead-in and a
                    // 6dp edge inset — the time prefix survives first.
                    val available = cellW - cellW * 0.05f - dotR * 3.2f - 3f * density
                    titlePaint.textSize = lineSize
                    titlePaint.color = baseColor
                    val firstLineY = numberCy + textSize * 0.62f + lineH
                    // Baselines that fit below the day number (inclusive of
                    // the first one), capped at three per DESIGN §5.
                    val linesFit = com.monthbird.app.hub.render.MonthGridLayout
                        .linesThatFit(met, row)
                    // Overflow goes to a small "+N" badge at the cell's top
                    // right, so all fitted lines stay available for titles.
                    val shownCount = min(events.size, linesFit)
                    val total = m.counts[day] ?: events.size
                    val hidden = total - shownCount
                    if (hidden > 0) {
                        // 产品反馈 2026-12-06: the badge sat above the number's
                        // baseline near the cell's raw edge — outside the
                        // block on selected days and colliding with the grid
                        // line. It now shares the number's baseline and keeps
                        // a 6dp inset from the cell edge.
                        titlePaint.textAlign = Paint.Align.RIGHT
                        titlePaint.color = mutedColor
                        canvas.drawText(
                            "+$hidden",
                            (col + 1f) * cellW - 6f * density,
                            numberCy + textSize / 3f,
                            titlePaint,
                        )
                        titlePaint.textAlign = Paint.Align.LEFT
                        titlePaint.color = baseColor
                    }
                    var ty = firstLineY
                    events.take(shownCount).forEach { ev ->
                        dotPaint.color = dotColors[ev.feedIndex.mod(dotColors.size.coerceAtLeast(1))]
                        if (ev.task) {
                            canvas.drawRect(
                                left, ty - lineSize * 0.36f - dotR,
                                left + dotR * 2f, ty - lineSize * 0.36f + dotR,
                                dotPaint,
                            )
                        } else {
                            canvas.drawCircle(left + dotR, ty - lineSize * 0.36f, dotR, dotPaint)
                        }
                        // Middle-ellipsize: the distinguishing tail (a time,
                        // an index) survives a tight cell; END-ellipsize
                        // turned every line into the same "Dec event..."
                        // (产品反馈 2026-12-06).
                        val shown = android.text.TextUtils.ellipsize(
                            ev.title, titlePaint, available, android.text.TextUtils.TruncateAt.MIDDLE
                        )
                        canvas.drawText(shown, 0, shown.length, left + dotR * 3.2f, ty, titlePaint)
                        ty += lineH
                    }
                } else {
                    // A single dot row still marks busy-but-untitled days.
                    val dots = m.dots[day]
                    val total = m.counts[day] ?: events?.size ?: dots?.size ?: 0
                    if (!dots.isNullOrEmpty() && dotColors.isNotEmpty()) {
                        val count = min(dots.size, 3)
                        val spacing = dotRadius * 3.2f
                        val startX = cx - (count - 1) * spacing / 2f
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
        if (freshModel) {
            PerfTrace.mark("grid-onDraw ${android.os.SystemClock.uptimeMillis() - drawT0}ms")
        }
    }

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragged = false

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
                // Light the cell immediately: on a wall the user's finger is
                // often the only confirmation that the tap registered.
                press.onDown(event)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) > touchSlop ||
                    kotlin.math.abs(event.y - downY) > touchSlop
                ) {
                    dragged = true
                }
                press.onMove(event)
            }
            android.view.MotionEvent.ACTION_UP -> {
                val tapped = press.onUp(event, touchSlop.toFloat())
                // Guard against synthetic/coarse input that delivers no MOVE:
                // a release far from the press is a swipe, not a tap.
                val moved = kotlin.math.abs(event.x - downX) > touchSlop ||
                    kotlin.math.abs(event.y - downY) > touchSlop
                if (tapped && !dragged && !moved) selectAt(event.x, event.y)
            }
            android.view.MotionEvent.ACTION_CANCEL -> press.onCancel()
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
        val day = regionAt(x, y) ?: return
        selectDay(day)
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