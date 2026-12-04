package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.PerfTrace
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min

/**
 * Traditional-View week grid: the same hot path as [MonthGridView], for the
 * wall's second navigation mode. Seven columns, one onDraw, no Compose text
 * measurement. Measured on the RK3566 reference panel, a Compose
 * `LazyColumn` week view spent ~830 ms per flip purely in item measure/layout;
 * this View draws the same screen in a single pass.
 *
 * A column never scrolls on the wall: it draws the rows that fit and a
 * "+N" hint for the rest. Scrolling a wall panel with a finger is not a use
 * case, and capping keeps the draw cost independent of how many events a
 * feed produces.
 *
 * [setModel] replaces the whole display snapshot; [listener] reports taps
 * and horizontal flings upward.
 */
class WeekGridView(context: Context) : View(context) {

    interface Listener {
        fun onDaySelected(day: LocalDate)
        fun onEventSelected(occurrence: Occurrence)
        fun onSwipe(direction: Int)
    }

    /**
     * One drawable agenda row. Text is already composed by the UI layer.
     *
     * [time] and [title] are carried separately as well as in [label] because
     * a narrow column cannot show both: at 100 px per column, "16:00 送小宇上学"
     * ellipsized to "16:0…", which told the reader nothing at all. The View
     * picks [time] alone when the column is too narrow and [label] when it is
     * not, so a phone-width wall still says *when*, and the title is one tap
     * away in the day agenda.
     */
    data class Row(
        val label: String,
        /** Empty for an all-day event. */
        val time: String = "",
        val title: String = "",
        val feedIndex: Int,
        /** A scheduled checklist; drawn as a square rather than a dot. */
        val task: Boolean = false,
        val occurrence: Occurrence,
    )

    data class Column(
        val date: LocalDate,
        val weekday: String,
        val dayText: String,
        /** Rows handed to the renderer (may be fewer than [total]). */
        val rows: List<Row>,
        /** Real event count for this day, for the "+N" hint. */
        val total: Int,
        /** Pre-formatted overflow hint, e.g. "+188". */
        val more: String?,
    )

