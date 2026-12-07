package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.floor

/**
 * WEEK_VIEW_DESIGN §5 (v1.0, 周视图合并 2026-12-07): the TIMELINE mode —
 * seven DAY columns over an ADAPTIVE hour axis (§5.3: range = the week's
 * event span padded 1h each side, clamped to 00–24, widened to ≥8h around
 * the median, capped at 18h → 06–24). The axis answers "哪天有空档";
 * compressing the empty ends is the whole point, so the range is data, not
 * a fixed 06–24.
 *
 * A classic View like every hot list (AGENTS #11). One onDraw pass; block
 * text degrades by block height (§5.4) and NEVER shrinks its font; overlaps
 * split into at most 2 lanes (§5.5); the now-line draws only when today is
 * on this week AND inside the axis (§5.6 — it never drags the range back).
 */
class WeekTimelineView(context: Context) : View(context) {

    interface Listener {
        fun onDaySelected(day: LocalDate)
        fun onEventSelected(occurrence: Occurrence)
        fun onSwipe(direction: Int)
    }

    /**
     * One drawable block, geometry precomputed by the wrapper. §5.5 (v1.1):
     * the width comes from the block's own CLUSTER — [laneCount] is that
     * cluster's max parallelism (1 or 2), so a lonely event fills the whole
     * column instead of squatting in a half-width strip.
     */
    data class Block(
        val occurrence: Occurrence,
        /** Fractional hours since midnight. */
        val startH: Float,
        val endH: Float,
        val title: String,
        val timeLabel: String,
        val feedIndex: Int,
        val lane: Int = 0,
        val laneCount: Int = 1,
    )

    /** ⋯N overflow marker at the bottom of lane 2. */
    data class Overflow(
        val dayIndex: Int,
        val endH: Float,
        val count: Int,
        val firstHidden: List<Occurrence>,
    )

    data class AllDayChip(
        val dayIndex: Int,
        val title: String,
        val occurrence: Occurrence,
        val feedIndex: Int,
        /** §5.2 (v1.1): the chip is FIRST-only; the rest ride as "+N". */
        val extraCount: Int = 0,
    )

    data class DayColumn(
        val date: LocalDate,
        val weekday: String,
        val dateText: String,
        val isToday: Boolean,
        val isWeekend: Boolean,
    )

    data class Model(
        val days: List<DayColumn>,
        /** Axis range in fractional hours (§5.3), e.g. 8.0..19.0. */
        val axisStart: Float,
        val axisEnd: Float,
        /** Per day: blocks with cluster-width metadata (§5.5 v1.1). */
        val lanes: List<List<Block>>,
        val overflows: List<Overflow> = emptyList(),
        val allDay: List<AllDayChip> = emptyList(),
        val selected: LocalDate? = null,
        /** Fractional hour of "now" today; null when today is off-week. */
        val nowHour: Float? = null,
        /** 0 comfortable / 1 balanced / 2 performance (§6). */
        val perfTier: Int = 0,
        /** Locale "⋯N 项" template; {n} replaced. */
        val overflowLabel: String = "⋯{n} 项",
        val fontScale: Float = 1f,
        val uiScale: Float = 1f,
        val emptyLabel: String = "暂无日程",
    )

    var listener: Listener? = null

    private var model: Model? = null

