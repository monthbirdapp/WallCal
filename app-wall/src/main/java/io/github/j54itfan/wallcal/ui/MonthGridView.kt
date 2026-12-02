package io.github.monthbirdapp.wallcal.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.time.LocalDate
import java.time.YearMonth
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
class MonthGridView(context: Context) : View(context) {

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
        /** User font-size multiplier, same knob the Compose typography uses. */
        val fontScale: Float = 1.0f,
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
    fun setPalette(p: io.github.monthbirdapp.wallcal.ui.theme.GridPalette) {
        selectedBg = p.selectedBg
        todayBg = p.todayBg
        onBg = p.onFill
        baseColor = p.text
        accentColor = p.accent
        textPaint.color = baseColor
        dotColors = p.dots.toIntArray()
        mutedColor = p.muted
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        this.model = model
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        if (width <= 0 || height <= 0) return
        val daysInMonth = m.month.lengthOfMonth()
        val usedRows = (m.leadingBlanks + daysInMonth + COLS - 1) / COLS
        if (usedRows <= 0) return

        val density = resources.displayMetrics.density
        val cellW = width.toFloat() / COLS
        // Cell height is measured against a fixed six-row grid so jumping
        // from a 5-row to a 6-row month does not resize every glyph. A
        // 5-row month may grow by at most 12% to eat the empty strip.
        val pitch = height.toFloat() / ROWS_TOTAL
        val cellH = min(height.toFloat() / usedRows, pitch * 1.12f)
        // A 5-row month keeps the 6-row pitch (stable glyph sizes) and simply
        // leaves the unused week out; grid stays top-aligned like paper.
        val gridTop = 0f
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
                    val hidden = events.size - shownCount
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
                    val total = events?.size ?: dots?.size ?: 0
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
    }

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragged = false

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        // The fling detector still sees every event (it changes months), but
        // selection is decided here: a swipe must never pick a random day.
        flingDetector.onTouchEvent(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragged = false
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) > touchSlop ||
                    kotlin.math.abs(event.y - downY) > touchSlop
                ) {
                    dragged = true
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                // Guard against synthetic/coarse input that delivers no MOVE:
                // a release far from the press is a swipe, not a tap.
                val moved = kotlin.math.abs(event.x - downX) > touchSlop ||
                    kotlin.math.abs(event.y - downY) > touchSlop
                if (!dragged && !moved) selectAt(event.x, event.y)
            }
        }
        return true
    }

    private fun selectAt(x: Float, y: Float) {
        val m = model ?: return
        val daysInMonth = m.month.lengthOfMonth()
        val cellW = width.toFloat() / COLS
        val cellH = height.toFloat() / ROWS_TOTAL
        val col = (x / cellW).toInt().coerceIn(0, COLS - 1)
        val row = (y / cellH).toInt().coerceIn(0, ROWS_TOTAL - 1)
        val day = row * COLS + col - m.leadingBlanks + 1
        if (day in 1..daysInMonth) {
            listener?.onDaySelected(day)
            performClick()
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}