    /** Everything the week grid draws, delivered as one immutable snapshot. */
    data class Model(
        val weekStart: LocalDate,
        val columns: List<Column>,
        val selected: LocalDate,
        val today: LocalDate,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var dotColors = intArrayOf()

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val weekdayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f
    }

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                handleTap(e.x, e.y)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (abs(velocityX) > abs(velocityY) * 1.2f) {
                    listener?.onSwipe(if (velocityX < 0) 1 else -1)
                    return true
                }
                return false
            }
        },
    )

    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        dotColors = p.dots.toIntArray()
        textPaint.color = baseColor
        weekdayPaint.color = mutedColor
        dayPaint.color = baseColor
        dividerPaint.color = mutedColor
        dividerPaint.alpha = 60
        invalidate()
    }

    private var pendingRender = false

    fun setModel(model: Model) {
        if (this.model == model) return
        if (this.model?.weekStart != model.weekStart) {
            // Composition of the snapshot is the flip's real start; the first
            // draw after it closes the measurement.
            PerfTrace.start("week-render")
            pendingRender = true
        }
        this.model = model
        invalidate()
    }

    private fun handleTap(x: Float, y: Float) {
        val m = model ?: return
        if (m.columns.size != 7 || width <= 0) return
        val colW = width.toFloat() / 7f
        val index = (x / colW).toInt().coerceIn(0, 6)
        val column = m.columns[index]
        val density = resources.displayMetrics.density * m.uiScale
        val padH = 8f * density
        val padV = 8f * density
        val headerH = 26f * density
        val rowH = 34f * density
        val rowsTop = padV + headerH + 6f * density
        val rowIndex = ((y - rowsTop) / rowH).toInt()
        if (rowIndex in column.rows.indices && y >= rowsTop) {
            listener?.onEventSelected(column.rows[rowIndex].occurrence)
        } else {
            listener?.onDaySelected(column.date)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        }
        if (gestureDetector.onTouchEvent(event)) return true
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        if (m.columns.size != 7 || width <= 0 || height <= 0) return
        if (pendingRender) {
            pendingRender = false
            PerfTrace.end("week-render")
            PerfTrace.mark("week-grid-drawn")
            com.monthbird.app.perf.PerfBaseline.onFrameDrawn()
            com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("mode")
        }

        val density = resources.displayMetrics.density * m.uiScale
        val colW = width.toFloat() / 7f
        val padH = 8f * density
        val padV = 8f * density
        val headerH = 26f * density
        val rowH = (34f * density).coerceAtLeast(30f * density)
        val rowsTop = padV + headerH + 6f * density

        val bodySize = (14f * density * m.fontScale).coerceAtLeast(12f * density)
        val weekdaySize = (10f * density * m.fontScale).coerceAtLeast(9f * density)
        val daySize = (18f * density * m.fontScale).coerceAtLeast(15f * density)
        val dotRadius = (2.6f * density).coerceAtLeast(2f)

        textPaint.textSize = bodySize
        textPaint.color = baseColor
        weekdayPaint.textSize = weekdaySize
        weekdayPaint.color = mutedColor
        dayPaint.textSize = daySize

        // Reserve one row-height when any column overflows, so the "+N" hint
        // does not sit on top of the last visible event.
        val fullFit = fittingRows(height, rowsTop, rowH, density)
        var anyOverflow = false
        for (c in m.columns) {
            if (c.total > fullFit) {
                anyOverflow = true
                break
            }
        }
        val reserved = if (anyOverflow) (rowH * 0.8f) else 0f
        val fit = fittingRows(height, rowsTop, rowH, density, reserved)

        for (i in 0 until 7) {
            val column = m.columns[i]
            val x0 = i * colW
            if (i > 0) {
                canvas.drawLine(x0, padV, x0, height - padV, dividerPaint)
            }
            val left = x0 + padH
            val contentRight = x0 + colW - padH

            // Header: small weekday label, then the day number.
            val headerBaseline = padV + weekdaySize + 2f * density
            weekdayPaint.color = mutedColor
            canvas.drawText(column.weekday, left, headerBaseline, weekdayPaint)
            val weekdayWidth = weekdayPaint.measureText(column.weekday)
            dayPaint.color =
                if (column.date == m.today) accentColor else baseColor
            canvas.drawText(column.dayText, left + weekdayWidth + 6f * density, headerBaseline, dayPaint)

            if (column.date == m.selected) {
                val underlineY = padV + headerH
                selectionPaint.color = accentColor
                canvas.drawRect(
                    left,
                    underlineY - 2f * density,
                    contentRight,
                    underlineY,
                    selectionPaint,
                )
            }

            val rows = column.rows
            val visible = min(rows.size, fit)
            for (r in 0 until visible) {
                val row = rows[r]
                val top = rowsTop + r * rowH
                val centerY = top + rowH / 2f
                dotPaint.color =
                    if (dotColors.isEmpty()) accentColor
                    else dotColors[row.feedIndex.mod(dotColors.size)]
                if (row.task) {
                    // Square = a task, dot = an event; same mark the agenda uses.
                    canvas.drawRect(
                        left, centerY - dotRadius,
                        left + dotRadius * 2f, centerY + dotRadius,
                        dotPaint,
                    )
                } else {
                    canvas.drawCircle(left + dotRadius, centerY, dotRadius, dotPaint)
                }
                val textX = left + dotRadius * 2f + 4f * density
                // Baseline centring for a single line.
                val baseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
                textPaint.color = baseColor
                // A column this narrow fits a clock or a title, not both. Prefer
                // the clock: "16:00" is complete information, "16:0…" is not.
                val room = contentRight - textX
                val text = if (textPaint.measureText(row.label) > room &&
                    row.time.isNotEmpty() && textPaint.measureText(row.time) <= room
                ) {
                    row.time
                } else {
                    row.label
                }
                drawEllipsized(canvas, text, textX, baseline, room)
            }

            if (visible < rows.size || column.total > visible) {
                val label = column.more ?: ("+" + (column.total - visible))
                val baseline = rowsTop + visible * rowH + bodySize
                textPaint.color = mutedColor
                canvas.drawText(label, left, baseline, textPaint)
            }
        }
    }

    private fun fittingRows(
        height: Int,
        rowsTop: Float,
        rowH: Float,
        density: Float,
        reserved: Float = 0f,
    ): Int {
        val bottom = height - 8f * density - reserved
        if (bottom <= rowsTop) return 0
        return ((bottom - rowsTop) / rowH).toInt()
    }

    /**
     * Draw one line, ellipsized at [maxWidth]. Uses breakText/measureText on
     * ranges so the hot path allocates nothing (no substring per row).
     */
    private fun drawEllipsized(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        maxWidth: Float,
    ) {
        if (maxWidth <= 0f) return
        if (textPaint.measureText(text) <= maxWidth) {
            canvas.drawText(text, x, baseline, textPaint)
            return
        }
        val ellipsis = "\u2026"
        val ellipsisWidth = textPaint.measureText(ellipsis)
        val chars = textPaint.breakText(text, true, maxWidth - ellipsisWidth, null)
        if (chars > 0) canvas.drawText(text, 0, chars, x, baseline, textPaint)
        canvas.drawText(
            ellipsis,
            x + textPaint.measureText(text, 0, chars),
            baseline,
            textPaint,
        )
    }
}
