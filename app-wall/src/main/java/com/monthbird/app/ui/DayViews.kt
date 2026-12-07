package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.designPx
import com.monthbird.app.ui.theme.gridPaletteOf
import com.monthbird.app.ui.theme.LocalAppPalette
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * DAY_VIEW_DESIGN v1.0 (2026-12-07): ONE day on ONE timeline, full width.
 * No second mode — for a single day "sorting IS position", a list mode would
 * restate the same data (§1). The complexity goes into each block instead:
 * title 21 always, three text tiers by block height, up to 3 overlap lanes.
 *
 * A classic View like every hot list (AGENTS #11): one onDraw pass, Paint
 * text, no Compose measure on this path. The right panel (§4) is NOT part of
 * this view — it is a permanent 448 companion column, a layout constraint
 * rather than a toggle (§2.1), so it lives in [DayPanel].
 */
class DayTimelineView(context: Context) : View(context) {

    interface Listener {
        fun onEventSelected(occurrence: Occurrence)
        fun onSwipe(direction: Int)
    }

    /** One drawable block; lane width comes from the cluster's parallelism. */
    data class Block(
        val occurrence: Occurrence,
        /** Fractional hours since midnight. */
        val startH: Float,
        val endH: Float,
        val title: String,
        /** "08:30 – 09:15" — the day view's wider blocks show ranges. */
        val timeRange: String,
        val timeLabel: String,
        val place: String,
        val durationLabel: String,
        val feedIndex: Int,
        val lane: Int = 0,
        val laneCount: Int = 1,
    )

    /** ⋯N overflow marker at the bottom of the last lane. */
    data class Overflow(
        val endH: Float,
        val count: Int,
    )

    /** §3.7 all-day chip: laid out horizontally from the axis edge. */
    data class AllDayChip(
        val title: String,
        val untilSuffix: String?,
        val occurrence: Occurrence,
        val feedIndex: Int,
    )

    data class Model(
        val date: LocalDate,
        val weekday: String,
        val axisStart: Float,
        val axisEnd: Float,
        val blocks: List<Block>,
        val overflows: List<Overflow> = emptyList(),
        val allDay: List<AllDayChip> = emptyList(),
        val isToday: Boolean = false,
        /** Fractional hour of "now"; non-null only when date == today. */
        val nowHour: Float? = null,
        val nowLabel: String = "",
        /** 0 comfortable / 1 balanced / 2 performance (§6). */
        val perfTier: Int = 0,
        val overflowLabel: String = "⋯{n} 项",
        val emptyLabel: String = "暂无日程",
        val fontScale: Float = 1f,
        val uiScale: Float = 1f,
    )

    var listener: Listener? = null

    private var model: Model? = null

    private var allDayH = 0f
    private var axisColW = 0f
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
        // DESIGN_BASELINE 4.1 (复检二): width-only. height/908 gave 0.90 on
        // a panel whose viewport is 816 - the axis already stretches.
        (width / 1448f).coerceAtLeast(0.5f) * (model?.uiScale ?: 1f)

    private fun computeGeometry() {
        val m = model ?: return
        val d = designScale()
        allDayH = if (m.allDay.isEmpty()) 0f else 24f * d
        axisColW = 76f * d
        axisTop = allDayH
        pxPerHour = (height - axisTop) / (m.axisEnd - m.axisStart).coerceAtLeast(0.5f)
    }

    private fun yOf(hour: Float): Float =
        axisTop + (hour - (model?.axisStart ?: 0f)) * pxPerHour

    /** ARGB mix: fraction [f] of [a]'s channels over [b], alpha kept from [a]. */
    private fun mix(a: Int, b: Int, f: Float): Int {
        val af = (a ushr 24 and 0xFF) / 255f
        val outA = (af * 255).toInt() shl 24
        fun ch(shift: Int): Int {
            val ca = a ushr shift and 0xFF
            val cb = b ushr shift and 0xFF
            return (ca * f + cb * (1 - f)).toInt().coerceIn(0, 255) shl shift
        }
        return outA or ch(16) or ch(8) or ch(0)
    }

    // ---- touch: block/chip tap, horizontal flip ----------------------------
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) > touchSlop) moved = true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && kotlin.math.abs(event.y - downY) < touchSlop) {
                    val m = model ?: return true
                    val d = designScale()
                    if (event.y < axisTop) {
                        // all-day band: chips sit left-to-right from x=76.
                        var x = axisColW
                        for (chip in m.allDay) {
                            val w = chipWidth(chip, m, d)
                            if (event.x >= x && event.x <= x + w) {
                                listener?.onEventSelected(chip.occurrence)
                                performClick()
                                return true
                            }
                            x += w + 8f * d
                        }
                        return true
                    }
                    var best: Block? = null
                    for (b in m.blocks) {
                        val laneW = (width - axisColW) / b.laneCount.coerceAtLeast(1)
                        val left = axisColW + b.lane * laneW
                        if (event.x < left || event.x > left + laneW) continue
                        val top = yOf(b.startH) + 3f * d
                        val rawBottom = yOf(b.endH) - 3f * d
                        val minH = 24f * d
                        val bottom = if (rawBottom - top < minH) top + minH else rawBottom
                        if (event.y >= top && event.y <= bottom) best = b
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

    private fun chipWidth(chip: AllDayChip, m: Model, d: Float): Float {
        textPaint.textSize = 13f * d * m.fontScale
        var w = textPaint.measureText(chip.title) + 20f * d
        if (chip.untilSuffix != null) w += textPaint.measureText(chip.untilSuffix)
        return w.coerceAtMost(width - axisColW - 8f * d)
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val d = designScale()
        val fs = m.fontScale
        val regionRight = width.toFloat()

        // selected-day wash: nothing here — the strip B carries the date and
        // the whole view IS the selection.

        // ---- all-day band (§3.7) ----
        if (allDayH > 0f) {
            var x = axisColW
            for (chip in m.allDay) {
                val feed = feedColors[chip.feedIndex.mod(feedColors.size.coerceAtLeast(1))]
                val w = chipWidth(chip, m, d)
                fillPaint.color = feed
                fillPaint.alpha = (255 * 0.12f).toInt()
                canvas.drawRoundRect(
                    RectF(x, 2f * d, x + w, 22f * d), 7f * d, 7f * d, fillPaint,
                )
                fillPaint.alpha = 255
                canvas.drawRect(x, 2f * d, x + 5f * d, 22f * d, fillPaint)
                textPaint.textSize = 13f * d * fs
                textPaint.typeface = Typeface.DEFAULT
                var title = chip.title
                val avail = w - 5f * d - 12f * d -
                    (if (chip.untilSuffix != null) textPaint.measureText(chip.untilSuffix) else 0f)
                while (title.isNotEmpty() && textPaint.measureText(title) > avail) {
                    title = title.dropLast(1)
                }
                if (title.length != chip.title.length) title += "…"
                val baseline = 12f * d + (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(title, x + 5f * d + 6f * d, baseline, textPaint)
                if (chip.untilSuffix != null) {
                    textPaint.color = mutedColor
                    canvas.drawText(chip.untilSuffix, x + w - 6f * d - textPaint.measureText(chip.untilSuffix), baseline, textPaint)
                    textPaint.color = baseColor
                }
                x += w + 8f * d
            }
            linePaint.color = outlineColor
            linePaint.strokeWidth = d
            canvas.drawLine(0f, axisTop, regionRight, axisTop, linePaint)
        }

        // ---- hour lines (§3.3): every 1h (2h on performance). The TOP
        // gridline's label is omitted — it hugs the all-day band and the cap
        // line already says "starts here".
        val step = if (m.perfTier >= 2) 2 else 1
        val firstH = ceil(m.axisStart).toInt()
        var h = firstH
        textPaint.textAlign = Paint.Align.RIGHT
        var firstLabel = true
        while (h <= m.axisEnd.toInt()) {
            val y = yOf(h.toFloat())
            if (h > m.axisStart) {
                linePaint.color = dividerColor
                linePaint.strokeWidth = d
                canvas.drawLine(axisColW, y, regionRight, y, linePaint)
            }
            if (firstLabel) {
                firstLabel = false
            } else {
                textPaint.textSize = 14f * d * fs
                textPaint.typeface = Typeface.DEFAULT
                textPaint.color = mutedColor
                canvas.drawText("%02d:00".format(h), 66f * d, y - 4f * d, textPaint)
            }
            h += step
        }
        textPaint.textAlign = Paint.Align.LEFT
        // axis caps 1px outline.
        linePaint.color = outlineColor
        linePaint.strokeWidth = d
        canvas.drawLine(0f, axisTop, regionRight, axisTop, linePaint)
        canvas.drawLine(0f, height - d, regionRight, height - d, linePaint)

        // ---- blocks (§3.4) ----
        val contentW = width - axisColW
        for (b in m.blocks) {
            val feed = feedColors[b.feedIndex.mod(feedColors.size.coerceAtLeast(1))]
            val laneW = contentW / b.laneCount.coerceAtLeast(1)
            val left = axisColW + b.lane * laneW + 8f * d
            val right = axisColW + (b.lane + 1) * laneW - 8f * d
            val top = yOf(b.startH) + 3f * d
            val rawBottom = yOf(b.endH) - 3f * d
            val minH = 24f * d
            val bottom = if (rawBottom - top < minH) top + minH else rawBottom
            fillPaint.color = feed
            fillPaint.alpha = (255 * chipAlpha).toInt()
            canvas.drawRoundRect(RectF(left, top, right, bottom), 12f * d, 12f * d, fillPaint)
            fillPaint.alpha = 255
            if (m.perfTier < 2) {
                // §3.4: the bigger the block, the quieter the stroke — 25%
                // feed over bg, not the month chip's 55%.
                linePaint.color = mix(feed and 0x00FFFFFF or 0xFF000000.toInt(), bg, 0.25f)
                linePaint.strokeWidth = d
                canvas.drawRoundRect(RectF(left, top, right, bottom), 12f * d, 12f * d, linePaint)
            }
            canvas.drawRoundRect(RectF(left, top, left + 5f * d, bottom), 1.5f * d, 1.5f * d, fillPaint)
            val tx = left + 5f * d + 16f * d
            val blockH = bottom - top
            val timeMix = mix(feed, baseColor, 0.78f)
            // right-end次要信息 (§3.4, ≥64 only, ≤30% width).
            val tail = if (blockH >= 64f * d) {
                b.place.ifEmpty { b.durationLabel }
            } else ""
            textPaint.typeface = Typeface.DEFAULT
            when {
                blockH >= 64f * d -> {
                    // three lines stacked from the top: time range 13 /
                    // title 21 / place·who 13; the right-end tail rides the
                    // title's baseline. Baselines are computed EXPLICITLY —
                    // mixing ascent maths put the title on top of the time.
                    textPaint.textSize = 13f * d * fs
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    textPaint.color = timeMix
                    val timeBase = top + 5f * d - textPaint.ascent()
                    canvas.drawText(b.timeRange, tx, timeBase, textPaint)
                    val titleBase = timeBase + 21f * d * fs + 3f * d
                    textPaint.textSize = 21f * d * fs
                    textPaint.color = baseColor
                    var title = b.title
                    val titleAvail = (right - tx - 4f * d) * 0.7f
                    while (title.isNotEmpty() && textPaint.measureText(title) > titleAvail) {
                        title = title.dropLast(1)
                    }
                    if (title.length != b.title.length) title += "…"
                    canvas.drawText(title, tx, titleBase, textPaint)
                    textPaint.typeface = Typeface.DEFAULT
                    textPaint.textSize = 13f * d * fs
                    textPaint.color = mutedColor
                    if (b.place.isNotEmpty()) {
                        canvas.drawText(b.place, tx, bottom - 7f * d, textPaint)
                    }
                    if (tail.isNotEmpty()) {
                        canvas.drawText(
                            tail, right - 12f * d - textPaint.measureText(tail),
                            titleBase, textPaint,
                        )
                    }
                }
                blockH >= 44f * d -> {
                    // two lines: time range + title 21.
                    textPaint.textSize = 13f * d * fs
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    textPaint.color = timeMix
                    canvas.drawText(
                        b.timeRange, tx,
                        top + 5f * d - textPaint.ascent(), textPaint,
                    )
                    textPaint.textSize = 21f * d * fs
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    textPaint.color = baseColor
                    drawEllipsized(
                        canvas, tx, bottom - 5f * d, (right - tx - 4f * d) * 0.8f,
                        b.title, textPaint,
                    )
                }
                else -> {
                    // single line "08:30 采购周补", 17/500. Title NEVER shrinks.
                    textPaint.typeface = Typeface.DEFAULT
                    textPaint.textSize = 17f * d * fs
                    val timeW = textPaint.measureText(b.timeLabel)
                    textPaint.color = timeMix
                    canvas.drawText(
                        b.timeLabel, tx,
                        top + blockH / 2 + (textPaint.descent() + textPaint.ascent()) / 2,
                        textPaint,
                    )
                    textPaint.color = baseColor
                    drawEllipsized(
                        canvas, tx + timeW + 10f * d,
                        top + blockH / 2 + (textPaint.descent() + textPaint.ascent()) / 2,
                        right - tx - timeW - 14f * d, b.title, textPaint,
                    )
                }
            }
        }

        // ---- ⋯N overflow (§3.5): bottom of the LAST lane ----
        for (o in m.overflows) {
            val laneW = contentW / 3f
            val left = axisColW + 2 * laneW + 8f * d
            val bottom = yOf(o.endH) - 3f * d
            val top = bottom - 24f * d
            fillPaint.color = mutedColor
            fillPaint.alpha = (255 * 0.15f).toInt()
            canvas.drawRoundRect(RectF(left, top, width - 8f * d, bottom), 12f * d, 12f * d, fillPaint)
            fillPaint.alpha = 255
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textSize = 13f * d * fs
            textPaint.color = baseColor
            val label = m.overflowLabel.replace("{n}", o.count.toString())
            canvas.drawText(
                label, left + 10f * d,
                top + 12f * d + (textPaint.descent() + textPaint.ascent()) / 2, textPaint,
            )
        }

        // ---- now line (§3.6): today only, with left label + Ø10 dot ----
        // v1.1 复检二 boundary: now in [23:00,24:00] neither pulls the axis
        // nor draws - the axis cap line IS the end; same rule as WEEK §5.6.
        val nowH = m.nowHour
        if (nowH != null && nowH >= m.axisStart && nowH <= m.axisEnd) {
            val y = yOf(nowH)
            linePaint.color = accentColor
            linePaint.strokeWidth = 2f * d
            canvas.drawLine(axisColW, y, regionRight, y, linePaint)
            fillPaint.color = accentColor
            canvas.drawCircle(axisColW, y, 5f * d, fillPaint)
            if (m.perfTier < 2 && m.nowLabel.isNotEmpty()) {
                textPaint.textAlign = Paint.Align.RIGHT
                textPaint.typeface = Typeface.DEFAULT_BOLD
                textPaint.textSize = 13f * d * fs
                textPaint.color = accentColor
                canvas.drawText(m.nowLabel, 66f * d, y - 6f * d, textPaint)
                textPaint.textAlign = Paint.Align.LEFT
            }
        }
        if (m.blocks.isEmpty() && m.allDay.isEmpty()) {
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textSize = 15f * d * fs
            textPaint.color = mutedColor
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(m.emptyLabel, width / 2f, height / 2f, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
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

/**
 * §3.1/§3.2: the day axis — base formula like the week's, tighter bounds
 * (min span 6h around the median, cap 07–23), and the one rule the week
 * must NOT have: when the day is today the range unions in [now, now+1) —
 * "现在线是日视图的坐标系原点".
 */
fun dayAxisRange(
    events: List<Pair<Float, Float>>,
    nowHour: Float? = null,
): Pair<Float, Float> {
    val all = if (nowHour != null) {
        events + (floor(nowHour) to floor(nowHour) + 1f)
    } else events
    // DATE_PICKER 复核顺带: an empty day still gets the DAY_VIEW active
    // window [07:00,23:00] — the old 08-14 default read as "the day ends at
    // two in the afternoon" and left the now-line (00:25) far outside.
    if (all.isEmpty()) return 7f to 23f
    val lo = floor(all.minOf { it.first } - 1f).coerceIn(0f, 24f)
    val hi = ceil(all.maxOf { it.second } + 1f).coerceIn(0f, 24f)
    var start = lo
    var end = hi
    if (end - start > 16f) return 7f to 23f
    if (end - start < 6f) {
        val mid = (all.minOf { it.first } + all.maxOf { it.second }) / 2f
        start = (mid - 3f).coerceIn(0f, 24f - 6f)
        end = start + 6f
    }
    return start to end
}

/** §3/§4: the DAY page snapshot + wrappers. */
@Composable
fun DayTimelinePage(
    date: LocalDate,
    occurrences: List<Occurrence>,
    today: LocalDate,
    onOpenEvent: (Occurrence) -> Unit,
    onSwipe: (Int) -> Unit,
    perfTier: Int,
    prefs: com.monthbird.app.data.DisplayPrefs,
    modifier: Modifier = Modifier,
) {
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    // DATE_PICKER 复核必修3: the day view says TODAY, not "this week" —
    // the right panel's 今天没有安排 and a "本周" strip on the same screen
    // read as two different calendars.
    val emptyLabel = stringResource(R.string.day_empty_timed)
    val overflowLabel = stringResource(R.string.week_overflow)

    val snapshot = remember(date, occurrences, today, perfTier, fontScale, uiScale, emptyLabel, overflowLabel) {
        val zone = prefs.zone
        fun minutesOf(o: Occurrence, end: Boolean): Float {
            val instant = if (end) o.endInstant ?: o.startInstant else o.startInstant
                ?: return if (end) 24f else 0f
            val t = LocalDateTime.ofInstant(instant, zone)
            return t.hour + t.minute / 60f
        }
        val inDay = occurrences.filter { it.day == date }
        val timed = inDay.filter { !it.allDay && it.startInstant != null }
        val isToday = date == today
        val nowHour = if (isToday) {
            val t = java.time.LocalTime.now(zone)
            t.hour + t.minute / 60f
        } else null
        val (axisStart, axisEnd) = dayAxisRange(
            timed.map { minutesOf(it, false) to minutesOf(it, true) },
            nowHour,
        )

        fun blockOf(o: Occurrence, s: Float, e: Float, lane: Int, laneCount: Int): DayTimelineView.Block {
            val st = LocalDateTime.ofInstant(o.startInstant, zone)
            val en = LocalDateTime.ofInstant(o.endInstant ?: o.startInstant, zone)
            val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            return DayTimelineView.Block(
                occurrence = o,
                startH = s, endH = e,
                title = o.title,
                timeRange = "${st.format(fmt)} – ${en.format(fmt)}",
                timeLabel = st.format(fmt),
                place = o.location.orEmpty(),
                durationLabel = durationLabelOf(o),
                feedIndex = o.feedIndex,
                lane = lane, laneCount = laneCount,
            )
        }

        // §3.5: clusters like the week, but three lanes — 1372 width pays
        // for them (457 still fits a 21 title). ≥4 in a cluster: the rest
        // becomes ⋯N at the last lane's bottom.
        val maxLanes = if (perfTier >= 2) 2 else 3
        val blocks = mutableListOf<DayTimelineView.Block>()
        val hidden = mutableListOf<Occurrence>()
        var hiddenEnd = 0f
        val dayEvents = timed.sortedBy { minutesOf(it, false) }
        var cluster = mutableListOf<Occurrence>()
        var clusterEnd = Float.NEGATIVE_INFINITY
        val clusters = mutableListOf<List<Occurrence>>()
        for (o in dayEvents) {
            val s = minutesOf(o, false)
            val e = minutesOf(o, true).coerceAtLeast(s + 0.25f)
            if (cluster.isNotEmpty() && s >= clusterEnd) {
                clusters += cluster
                cluster = mutableListOf()
                clusterEnd = Float.NEGATIVE_INFINITY
            }
            cluster += o
            clusterEnd = clusterEnd.coerceAtLeast(e)
        }
        if (cluster.isNotEmpty()) clusters += cluster
        for (c in clusters) {
            if (c.size == 1) {
                val o = c[0]
                blocks += blockOf(
                    o, minutesOf(o, false),
                    minutesOf(o, true).coerceAtLeast(minutesOf(o, false) + 0.25f), 0, 1,
                )
                continue
            }
            // 3.5 (v1.1): laneCount is the cluster's ACTUAL parallelism -
            // first-fit greedy on intervals uses exactly max-active lanes -
            // capped at maxLanes. Handing every cluster the cap 3 carved two
            // events into thirds with a permanently dead lane (design review
            // B, 2026-12-07): the cap is a capability, not a size.
            val laneEnd = FloatArray(maxLanes) { Float.NEGATIVE_INFINITY }
            val clusterLanes = mutableListOf<Pair<Int, Pair<Occurrence, Pair<Float, Float>>>>()
            var usedLanes = 0
            for (o in c) {
                val s = minutesOf(o, false)
                val e = minutesOf(o, true).coerceAtLeast(s + 0.25f)
                val lane = (0 until maxLanes).firstOrNull { laneEnd[it] <= s }
                if (lane != null) {
                    laneEnd[lane] = e
                    usedLanes = maxOf(usedLanes, lane + 1)
                    clusterLanes += lane to (o to (s to e))
                } else {
                    hidden += o
                    hiddenEnd = hiddenEnd.coerceAtLeast(e)
                }
            }
            for ((lane, payload) in clusterLanes) {
                val (o, span) = payload
                blocks += blockOf(o, span.first, span.second, lane, usedLanes)
            }
        }
        val overflow = if (hidden.isEmpty()) null else DayTimelineView.Overflow(
            endH = hiddenEnd, count = hidden.size,
        )

        // §3.7 all-day band: chips left-to-right, overflow → +N, the LAST
        // chip is the one replaced (§3.7). Suffix multi-day spans.
        val allDayOccs = inDay.filter { it.allDay || it.startInstant == null }
        val maxChips = 4
        val allDay = allDayOccs.take(maxChips).map { o ->
            val until = o.endInstant?.let {
                val end = LocalDateTime.ofInstant(it, zone).toLocalDate()
                if (end.isAfter(o.day)) "·至 ${end.monthValue}/${end.dayOfMonth}" else null
            }
            DayTimelineView.AllDayChip(
                title = o.title,
                untilSuffix = until,
                occurrence = o,
                feedIndex = o.feedIndex,
            )
        } + (if (allDayOccs.size > maxChips) {
            listOf(
                DayTimelineView.AllDayChip(
                    title = "+${allDayOccs.size - maxChips}",
                    untilSuffix = null,
                    occurrence = allDayOccs.last(),
                    feedIndex = allDayOccs.last().feedIndex,
                )
            )
        } else emptyList())

        val nowLabel = nowHour?.let {
            val t = java.time.LocalTime.now(prefs.zone)
            "%02d:%02d".format(t.hour, t.minute)
        }.orEmpty()

        DayTimelineView.Model(
            date = date,
            weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
            axisStart = axisStart,
            axisEnd = axisEnd,
            blocks = blocks,
            overflows = listOfNotNull(overflow),
            allDay = allDay,
            isToday = isToday,
            nowHour = nowHour,
            nowLabel = nowLabel,
            perfTier = perfTier,
            overflowLabel = overflowLabel,
            emptyLabel = emptyLabel,
            fontScale = fontScale,
            uiScale = uiScale,
        )
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> DayTimelineView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : DayTimelineView.Listener {
                override fun onEventSelected(occurrence: Occurrence) = onOpenEvent(occurrence)
                override fun onSwipe(direction: Int) = onSwipe(direction)
            }
            view.setModel(snapshot)
        },
    )
}

private fun durationLabelOf(o: Occurrence): String {
    val start = o.startInstant ?: return ""
    val end = o.endInstant ?: return ""
    val minutes = java.time.Duration.between(start, end).toMinutes()
    return if (minutes in 1..600) "$minutes 分钟" else ""
}

/** §2 条带 B for the day page: ‹ 12月7日 · 周一 › + [今天]. No mode toggle —
 * the day HAS one reading (§1). */
@Composable
fun DaySwitcherBar(
    date: LocalDate,
    selectedIsToday: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    /** DATE_PICKER §5: the title opens the jump panel. */
    onTitleTap: (() -> Unit)? = null,
) {
    val scale = com.monthbird.app.ui.theme.uiScreenWidthDp() / 1920f
    val d = { v: Float -> (v * scale).dp }
    val hit = { v: Float -> maxOf(v * scale, 48f).dp }
    // v1.1 review E: SHORT weekday - FULL reads near 400 wide at 44 and
    // German/Russian FULL names run 30% longer again.
    val weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
    val title = stringResource(R.string.day_weekday_fmt, "${date.monthValue}月${date.dayOfMonth}日", weekday)
    Row(
        Modifier.fillMaxWidth().height(d(92f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(hit(56f)).clickable(onClick = onPrev),
            contentAlignment = Alignment.Center,
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
                Box(Modifier.size(d(42f)), contentAlignment = Alignment.Center) {
                    Text(
                        "‹", fontSize = d(24f).value.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.width(d(10f)))
        TitleTap(onTitleTap) {
            Text(
                title,
                fontSize = (44 * scale).sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
        // v1.1 review E: the trailing arrow pairs with the leading one -
        // swipe-to-flip is invisible, a lone left arrow whispers "backwards
        // only".
        Spacer(Modifier.width(d(6f)))
        Box(
            Modifier.size(hit(48f)).clickable(onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "›", fontSize = d(24f).value.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.weight(1f))
        val ghost = selectedIsToday
        Surface(
            onClick = onToday,
            enabled = !ghost,
            shape = RoundedCornerShape(50),
            color = if (ghost) Color.Transparent else MaterialTheme.colorScheme.primary,
            contentColor = if (ghost) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onPrimary,
            border = if (ghost) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier.size(width = d(112f), height = d(46f)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.today),
                    fontSize = (20 * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(d(24f)))
    }
}

/**
 * §4: the permanent right panel — 今天的时间 / 今天的重要日 / 明天. Not a
 * toggle (§2.1): a collapsed day timeline would stretch event rows across
 * 1820 px and turn 30-minute blocks into unreadable thin lines.
 */
@Composable
fun DayPanel(
    date: LocalDate,
    occurrences: List<Occurrence>,
    today: LocalDate,
    onOpenEvent: (Occurrence) -> Unit,
    onPickDay: (LocalDate) -> Unit,
    prefs: com.monthbird.app.data.DisplayPrefs,
    modifier: Modifier = Modifier,
) {
    val fs = LocalFontScale.current
    /** design-px type scale (token home), not raw sp literals. */
    val ts13 = designPx(13f * fs).value.sp
    val ts15 = designPx(15f * fs).value.sp
    val ts17 = designPx(17f * fs).value.sp
    val dayOccs = occurrences.filter { it.day == date }
    val timed = dayOccs.filter { !it.allDay && it.startInstant != null }
        .sortedBy { LocalDateTime.ofInstant(it.startInstant, prefs.zone) }
    val allDay = dayOccs.filter { it.allDay || it.startInstant == null }
    val tomorrow = date.plusDays(1)
    val tomorrowOccs = occurrences.filter { it.day == tomorrow }
        .sortedBy { o -> LocalDateTime.ofInstant(o.startInstant ?: java.time.Instant.EPOCH, prefs.zone) }
    val zone = prefs.zone
    fun minutesOf(o: Occurrence, end: Boolean): Float {
        val instant = if (end) o.endInstant ?: o.startInstant else o.startInstant
            ?: return if (end) 24f else 0f
        val t = LocalDateTime.ofInstant(instant, zone)
        return t.hour + t.minute / 60f
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Spacing.controlSmallRadius),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxSize()) {
            // ---- 今天的时间 (§4.1) ----
            val zone = prefs.zone
            if (timed.isEmpty() && allDay.isEmpty()) {
                CardHead(stringResource(R.string.day_panel_time))
                Text(
                    stringResource(R.string.day_empty),
                    fontSize = ts15,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            } else {
                CardHead(stringResource(R.string.day_panel_time))
                val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                fun hm(o: Occurrence) = LocalDateTime.ofInstant(o.startInstant, zone).format(fmt)
                val rows = buildList {
                    if (timed.isNotEmpty()) {
                        // 4.1 (v1.1): the LAST item reads its END time -
                        // "09:15 采购周补" next to a gap starting 10:15 reads
                        // as if the day ended at 09:15.
                        add(stringResource(R.string.day_first) to "${hm(timed.first())}  ${timed.first().title}")
                        val endInstant = timed.last().endInstant
                        val endText = if (endInstant != null) {
                            " · " + stringResource(
                                R.string.day_until,
                                LocalDateTime.ofInstant(endInstant, zone).format(fmt),
                            )
                        } else ""
                        add(
                            stringResource(R.string.day_last) to
                                "${timed.last().title}$endText"
                        )
                        // §8.1 (研发倾向, 待设计追认): the gap is computed
                        // INSIDE [first start, last end] — the night before
                        // the first event is not a "gap", an 18h answer
                        // reads as a bug.
                        // 4.1 (v1.1): the gap lives in the ACTIVE WINDOW
                        // [07:00, 23:00] - nights do not count, but the run
                        // before the first event and after the last one DO
                        // ("排满" means the whole day has no room; two
                        // back-to-back mornings left 12h of afternoon that
                        // the first-cut algorithm called "almost full").
                        val winStart = 7f
                        val winEnd = 23f
                        var bestStart = Float.NaN
                        var bestEnd = Float.NaN
                        var best = 0f
                        fun consider(a: Float, b: Float) {
                            val span = b - a
                            if (span > best) {
                                best = span
                                bestStart = a
                                bestEnd = b
                            }
                        }
                        if (timed.isEmpty()) {
                            consider(winStart, winEnd)
                        } else {
                            consider(winStart, minutesOf(timed.first(), false).coerceAtLeast(winStart))
                            for (i in 0 until timed.size - 1) {
                                consider(
                                    minutesOf(timed[i], true),
                                    minutesOf(timed[i + 1], false),
                                )
                            }
                            consider(minutesOf(timed.last(), true).coerceAtMost(winEnd), winEnd)
                        }
                        val value = if (best < 0.5f || bestStart.isNaN()) {
                            stringResource(R.string.day_gap_full)
                        } else {
                            fun hmF(v: Float): String {
                                val h = floor(v).toInt()
                                val m = ((v - h) * 60).toInt()
                                return "%02d:%02d".format(h, m)
                            }
                            val totalMin = (best * 60).toInt()
                            val h = totalMin / 60
                            val m = totalMin % 60
                            val spanText = when {
                                m == 0 -> stringResource(R.string.day_hours, h)
                                h == 0 -> "$m 分钟"
                                else -> "$h 小时 $m 分钟"
                            }
                            "${hmF(bestStart)} – ${hmF(bestEnd)} · $spanText"
                        }
                        add(stringResource(R.string.day_gap) to value)
                    } else {
                        add(stringResource(R.string.day_first) to allDay.first().title)
                    }
                }
                rows.forEach { (label, value) ->
                    Row(
                        Modifier.fillMaxWidth().height(com.monthbird.app.ui.theme.designPx(56f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(24.dp))
                        Text(
                            label,
                            fontSize = ts13,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(96.dp),
                        )
                        Text(
                            value,
                            fontSize = ts17,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }

            // ---- 今天的重要日 (§4.2) ----
            // §15.3 important days = birthday/anniversary/countdown kinds.
            val importantOccs = dayOccs.filter {
                it.localKind in com.monthbird.app.ui.MonthModelBuilder.IMPORTANT_KINDS
            }.take(3)
            if (importantOccs.isNotEmpty()) {
                CardHead(stringResource(R.string.day_panel_important))
                importantOccs.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth()
                            .height(com.monthbird.app.ui.theme.designPx(48f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(24.dp))
                        Box(
                            Modifier.size(com.monthbird.app.ui.theme.designPx(6f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(6.dp).background(
                                    MaterialTheme.colorScheme.primary, CircleShape,
                                )
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            o.title,
                            fontSize = ts17,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            // 倒数日到期当天是"第 1 天"——"还有 0 天"读起来
                            // 像已错过; 生日/纪念日当天即"今天".
                            if (o.localKind == "countdown") {
                                stringResource(R.string.day_mark_first_day)
                            } else {
                                stringResource(R.string.day_mark_today)
                            },
                            fontSize = ts13,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(24.dp))
                    }
                }
            }

            // ---- 明天 (§4.3) ----
            CardHead(
                stringResource(
                    R.string.day_panel_tomorrow,
                    "${tomorrow.monthValue}月${tomorrow.dayOfMonth}日",
                ),
            )
            if (tomorrowOccs.isEmpty()) {
                Text(
                    stringResource(R.string.day_tomorrow_none),
                    fontSize = ts15,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            } else {
                val shown = tomorrowOccs.take(4)
                shown.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth()
                            .height(com.monthbird.app.ui.theme.designPx(44f))
                            .clickable { onPickDay(tomorrow) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(24.dp))
                        val feed = gridPaletteOf(LocalAppPalette.current)
                            .dots[o.feedIndex.mod(3)]
                        Text(
                            if (o.startInstant != null) {
                                java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                                    .format(LocalDateTime.ofInstant(o.startInstant, zone))
                            } else {
                                stringResource(R.string.agenda_all_day)
                            },
                            fontSize = ts13,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(feed),
                            modifier = Modifier.width(72.dp),
                        )
                        Text(
                            o.title,
                            fontSize = ts15,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (tomorrowOccs.size > 4) {
                    Text(
                        stringResource(R.string.day_tomorrow_more, tomorrowOccs.size - 4),
                        fontSize = ts13,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (tomorrowOccs.isNotEmpty()) {
                Text(
                    stringResource(R.string.day_tomorrow_count, tomorrowOccs.size),
                    fontSize = ts13,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun CardHead(title: String) {
    val fs = LocalFontScale.current
    Text(
        title,
        fontSize = designPx(13f * fs).value.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
    )
}
