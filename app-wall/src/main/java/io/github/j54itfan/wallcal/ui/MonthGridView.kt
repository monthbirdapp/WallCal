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

    /** Everything the grid draws, delivered as one immutable snapshot. */
    data class Model(
        val month: YearMonth,
        val leadingBlanks: Int,
        val selectedDay: Int,
        val today: Int?, // day-of-month if the grid month is the current month, else null
        /** day -> dot color indices (feed colors), max 3 shown. */
        val dots: Map<Int, List<Int>>,
        /** User font-size multiplier, same knob the Compose typography uses. */
        val fontScale: Float = 1.0f,
    )

    companion object {
        private const val COLS = 7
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
        invalidate()
    }

    fun setModel(model: Model) {
        this.model = model
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val daysInMonth = m.month.lengthOfMonth()
        val rows = (m.leadingBlanks + daysInMonth + COLS - 1) / COLS
        if (rows <= 0 || height <= 0) return

        val cellW = width.toFloat() / COLS
        val cellH = height.toFloat() / rows
        val textSize = min(cellH * 0.19f, cellW * 0.24f).coerceAtLeast(26f) * m.fontScale
        textPaint.textSize = textSize
        val dotRadius = (textSize * 0.075f).coerceAtLeast(2.4f)
        val selRadius = textSize * 0.95f
        val ringRadius = textSize * 0.88f
        ringPaint.strokeWidth = (textSize * 0.045f).coerceAtLeast(1.5f)

        for (row in 0 until rows) {
            for (col in 0 until COLS) {
                val index = row * COLS + col
                val day = index - m.leadingBlanks + 1
                if (day < 1 || day > daysInMonth) continue

                val cx = col * cellW + cellW / 2f
                val cy = row * cellH + cellH / 2f

                val isSelected = day == m.selectedDay
                val isToday = day == m.today
                // Selected: solid soft circle. Today: accent ring only. No
                // full-cell blocks — keeps the sheet calm and editorial.
                when {
                    isSelected -> {
                        cellBgPaint.color = selectedBg
                        canvas.drawCircle(cx, cy, selRadius, cellBgPaint)
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.color = onBg
                    }
                    isToday -> {
                        ringPaint.color = accentColor
                        canvas.drawCircle(cx, cy, ringRadius, ringPaint)
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.color = accentColor
                    }
                    else -> {
                        textPaint.typeface = Typeface.DEFAULT
                        textPaint.color = baseColor
                    }
                }
                canvas.drawText(day.toString(), cx, cy + textSize / 3f, textPaint)

                val dots = m.dots[day]
                if (!dots.isNullOrEmpty() && dotColors.isNotEmpty()) {
                    val count = min(dots.size, 3)
                    val spacing = dotRadius * 3.2f
                    val startX = cx - (count - 1) * spacing / 2f
                    val dotY = cy + textSize * 0.78f
                    for (i in 0 until count) {
                        dotPaint.color = dotColors[dots[i].mod(dotColors.size)]
                        canvas.drawCircle(startX + i * spacing, dotY, dotRadius, dotPaint)
                    }
                }
            }
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        flingDetector.onTouchEvent(event)
        if (event.action != android.view.MotionEvent.ACTION_UP) return true
        val m = model ?: return true
        val daysInMonth = m.month.lengthOfMonth()
        val rows = (m.leadingBlanks + daysInMonth + COLS - 1) / COLS
        val cellW = width.toFloat() / COLS
        val cellH = height.toFloat() / rows
        val col = (event.x / cellW).toInt().coerceIn(0, COLS - 1)
        val row = (event.y / cellH).toInt().coerceIn(0, rows - 1)
        val day = row * COLS + col - m.leadingBlanks + 1
        if (day in 1..daysInMonth) listener?.onDaySelected(day)
        performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}