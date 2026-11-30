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
    }

    /** Everything the grid draws, delivered as one immutable snapshot. */
    data class Model(
        val month: YearMonth,
        val leadingBlanks: Int,
        val selectedDay: Int,
        val today: Int?, // day-of-month if the grid month is the current month, else null
        /** day -> dot color indices (feed colors), max 3 shown. */
        val dots: Map<Int, List<Int>>,
    )

    companion object {
        private const val COLS = 7
        private val FEED_COLORS = intArrayOf(
            0xFF9A5B2B.toInt(), 0xFF2B6C9A.toInt(), 0xFF4C9A2B.toInt(),
            0xFF8A2B9A.toInt(), 0xFF9A2B45.toInt(), 0xFF2B9A8A.toInt(),
        )
    }

    var listener: Listener? = null

    private var model: Model? = null

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFF1C1B1F.toInt()
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cellBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cellRect = RectF()

    // Resolved per draw, from the theme-ish defaults (light only; dark comes
    // from a follow-up Model flag when the View-based path goes default).
    private var selectedBg = 0xFFE8DEFF.toInt()
    private var todayBg = 0xFFE7F2EC.toInt()
    private var onBg = 0xFF1C1B1F.toInt()
    private var baseColor = 0xFF1C1B1F.toInt()

    /** Dark-theme variant of the fixed palette; set before setModel. */
    fun setDarkTheme(dark: Boolean) {
        if (dark) {
            selectedBg = 0xFF4F378B.toInt()
            todayBg = 0xFF3A4A42.toInt()
            onBg = 0xFFE6E0E9.toInt()
            baseColor = 0xFFE6E0E9.toInt()
        } else {
            selectedBg = 0xFFE8DEFF.toInt()
            todayBg = 0xFFE7F2EC.toInt()
            onBg = 0xFF1C1B1F.toInt()
            baseColor = 0xFF1C1B1F.toInt()
        }
        textPaint.color = baseColor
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
        val textSize = min(cellH * 0.22f, cellW * 0.28f).coerceAtLeast(28f)
        textPaint.textSize = textSize
        val dotRadius = textSize * 0.10f
        val corner = textSize * 0.6f

        for (row in 0 until rows) {
            for (col in 0 until COLS) {
                val index = row * COLS + col
                val day = index - m.leadingBlanks + 1
                if (day < 1 || day > daysInMonth) continue

                val cx = col * cellW + cellW / 2f
                val cy = row * cellH + cellH / 2f

                val isSelected = day == m.selectedDay
                val isToday = day == m.today
                if (isSelected || isToday) {
                    cellBgPaint.color = if (isSelected) selectedBg else todayBg
                    cellRect.set(
                        col * cellW + 2f, row * cellH + 2f,
                        (col + 1) * cellW - 2f, (row + 1) * cellH - 2f,
                    )
                    canvas.drawRoundRect(cellRect, corner, corner, cellBgPaint)
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                } else {
                    textPaint.typeface = Typeface.DEFAULT
                }
                textPaint.color = if (isSelected || isToday) onBg else baseColor
                canvas.drawText(day.toString(), cx, cy + textSize / 3f, textPaint)

                val dots = m.dots[day]
                if (!dots.isNullOrEmpty()) {
                    val count = min(dots.size, 3)
                    val spacing = dotRadius * 3f
                    val startX = cx - (count - 1) * spacing / 2f
                    val dotY = cy + textSize / 2f + dotRadius * 2.2f
                    for (i in 0 until count) {
                        dotPaint.color = FEED_COLORS[dots[i].mod(FEED_COLORS.size)]
                        canvas.drawCircle(startX + i * spacing, dotY, dotRadius, dotPaint)
                    }
                }
            }
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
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