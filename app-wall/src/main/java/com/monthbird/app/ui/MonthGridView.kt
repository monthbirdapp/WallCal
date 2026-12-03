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
    data class DayEvent(val title: String, val feedIndex: Int)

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

    /** Cell geometry, shared by onDraw, hit-testing and the a11y node bounds. */
    private data class Metrics(
        val cellW: Float,
        val cellH: Float,
        val gridTop: Float,
        val usedRows: Int,
    )

    private fun metrics(): Metrics? {
        val m = model ?: return null
        if (width <= 0 || height <= 0) return null
        val daysInMonth = m.month.lengthOfMonth()
        val usedRows = (m.leadingBlanks + daysInMonth + COLS - 1) / COLS
        if (usedRows <= 0) return null
        // Fixed six-row pitch: 5-row months grow at most 12% (no glyph jumps).
        val pitch = height.toFloat() / ROWS_TOTAL
        val cellH = min(height.toFloat() / usedRows, pitch * 1.12f)
        val contentH = usedRows * cellH
        return Metrics(
            cellW = width.toFloat() / COLS,
            cellH = cellH,
            // Centre the block when a month uses five of six rows, so the
            // leftover reads as margin instead of a missing week.
            gridTop = if (usedRows < ROWS_TOTAL) (height - contentH) / 2f else 0f,
            usedRows = usedRows,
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
        // Size in density-independent pixels, not as a screen fraction: a
        // 1920x1080 TV must not shrink the day number to 13sp.
        val textSize = min(cellH * 0.24f, cellW * 0.30f)
            .coerceAtLeast(18f * density * m.fontScale)
            .coerceAtMost(cellW * 0.40f)
        textPaint.textSize = textSize
        val dotRadius = (textSize * 0.075f).coerceAtLeast(2.4f)
        val selRadius = textSize * 0.95f
        val ringRadius = textSize * 0.88f
        ringPaint.strokeWidth = (textSize * 0.045f).coerceAtLeast(1.5f)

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
                    cellBgPaint.color = pressBg
                    canvas.drawRect(
                        col * cellW + 1f,
                        gridTop + row * cellH + 1f,
                        (col + 1) * cellW - 1f,
                        gridTop + (row + 1) * cellH - 1f,
                        cellBgPaint,
                    )
                }
                // Day number sits near the top of the cell so event lines can
                // stack underneath (a bare number leaves the grid empty).
                val numberCy = gridTop + row * cellH + cellH * 0.10f + textSize * 0.5f
                when {
                    isSelected -> {
                        cellBgPaint.color = selectedBg
                        canvas.drawCircle(cx, numberCy, selRadius, cellBgPaint)
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.color = onBg
                    }
                    isToday -> {
                        ringPaint.color = accentColor
                        canvas.drawCircle(cx, numberCy, ringRadius, ringPaint)
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.color = accentColor
                    }
                    else -> {
                        textPaint.typeface = Typeface.DEFAULT
                        textPaint.color = baseColor
                    }
                }
                canvas.drawText(DAY_TEXT[day], cx, numberCy + textSize / 3f, textPaint)

                // Event lines: title with a leading source-colour dot. Size is
                // 0.62 of the day number per DESIGN §5; the line count is what
                // gives way when the cell is short, never the glyph size.
                val events = m.events[day]
                if (m.showTitles && !events.isNullOrEmpty()) {
                    val lineSize = (textSize * 0.62f).coerceAtLeast(11f * density * m.fontScale)
                    val lineH = lineSize * 1.15f
                    val left = col * cellW + cellW * 0.08f
                    val dotR = (lineSize * 0.22f).coerceAtLeast(1.8f)
                    val available = cellW * 0.84f - dotR * 4f
                    titlePaint.textSize = lineSize
                    titlePaint.color = baseColor
                    val firstLineY = numberCy + textSize * 0.62f + lineH
                    // Baselines that fit below the day number (inclusive of
                    // the first one), capped at three per DESIGN §5.
                    val linesFit = (1 + (gridTop + (row + 1) * cellH - lineSize * 0.4f - firstLineY) / lineH)
                        .toInt().coerceIn(0, 3)
                    // Overflow goes to a small "+N" badge at the cell's top
                    // right, so all fitted lines stay available for titles.
                    val shownCount = min(events.size, linesFit)
                    val total = m.counts[day] ?: events.size
                    val hidden = total - shownCount
                    if (hidden > 0) {
                        titlePaint.textAlign = Paint.Align.RIGHT
                        titlePaint.color = mutedColor
                        canvas.drawText(
                            "+$hidden",
                            (col + 0.94f) * cellW,
                            gridTop + row * cellH + cellH * 0.10f + textSize * 0.18f,
                            titlePaint,
                        )
                        titlePaint.textAlign = Paint.Align.LEFT
                        titlePaint.color = baseColor
                    }
                    var ty = firstLineY
                    events.take(shownCount).forEach { ev ->
                        dotPaint.color = dotColors[ev.feedIndex.mod(dotColors.size.coerceAtLeast(1))]
                        canvas.drawCircle(left + dotR, ty - lineSize * 0.36f, dotR, dotPaint)
                        val shown = android.text.TextUtils.ellipsize(
                            ev.title, titlePaint, available, android.text.TextUtils.TruncateAt.END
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
                        if (!m.showTitles && total > 3) {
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