    // geometry cache
    private var headerH = 0f
    private var allDayH = 0f
    private var axisColW = 0f
    private var dayW = 0f
    private var axisTop = 0f
    private var pxPerHour = 0f

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var outlineColor = 0x33808080
    private var dividerColor = 0x22808080
    private var surfaceColor = 0xFFFFFFFF.toInt()
    private var bg = 0xFFFFFFFF.toInt()
    private var feedColors = intArrayOf()
    private var chipAlpha = 0.10f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        outlineColor = p.outline
        dividerColor = p.outline
        surfaceColor = p.surface
        bg = p.paper
        feedColors = p.dots.toIntArray()
        chipAlpha = p.chipAlpha
        textPaint.color = baseColor
        invalidate()
    }

    fun setModel(m: Model) {
        if (this.model == m) return
        this.model = m
        computeGeometry()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        computeGeometry()
    }

    private fun designScale(): Float =
        // The timeline shares the row with the 448 panel: its design canvas
        // is 1448 wide (设计复核 A), and DESIGN_BASELINE 4.1 (复检二) makes
        // the view scale WIDTH-ONLY - pxPerHour already absorbs the real
        // height, folding height in here double-counted it (0.755 twice).
        (width / 1448f).coerceAtLeast(0.5f) * (model?.uiScale ?: 1f)

    private fun computeGeometry() {
        val m = model ?: return
        val d = designScale()
        headerH = 72f * d
        allDayH = if (m.allDay.isEmpty()) 0f else 24f * d
        axisColW = 76f * d
        dayW = (width - axisColW) / 7f
        axisTop = headerH + allDayH
        pxPerHour = (height - axisTop) / (m.axisEnd - m.axisStart).coerceAtLeast(0.5f)
    }

    private fun yOf(hour: Float): Float =
        axisTop + (hour - (model?.axisStart ?: 0f)) * pxPerHour

    // ---- touch: day select, block tap, horizontal flip ---------------------
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var moved = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; lastX = event.x; moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) > touchSlop) moved = true
                lastX = event.x
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && kotlin.math.abs(event.y - downY) < touchSlop) {
                    val m = model ?: return true
                    val d = designScale()
                    if (event.y < axisTop) {
                        // date header (or all-day band): pick the day.
                        val col = ((event.x - axisColW) / dayW).toInt()
                        if (col in 0..6) {
                            listener?.onDaySelected(m.days[col].date)
                            performClick()
                        }
                        return true
                    }
                    // block hit: walk the day's blocks, drawn to >=22px.
                    val col = ((event.x - axisColW) / dayW).toInt()
                    if (col !in 0..6) return true
                    val hour = m.axisStart + (event.y - axisTop) / pxPerHour
                    val laneList = m.lanes.getOrNull(col).orEmpty()
                    var best: Block? = null
                    for (b in laneList) {
                        val laneW = dayW / b.laneCount.coerceAtLeast(1)
                        val left = axisColW + col * dayW + b.lane * laneW
                        if (event.x < left || event.x > left + laneW) continue
                        val drawTop = yOf(b.startH) + 2f * d
                        val rawBottom = yOf(b.endH) - 2f * d
                        val minH = 22f * d
                        val drawBottom = if (rawBottom - drawTop < minH) drawTop + minH else rawBottom
                        if (event.y >= drawTop && event.y <= drawBottom) best = b
                    }
                    best?.let {
                        listener?.onEventSelected(it.occurrence)
                        performClick()
                    }
                } else if (moved) {
                    val dx = event.x - downX
                    if (kotlin.math.abs(dx) > width / 6f) {
                        listener?.onSwipe(if (dx < 0) 1 else -1)
                    }
                }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val d = designScale()
        val fs = m.fontScale

        // weekend tint: column bottom surface from the header to the grid end.
        for ((i, day) in m.days.withIndex()) {
            if (!day.isWeekend) continue
            fillPaint.color = surfaceColor
            canvas.drawRect(
                axisColW + i * dayW, headerH, axisColW + (i + 1) * dayW, height.toFloat(), fillPaint,
            )
        }
        // selected day: 7% accent + 2px underline under the date (§5.1).
        m.selected?.let { sel ->
            val i = m.days.indexOfFirst { it.date == sel }
            if (i >= 0) {
                fillPaint.color = accentColor and 0x00FFFFFF or (0x12 shl 24)
                canvas.drawRect(
                    axisColW + i * dayW, headerH, axisColW + (i + 1) * dayW, height.toFloat(), fillPaint,
                )
                fillPaint.color = accentColor
                canvas.drawRect(
                    axisColW + i * dayW, headerH - 2f * d,
                    axisColW + (i + 1) * dayW, headerH, fillPaint,
                )
            }
        }

        // ---- date header (§5.1) ----
        for ((i, day) in m.days.withIndex()) {
            val cx = axisColW + i * dayW + dayW / 2f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 15f * d * fs
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = mutedColor
            canvas.drawText(
                day.weekday, cx, 20f * d, textPaint,
            )
            if (day.isToday) {
                // v1.1: disc Ø38 centred y=46 — bottom 65 stays under the
                // 68 header floor while the weekday line clears the top.
                fillPaint.color = accentColor
                val r = 19f * d
                val cy = 46f * d
                canvas.drawCircle(cx, cy, r, fillPaint)
                textPaint.color = 0xFFFFFFFF.toInt()
                textPaint.textSize = 26f * d * fs
                canvas.drawText(
                    day.dateText, cx,
                    cy + (textPaint.descent() + textPaint.ascent()) / 2, textPaint,
                )
                // 4px top bar across the column.
                fillPaint.color = accentColor
                canvas.drawRect(axisColW + i * dayW, 0f, axisColW + (i + 1) * dayW, 4f * d, fillPaint)
            } else {
                textPaint.color = baseColor
                textPaint.textSize = 26f * d * fs
                canvas.drawText(
                    day.dateText, cx,
                    46f * d + (textPaint.descent() + textPaint.ascent()) / 2,
                    textPaint,
                )
            }
        }
        textPaint.textAlign = Paint.Align.LEFT

        // ---- all-day band (§5.2) ----
        if (allDayH > 0f) {
            for (chip in m.allDay) {
                val feed = feedColors[chip.feedIndex.mod(feedColors.size.coerceAtLeast(1))]
                val left = axisColW + chip.dayIndex * dayW + 6f * d
                val top = headerH + 2f * d
                val cw = dayW - 12f * d
                fillPaint.color = feed
                canvas.drawRoundRect(
                    RectF(left, top, left + cw, top + 20f * d),
                    7f * d, 7f * d,
                    fillPaint.apply { alpha = (255 * chipAlpha).toInt() },
                )
                fillPaint.color = feed
                fillPaint.alpha = 255
                canvas.drawRect(left, top, left + 4f * d, top + 20f * d, fillPaint)
                textPaint.textSize = 13f * d * fs
                textPaint.color = baseColor
                // §5.2 (v1.1): "+N" for the dropped entries, pinned to the
                // chip's right edge (inset 6), onSurfaceVariant tone.
                val suffix = if (chip.extraCount > 0) "+${chip.extraCount}" else ""
                val suffixW = if (suffix.isEmpty()) 0f else textPaint.measureText(suffix)
                var title = chip.title
                val avail = cw - 4f * d - 6f * d - suffixW - (if (suffix.isEmpty()) 0f else 6f * d)
                while (title.isNotEmpty() && textPaint.measureText(title) > avail) {
                    title = title.dropLast(1)
                }
                if (title.length != chip.title.length) title += "…"
                val baseline = top + 10f * d + (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(
                    title, left + 4f * d + 6f * d,
                    baseline, textPaint,
                )
                if (suffix.isNotEmpty()) {
                    textPaint.color = mutedColor
                    canvas.drawText(suffix, left + cw - 6f * d - suffixW, baseline, textPaint)
                }
            }
            // band bottom edge
            linePaint.color = outlineColor
            linePaint.strokeWidth = d
            canvas.drawLine(0f, axisTop, width.toFloat(), axisTop, linePaint)
        }

        // ---- hour lines: even hours only, every 2h (4h on performance) ----
        val step = if (m.perfTier >= 2) 4 else 2
        val firstH = ceil(m.axisStart).toInt()
        var h = if (firstH % step == 0) firstH else firstH + (step - firstH % step)
        textPaint.textAlign = Paint.Align.RIGHT
        while (h <= m.axisEnd.toInt()) {
            val y = yOf(h.toFloat())
            linePaint.color = dividerColor
            linePaint.strokeWidth = d
            canvas.drawLine(axisColW, y, width.toFloat(), y, linePaint)
            textPaint.textSize = 14f * d * fs
            textPaint.color = mutedColor
            canvas.drawText(
                "%02d:00".format(h), 66f * d, y - 4f * d, textPaint,
            )
            h += step
        }
        textPaint.textAlign = Paint.Align.LEFT
        // axis caps 1px outline.
        linePaint.color = outlineColor
        canvas.drawLine(0f, axisTop, width.toFloat(), axisTop, linePaint)
        canvas.drawLine(0f, height - d, width.toFloat(), height - d, linePaint)

        // ---- blocks (§5.4/5.5 v1.1): width = colW / cluster parallelism ----
        for ((col, laneList) in m.lanes.withIndex()) {
            for (b in laneList) {
                val feed = feedColors[b.feedIndex.mod(feedColors.size.coerceAtLeast(1))]
                val colLeft = axisColW + col * dayW
                val laneW = dayW / b.laneCount.coerceAtLeast(1)
                val left = colLeft + b.lane * laneW + 6f * d
                val right = colLeft + (b.lane + 1) * laneW - 2f * d
                val top = yOf(b.startH) + 2f * d
                val rawBottom = yOf(b.endH) - 2f * d
                val minH = 22f * d
                val bottom = if (rawBottom - top < minH) top + minH else rawBottom
                fillPaint.color = feed
                fillPaint.alpha = (255 * chipAlpha).toInt()
                canvas.drawRoundRect(
                    RectF(left, top, right, bottom), 9f * d, 9f * d, fillPaint,
                )
                fillPaint.alpha = 255
                canvas.drawRoundRect(
                    RectF(left, top, left + 4f * d, bottom), 1.5f * d, 1.5f * d, fillPaint,
                )
                val tx = left + 4f * d + 6f * d
                val tw = right - tx - 4f * d
                val blockH = bottom - top
                textPaint.typeface = Typeface.DEFAULT_BOLD
                when {
                    blockH >= 44f * d -> {
                        // two lines: 12/600 time, 15/600 title.
                        textPaint.textSize = 12f * d * fs
                        textPaint.color = feed
                        canvas.drawText(
                            b.timeLabel, tx,
                            top + 4f * d - textPaint.ascent(), textPaint,
                        )
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.textSize = 15f * d * fs
                        textPaint.color = baseColor
                        drawEllipsized(canvas, tx, bottom - 4f * d, tw, b.title, textPaint)
                    }
                    blockH >= 22f * d -> {
                        // single line "09:15 title", time in feed colour.
                        textPaint.textSize = 13f * d * fs
                        val timeW = textPaint.measureText(b.timeLabel)
                        textPaint.color = feed
                        canvas.drawText(
                            b.timeLabel, tx,
                            top + blockH / 2 + (textPaint.descent() + textPaint.ascent()) / 2,
                            textPaint,
                        )
                        textPaint.typeface = Typeface.DEFAULT
                        textPaint.color = baseColor
                        drawEllipsized(
                            canvas, tx + timeW + 4f * d,
                            top + blockH / 2 + (textPaint.descent() + textPaint.ascent()) / 2,
                            tw - timeW - 4f * d, b.title, textPaint,
                        )
                    }
                    else -> {
                        // squeezed to 22: title only.
                        textPaint.typeface = Typeface.DEFAULT
                        textPaint.textSize = 13f * d * fs
                        textPaint.color = baseColor
                        drawEllipsized(
                            canvas, tx,
                            top + blockH / 2 + (textPaint.descent() + textPaint.ascent()) / 2,
                            tw, b.title, textPaint,
                        )
                    }
                }
            }
        }

        // ---- ⋯N overflow (§5.5) ----
        for (o in m.overflows) {
            val colLeft = axisColW + o.dayIndex * dayW
            val laneW = dayW / 2f
            val left = colLeft + laneW + 6f * d
            val bottom = yOf(o.endH) - 2f * d
            val top = bottom - 22f * d
            fillPaint.color = mutedColor
            fillPaint.alpha = (255 * 0.15f).toInt()
            canvas.drawRoundRect(RectF(left, top, colLeft + dayW - 2f * d, bottom), 9f * d, 9f * d, fillPaint)
            fillPaint.alpha = 255
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textSize = 13f * d * m.fontScale
            textPaint.color = baseColor
            val label = m.overflowLabel.replace("{n}", o.count.toString())
            canvas.drawText(
                label, left + 6f * d,
                top + 11f * d + (textPaint.descent() + textPaint.ascent()) / 2, textPaint,
            )
        }

        // ---- now line (§5.6): today's column only, never drags the axis ----
        val nowH = m.nowHour
        if (nowH != null && nowH >= m.axisStart && nowH <= m.axisEnd) {
            val i = m.days.indexOfFirst { it.isToday }
            if (i >= 0) {
                val y = yOf(nowH)
                linePaint.color = accentColor
                linePaint.strokeWidth = 2f * d
                canvas.drawLine(
                    axisColW + i * dayW + 6f * d, y,
                    axisColW + (i + 1) * dayW - 6f * d, y, linePaint,
                )
                fillPaint.color = accentColor
                canvas.drawCircle(axisColW + i * dayW + 6f * d, y, 4f * d, fillPaint)
            }
        }
    }

    private fun drawEllipsized(
        canvas: Canvas,
        left: Float,
        baseline: Float,
        avail: Float,
        text: String,
        paint: Paint,
    ) {
        if (paint.measureText(text) <= avail) {
            canvas.drawText(text, left, baseline, paint)
            return
        }
        val dots = "…"
        val dotsW = paint.measureText(dots)
        var end = text.length
        while (end > 0 && paint.measureText(text, 0, end) + dotsW > avail) end--
        canvas.drawText(text.substring(0, end) + dots, left, baseline, paint)
    }
}

/** §5.3: the adaptive axis range for one week's timed events. */
fun weekAxisRange(events: List<Pair<Float, Float>>): Pair<Float, Float> {
    if (events.isEmpty()) return 8f to 16f
    val lo = floor((events.minOf { it.first } - 1f)).coerceIn(0f, 24f)
    val hi = ceil((events.maxOf { it.second } + 1f)).coerceIn(0f, 24f)
    var start = lo
    var end = hi
    if (end - start > 18f) return 6f to 24f
    if (end - start < 8f) {
        val mid = (events.minOf { it.first } + events.maxOf { it.second }) / 2f
        start = (mid - 4f).coerceIn(0f, 24f - 8f)
        end = start + 8f
    }
    return start to end
}
