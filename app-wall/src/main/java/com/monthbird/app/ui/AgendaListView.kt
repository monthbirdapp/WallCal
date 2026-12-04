package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.max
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
class AgendaListView(context: Context) : View(context), RegionSource {

    interface Listener {
        fun onEventClick(occurrence: Occurrence)
    }

    data class Row(
        val label: String,
        val feedIndex: Int,
        val reminder: Boolean,
        /**
         * A scheduled checklist rather than an event.
         *
         * Drawn as a filled square instead of a round dot. Shape, not colour: a
         * task and an event can share a member's colour, and on a 320 dp panel a
         * second palette would be indistinguishable. A square reads at any size
         * and needs no legend for "this is a thing to do, not a thing to attend".
         */
        val task: Boolean = false,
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

    private val touchSlop =
        android.view.ViewConfiguration.get(context).scaledTouchSlop

    private val cellBgPaint = Paint()
    /**
     * Pressed-row wash. A low-alpha accent reads as "held" on both skins and
     * needs no ripple — the low-end tier disables ripples outright.
     */
    private var pressBg = 0x1A3E5A4B
    private var dotColors = intArrayOf()
    /** Facsimile skin: printed rows use a serif, like the grid numerals. */
    private var facsimile = false
    private var serifRegular: android.graphics.Typeface = android.graphics.Typeface.DEFAULT

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }


    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        dotColors = p.dots.toIntArray()
        facsimile = p.facsimile
        serifRegular = android.graphics.Typeface.create(
            android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL,
        )
        textPaint.typeface = if (facsimile) serifRegular else android.graphics.Typeface.DEFAULT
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
        // The floor is applied *after* the font multiplier: a 0.85× setting
        // used to produce a 37 dp row, below the touch target. Enlarging text
        // must not shrink the finger area.
        val minRowH = com.monthbird.app.ui.theme.Touch.minTargetPx(
            resources.displayMetrics.density, m.uiScale,
        )
        // Row height: the comfortable 44 dp, floored by the touch target —
        // *unless* that floor would leave no row at all.
        //
        // A short panel gives this list ~190 px. At 240 dpi the 48 dp floor is
        // 144 px, so `height / rowH` was 1, `needsMore` was true, and the
        // "one row is reserved for +N" rule left zero rows: the wall drew a
        // header and "+3" with the three events invisible. A list that refuses
        // to draw anything is worse than a slightly tight row, so the floor
        // yields to "at least two rows fit" when the slot is too short for it.
        val floorRowH = (44f * density).coerceAtLeast(minRowH)
        val fitsTwo = height / 2f
        val rowH = if (floorRowH * 2f > height) maxOf(fitsTwo, 32f * density) else floorRowH
        val fit = (height / rowH).toInt().coerceAtLeast(1)
        return Triple(textSize, rowH, fit)
    }

    // ---- region geometry (touch + press highlight) --------------------------

    private fun visibleRows(): Int {
        val m = model ?: return 0
        val (_, rowH, fit) = metrics() ?: return 0
        val needsMore = m.total > fit || m.rows.size > fit
        return min(m.rows.size, if (needsMore) fit - 1 else fit).coerceAtLeast(0)
    }

    override fun regionAt(x: Float, y: Float): Int? {
        val (_, rowH, _) = metrics() ?: return null
        val index = (y / rowH).toInt()
        return if (index in 0 until visibleRows()) index else null
    }

    override fun regionBounds(id: Int): Rect? {
        val (_, rowH, _) = metrics() ?: return null
        return Rect(0, (id * rowH).toInt(), width, ((id + 1) * rowH).toInt())
    }

    override fun isRegionClickable(id: Int): Boolean = id in 0 until visibleRows()

    private val press = RegionPressTracker(this, this)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
            if (press.onDown(event)) {
                // A row is a target: swallow the down so the scroll detector
                // does not also try to interpret it, but keep feeding MOVE so
                // slide-off clears the highlight.
                return true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> press.onMove(event)
            MotionEvent.ACTION_UP -> {
                if (press.onUp(event, touchSlop.toFloat())) {
                    visibleRowAt(event.y)?.let { listener?.onEventClick(it.occurrence) }
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> press.onCancel()
        }
        return true
    }

    private fun visibleRowAt(y: Float): Row? {
        val index = regionAt(0f, y) ?: return null
        return model?.rows?.getOrNull(index)
    }

    override fun onDetachedFromWindow() {
        press.onCancel()
        super.onDetachedFromWindow()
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

        // An empty day is a normal state, not a failed render — but a blank band
        // looks like one. Say so, with the same phrase the wall's Compose list
        // uses, so the remote frame is not the one place a blank day is
        // ambiguous.
        if (m.rows.isEmpty()) {
            textPaint.color = mutedColor
            val baseline = rowH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(
                resources.getString(com.monthbird.app.R.string.no_events),
                left + dotRadius * 2f + 6f * density,
                baseline,
                textPaint,
            )
            return
        }

        for (i in 0 until visible) {
            val row = m.rows[i]
            val centerY = i * rowH + rowH / 2f
            // Pressed-row wash: same rectangle the tracker invalidates, so a
            // slide-off only repaints this band rather than the whole list.
            if (press.isPressed(i)) {
                cellBgPaint.color = pressBg
                canvas.drawRect(0f, i * rowH, width.toFloat(), (i + 1) * rowH, cellBgPaint)
            }
            val baseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
            dotPaint.color =
                if (dotColors.isEmpty()) accentColor
                else dotColors[row.feedIndex.mod(dotColors.size)]
            if (row.task) {
                // Square for a task, dot for an event — see Row.task.
                canvas.drawRect(
                    left, centerY - dotRadius,
                    left + dotRadius * 2f, centerY + dotRadius,
                    dotPaint,
                )
            } else {
                canvas.drawCircle(left + dotRadius, centerY, dotRadius, dotPaint)
            }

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
