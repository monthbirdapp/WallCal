package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.min

/**
 * Agenda list for one day, drawn by a traditional View.
 *
 * Compose text is the single most expensive thing on the wall's low-end
 * reference panel: one agenda row measured ~35 ms in a debug build, so an
 * eleven-row day cost ~400 ms per composition — paid on every mode switch and
 * every detail open. The same rows are a few hundred microseconds of
 * `Paint` work here, and the wall never scrolls an agenda anyway: it draws
 * what fits and reports "+N".
 *
 * [setModel] replaces the snapshot; [listener] reports row taps.
 */
class AgendaListView(context: Context) : View(context) {

    interface Listener {
        fun onEventClick(occurrence: Occurrence)
    }

    data class Row(
        val label: String,
        val feedIndex: Int,
        val reminder: Boolean,
        val occurrence: Occurrence,
    )

    data class Model(
        /** Rows handed to the renderer; may be fewer than [total]. */
        val rows: List<Row>,
        val total: Int,
        /** Pre-formatted overflow hint, e.g. "+224". */
        val more: String?,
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
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                handleTap(e.y)
                return true
            }
        },
    )

    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        dotColors = p.dots.toIntArray()
        textPaint.color = baseColor
        ringPaint.color = accentColor
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        this.model = model
        invalidate()
    }

    private fun metrics(): Triple<Float, Float, Int>? {
        val m = model ?: return null
        if (width <= 0 || height <= 0) return null
        val density = resources.displayMetrics.density * m.uiScale
        val textSize = (14f * density * m.fontScale).coerceAtLeast(12f * density)
        val rowH = (44f * density).coerceAtLeast(36f * density)
        val fit = (height / rowH).toInt().coerceAtLeast(1)
        return Triple(textSize, rowH, fit)
    }

    private fun handleTap(y: Float) {
        val m = model ?: return
        val (_, rowH, _) = metrics() ?: return
        val index = (y / rowH).toInt()
        if (index in m.rows.indices) listener?.onEventClick(m.rows[index].occurrence)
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
        val (textSize, rowH, fit) = metrics() ?: return
        val density = resources.displayMetrics.density * m.uiScale
        textPaint.textSize = textSize
        textPaint.color = baseColor

        val dotRadius = (2.6f * density).coerceAtLeast(2f)
        val left = 4f * density
        val right = width - 4f * density
        // Reserve the last slot for the overflow hint when needed.
        val needsMore = m.total > fit || m.rows.size > fit
        val visible = min(m.rows.size, if (needsMore) fit - 1 else fit).coerceAtLeast(0)

        for (i in 0 until visible) {
            val row = m.rows[i]
            val centerY = i * rowH + rowH / 2f
            val baseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
            dotPaint.color =
                if (dotColors.isEmpty()) accentColor
                else dotColors[row.feedIndex.mod(dotColors.size)]
            canvas.drawCircle(left + dotRadius, centerY, dotRadius, dotPaint)

            val textX = left + dotRadius * 2f + 6f * density
            var textRight = right
            if (row.reminder) {
                // A small accent ring is the classic-View stand-in for the bell:
                // visible at a glance, no icon font, no extra layout pass.
                val ringR = textSize * 0.28f
                ringPaint.strokeWidth = (1.4f * density).coerceAtLeast(1f)
                canvas.drawCircle(right - ringR, centerY, ringR, ringPaint)
                textRight = right - ringR * 3f
            }
            drawEllipsized(canvas, row.label, textX, baseline, textRight - textX)
        }

        if (needsMore) {
            val hidden = (m.total - visible).coerceAtLeast(0)
            val label = m.more ?: "+$hidden"
            textPaint.color = mutedColor
            canvas.drawText(label, left, visible * rowH + textSize + 4f * density, textPaint)
        }
    }

    /** Draw one line, ellipsized at [maxWidth] without allocating substrings. */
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
        val chars = textPaint.breakText(text, true, maxWidth - textPaint.measureText(ellipsis), null)
        if (chars > 0) canvas.drawText(text, 0, chars, x, baseline, textPaint)
        canvas.drawText(ellipsis, x + textPaint.measureText(text, 0, chars), baseline, textPaint)
    }
}
