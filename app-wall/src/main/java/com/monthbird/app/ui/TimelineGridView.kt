package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Scroller
import com.monthbird.app.PerfTrace
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Week timeline: one group per day, one narrow column per member inside it,
 * events placed by their clock time. Overlaps are packed into lanes, all-day
 * events sit in a fixed band, and the time axis scrolls vertically and zooms
 * in quantised steps.
 *
 * This is a classic View for the same reason as the month/week grids: Compose
 * text measurement on the low-end reference panel costs ~5–35 ms per node, and
 * a week with several members is hundreds of nodes. Layout (day/member
 * grouping, lane packing) happens in [setModel]; [onDraw] only maps the
 * prepared arrays to pixels and culls to the visible time window.
 */
class TimelineGridView(context: Context) : View(context) {

    interface Listener {
        fun onEventSelected(occurrence: Occurrence)
        fun onDaySelected(day: LocalDate)
    }

    /** One member column inside a day group. */
    data class Member(val colorIndex: Int, val label: String, val color: Int)

    /** One event, already classified as timed or all-day. */
    data class Event(
        val dayIndex: Int,
        val memberIndex: Int,
        val startMin: Int,
        val endMin: Int,
        val allDay: Boolean,
        val title: String,
        /** Wall-clock start, formatted with the display prefs. */
        val timeLabel: String,
        val occurrence: Occurrence,
    )

    data class Model(
        val weekStart: LocalDate,
        val days: List<LocalDate>,
        val members: List<Member>,
        val events: List<Event>,
        /** Short weekday names, one per day, in the display language. */
        val dayLabels: List<String>,
        val today: LocalDate,
        val emptyText: String = "",
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null
    private var pendingRender = false

    /** Timed events with lane assignment; rebuilt in [setModel]. */
    private var timed: Array<Slot> = emptyArray()

    /** All-day events; lane is the stack row (0..1). */
    private var allDay: Array<Slot> = emptyArray()

    private class Slot(
        val dayIndex: Int,
        val memberIndex: Int,
        val startMin: Int,
        val endMin: Int,
        var lane: Int,
        var lanes: Int,
        var aggregate: Boolean = false,
        var overflowCount: Int = 0,
        val title: String,
        val timeLabel: String,
        val occurrence: Occurrence,
    )

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var dotColors = intArrayOf()

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hourPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Dashed outline for a task's slot; see [drawEvents]. */
    private val taskStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val taskDash = android.graphics.DashPathEffect(floatArrayOf(4f, 3f), 0f)
    private val hourLabels = Array(24) { "%02d:00".format(it) }

    // Scroll / zoom state in content pixels.
    private var scrollX = 0f
    private var scrollY = 0f
    private var zoomIndex = 2
    /** Pinch progress relative to the current zoom bucket. */
    private var zoomFactor = 1f
    private var anchorSet = false

    /** True once the user has moved the view; stops content changes re-anchoring. */
    private var scrolledSinceAnchor = false

    /** True once the user has pinched; stops the first-show auto-fit. */
    private var userZoomed = false

    private val scroller = Scroller(context)

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                adjustZoom(detector.scaleFactor, detector.focusY)
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                handleTap(e.x, e.y)
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                scrollByPx(distanceX, distanceY)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (velocityX.isNaN() || velocityY.isNaN()) return false
                scroller.fling(
                    scrollX.toInt(), scrollY.toInt(),
                    -velocityX.toInt(), -velocityY.toInt(),
                    0, maxScrollX().toInt(), 0, maxScrollY().toInt(),
                )
                postInvalidateOnAnimation()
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
        hourPaint.color = mutedColor
        linePaint.color = p.muted
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        val weekChanged = this.model?.weekStart != model.weekStart
        this.model = model
        buildSlots(model)
        if (weekChanged) {
            scrollX = 0f
            anchorSet = false
        }
        clampScroll()
        // Re-anchor whenever the week's *content* changes and the user has not
        // scrolled since. The View is created before events arrive, so the first
        // anchor was computed on an empty model (no first event, so "an hour
        // before now") and was never revisited: opening the wall at 21:10 left
        // the week pinned to the evening with the whole morning above the fold.
        if (height > 0 && (!anchorSet || !scrolledSinceAnchor)) anchorScroll()
        pendingRender = true
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX = scroller.currX.toFloat().coerceIn(0f, maxScrollX())
            scrollY = scroller.currY.toFloat().coerceIn(0f, maxScrollY())
            postInvalidateOnAnimation()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clampScroll()
        if (!anchorSet) anchorScroll()
    }

    // ---- layout preparation ------------------------------------------------

    private fun buildSlots(m: Model) {
        val timedSlots = ArrayList<Slot>(m.events.size)
        val allSlots = ArrayList<Slot>(m.events.size / 8 + 4)
        for (e in m.events) {
            val slot = Slot(
                dayIndex = e.dayIndex,
                memberIndex = e.memberIndex,
                startMin = e.startMin,
                endMin = e.endMin,
                lane = 0,
                lanes = 1,
                title = e.title,
                timeLabel = e.timeLabel,
                occurrence = e.occurrence,
            )
            if (e.allDay) allSlots.add(slot) else timedSlots.add(slot)
        }

        // Greedy lane packing inside each (day, member) column. Sorting by
        // start then end gives a stable, deterministic layout.
        timedSlots.sortWith(
            compareBy<Slot> { it.dayIndex }
                .thenBy { it.memberIndex }
                .thenBy { it.startMin }
                .thenBy { it.endMin }
        )
        val kept = ArrayList<Slot>(timedSlots.size)
        var i = 0
        while (i < timedSlots.size) {
            val first = timedSlots[i]
            var j = i + 1
            while (j < timedSlots.size &&
                timedSlots[j].dayIndex == first.dayIndex &&
                timedSlots[j].memberIndex == first.memberIndex
            ) {
                j++
            }
            // end time per lane; a lane is free when its last event ended.
            var laneEnds = IntArray(0)
            for (k in i until j) {
                val slot = timedSlots[k]
                var lane = -1
                for (l in laneEnds.indices) {
                    if (laneEnds[l] <= slot.startMin) {
                        lane = l
                        break
                    }
                }
                if (lane == -1) {
                    lane = laneEnds.size
                    laneEnds = laneEnds.copyOf(lane + 1)
                    laneEnds[lane] = Int.MIN_VALUE
                }
                laneEnds[lane] = slot.endMin
                slot.lane = lane
            }
            val lanes = laneEnds.size
            if (lanes > MAX_LANES) {
                // Deep overlap (busy shared feed): two readable lanes plus a
                // counted block. Twenty 2 dp lanes would just be a smear.
                var overflow = 0
                for (k in i until j) {
                    if (timedSlots[k].lane >= MAX_LANES - 1) overflow++
                }
                var aggregatePlaced = false
                for (k in i until j) {
                    val slot = timedSlots[k]
                    if (slot.lane >= MAX_LANES - 1) {
                        if (aggregatePlaced) continue
                        aggregatePlaced = true
                        slot.lane = MAX_LANES - 1
                        slot.lanes = MAX_LANES
                        slot.aggregate = true
                        slot.overflowCount = overflow
                    } else {
                        slot.lanes = MAX_LANES
                    }
                    kept.add(slot)
                }
            } else {
                for (k in i until j) {
                    timedSlots[k].lanes = lanes
                    kept.add(timedSlots[k])
                }
            }
            i = j
        }

        // All-day events stack in up to two pill rows per column.
        allSlots.sortWith(compareBy<Slot> { it.dayIndex }.thenBy { it.memberIndex })
        var lastKey = Int.MIN_VALUE
        var row = 0
        for (slot in allSlots) {
            val key = slot.dayIndex * 1000 + slot.memberIndex
            row = if (key == lastKey) row + 1 else 0
            lastKey = key
            slot.lane = row
        }
        timed = kept.toTypedArray()
        allDay = allSlots.toTypedArray()
    }

    // ---- geometry ----------------------------------------------------------

    private val density: Float
        get() = resources.displayMetrics.density * (model?.uiScale ?: 1f)

    private val colW: Float get() = 82f * density

    /**
     * Chrome above the time grid, capped by a share of the View's own height.
     *
     * The numbers below were dp constants, which is only safe on a panel tall
     * enough to absorb them. The LX04 is 320 dp tall; after the status bar, the
     * month header and the screen gutter the timeline View got 255 px, and a
     * fixed 44 dp header + 20 dp all-day rows took 135 of them — 53% of the
     * View, before a single event was drawn. The day header is a label for the
     * grid, so on a short View it gives way to the grid rather than the other
     * way round. Fractions are of the View height, so a large panel keeps its
     * full-size chrome and looks unchanged.
     */
    private val headerH: Float
        get() = (44f * density).let { if (height > 0) min(it, height * 0.14f) else it }

    private val hourTextPx: Float
        get() = (9.5f * density * (model?.fontScale ?: 1f))
            .coerceAtLeast(8.5f * density)
            // On a 255 px View a 19 px label leaves nothing for the grid; the
            // label is a scale, the grid is the content.
            .let { if (height > 0) min(it, height * 0.055f) else it }

    /**
     * Width of the time gutter: enough for its widest label, never more than a
     * sixth of the height.
     *
     * A fixed 46 dp is 92 px of a 255 px View — 36% of the width band for six
     * characters. Measuring the label keeps it exact on every panel: "21:00" at
     * this text size, plus the 3 dp inset, plus 4 dp of breathing room.
     */
    private val gutterW: Float
        get() {
            val key = hourTextPx
            // Measured once per text size: onDraw asks for this on every frame,
            // and 24 measureText calls per frame is a cost a 1 GB device pays
            // visibly. Two floats are enough to invalidate it.
            if (gutterCachePx != key || gutterCacheH != height) {
                textPaint.textSize = key
                textPaint.textAlign = Paint.Align.LEFT
                val widest = (0..23).maxOf { textPaint.measureText(hourLabels[it]) }
                gutterCachePx = key
                gutterCacheH = height
                gutterCacheW = (widest + 7f * density).coerceAtMost(
                    if (height > 0) height * 0.17f else Float.MAX_VALUE
                )
            }
            return gutterCacheW
        }

    private var gutterCachePx = -1f
    private var gutterCacheH = -1
    private var gutterCacheW = 46f

    private val allDayRowH: Float
        get() = (20f * density).let { if (height > 0) min(it, height * 0.045f) else it }

    private fun hasAllDay(): Boolean = allDay.isNotEmpty()

    private fun allDayH(): Float =
        if (!hasAllDay()) 0f else min(allDayRowH * 2f + 6f * density, height * 0.11f)

    private fun gridTop(): Float = headerH + allDayH()

    private fun memberCount(): Int = model?.members?.size ?: 0

    /**
     * One day's width: always a seventh of what is left.
     *
     * This used to be `max(colW * members, fillW)`, which forced every day to at
     * least 82 dp per member. With one member that is 82 dp = 205 px at 240 dpi,
     * so seven days needed 1435 px on an 800 px panel: Friday and Saturday were
     * off the right edge, and the week could only be read by scrolling
     * sideways — on a wall, where nobody scrolls to find out what day it is.
     *
     * A week view that does not show seven days is not a week view. Days share
     * the width, and members share their day; a narrow panel gets narrow
     * columns, which is honest, rather than wide columns and a hidden Friday.
     */
    private fun dayW(): Float {
        val fillW = (width - gutterW) / 7f
        return if (fillW > 0f) fillW else colW
    }

    /** Width of one member column inside a day group. */
    private fun memberW(): Float = dayW() / max(1, memberCount())

    private fun contentW(): Float = dayW() * 7f

    private fun pxPerMin(): Float =
        ZOOM_DP_PER_MIN[zoomIndex.coerceIn(0, ZOOM_DP_PER_MIN.size - 1)] * density

    private fun contentH(): Float = 24f * 60f * pxPerMin()

    private fun maxScrollX(): Float = max(0f, contentW() - (width - gutterW))

    private fun maxScrollY(): Float = max(0f, contentH() - (height - gridTop()))

    private fun scrollByPx(dx: Float, dy: Float) {
        if (scaleDetector.isInProgress) return
        scrollX = (scrollX + dx).coerceIn(0f, maxScrollX())
        scrolledSinceAnchor = true
        scrollY = (scrollY + dy).coerceIn(0f, maxScrollY())
        invalidate()
    }

    private fun clampScroll() {
        scrollX = scrollX.coerceIn(0f, maxScrollX())
        scrollY = scrollY.coerceIn(0f, maxScrollY())
    }

    /**
     * First show lands where the day's content starts.
     *
     * The old rule asked "is the View shorter than three hours?" and treated
     * only that as short. On the LX04 the View is 255 px and three hours at the
     * default zoom is 243 px, so the check said "roomy", the anchor went to
     * now - 90 minutes, and opening the wall at 21:37 pinned the whole week to
     * 20:00-23:00. Every morning event was above the fold: a week with nineteen
     * events looked like it had two.
     *
     * The question that actually matters is whether the visible band can hold
     * the day's events at all. If it cannot, the only useful anchor is the
     * events themselves. If it can, "an hour before now" is right, because a
     * panel that fits the day should centre the user's attention on the present.
     * The now-line is still drawn either way, so "where am I" is answered by the
     * marker rather than by the scroll position.
     */
    private fun anchorScroll() {
        val m = model ?: return
        if (height <= 0) return
        anchorSet = true
        scrolledSinceAnchor = false

        val band = height - gridTop()
        val timed = m.events.filter { !it.allDay }
        val firstEventMin = timed.minOfOrNull { it.startMin }
        val lastEventMin = timed.maxOfOrNull { it.endMin }

        // First show: pick the zoom that fits the day, unless the user has
        // already pinched. Defaulting to bucket 2 was calibrated on a 1080p
        // wall; on a 320 dp panel the same bucket shows three hours and a
        // fourteen-hour Saturday is mostly off-screen, which reads as "the
        // timeline lost my events" rather than "scroll down".
        if (!userZoomed && firstEventMin != null && lastEventMin != null) {
            fitZoomToDay(band, firstEventMin, lastEventMin)
        }

        // Does the day's whole span fit in the band, with an hour of air?
        val spanMin = if (firstEventMin != null && lastEventMin != null) {
            (lastEventMin - firstEventMin) + 60
        } else {
            0
        }
        val fitsDay = spanMin > 0 && spanMin * pxPerMin() <= band

        scrollY = when {
            !fitsDay && firstEventMin != null ->
                // Half an hour above the first event, not fifteen minutes.
                // Thirty left the block's *top* on the edge and its title
                // baseline — which sits ~textSize above the top — was clipped
                // by the header band. The first event's name is the single most
                // useful thing on the screen, so it gets real air.
                (firstEventMin - 45).coerceAtLeast(0) * pxPerMin()
            m.today in m.days -> {
                val now = java.time.LocalTime.now()
                (now.hour * 60 + now.minute - 90).coerceAtLeast(0) * pxPerMin()
            }
            else -> 7 * 60 * pxPerMin()
        }
        scrollY = scrollY.coerceIn(0f, maxScrollY())
        invalidate()
    }

    /**
     * Smallest zoom that shows the day's events end to end.
     *
     * Walks the buckets from the most detailed down and takes the first one
     * whose px-per-minute fits [firstMin]..[lastMin] into [bandPx]. If even the
     * coarsest bucket cannot fit it, the coarsest is still the honest answer:
     * the user scrolls, but sees the shape of the day rather than an hour of it.
     *
     * The floor matters on a 480 px panel. Bucket 0 is 0.4 dp/min = 96 px for
     * six hours, where a 30-minute block is 9 px and no title can be drawn.
     * "Everything visible but unreadable" is worse than "scroll to the evening",
     * so the walk stops at the first bucket where a 30-minute block still has
     * room for its time label.
     */
    private fun fitZoomToDay(bandPx: Float, firstMin: Int, lastMin: Int) {
        val span = (lastMin - firstMin).coerceAtLeast(60).toFloat()
        val neededPxPerMin = bandPx / span
        var best = 0
        for (i in ZOOM_DP_PER_MIN.indices.reversed()) {
            if (ZOOM_DP_PER_MIN[i] * density >= neededPxPerMin) best = i
        }
        // Never drop below the bucket where a half-hour block keeps its label.
        val labelFloor = ZOOM_DP_PER_MIN.indexOfFirst { 30f * it * density >= 22f * density }
        zoomIndex = best.coerceAtLeast(if (labelFloor >= 0) labelFloor else 0)
        zoomFactor = 1f
    }

    private fun adjustZoom(factor: Float, focusY: Float) {
        if (factor.isNaN() || factor <= 0f) return
        userZoomed = true
        val focusContentY = scrollY + (focusY - gridTop()).coerceAtLeast(0f)
        val focusMin = focusContentY / pxPerMin()
        zoomFactor *= factor
        var index = zoomIndex
        while (zoomFactor >= STEP_UP && index < ZOOM_DP_PER_MIN.size - 1) {
            zoomFactor /= STEP_RATIO
            index++
        }
        while (zoomFactor <= 1f / STEP_UP && index > 0) {
            zoomFactor *= STEP_RATIO
            index--
        }
        if (index != zoomIndex) {
            zoomIndex = index
            scrollY = (focusMin * pxPerMin() - (focusY - gridTop()).coerceAtLeast(0f))
                .coerceIn(0f, maxScrollY())
            invalidate()
        }
    }

    // ---- input -------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        }
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            gestureDetector.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun handleTap(x: Float, y: Float) {
        val m = model ?: return
        if (x < gutterW) return

        // Header: pick the day group.
        if (y < headerH) {
            val contentX = x + scrollX
            val day = ((contentX - gutterW) / dayW()).toInt()
            if (day in 0 until 7) listener?.onDaySelected(m.days[day])
            return
        }

        // All-day band.
        if (y < gridTop()) {
            val contentX = x + scrollX
            val row = ((y - headerH) / allDayRowH).toInt()
            for (slot in allDay) {
                if (slot.lane != row) continue
                val left = gutterW + slot.dayIndex * dayW() + slot.memberIndex * memberW()
                if (contentX >= left && contentX <= left + memberW()) {
                    listener?.onEventSelected(slot.occurrence)
                    return
                }
            }
            return
        }

        val contentX = x + scrollX
        val contentY = y - gridTop() + scrollY
        val minute = (contentY / pxPerMin()).toInt()
        for (slot in timed) {
            if (minute < slot.startMin || minute > slot.endMin) continue
            val left = gutterW + slot.dayIndex * dayW() + slot.memberIndex * memberW()
            if (contentX < left || contentX > left + memberW()) continue
            val laneW = memberW() / slot.lanes
            val laneLeft = left + slot.lane * laneW
            if (contentX >= laneLeft && contentX <= laneLeft + laneW) {
                listener?.onEventSelected(slot.occurrence)
                return
            }
        }
        // Empty grid tap selects that day.
        val day = ((contentX - gutterW) / dayW()).toInt()
        if (day in 0 until 7) listener?.onDaySelected(m.days[day])
    }

    // ---- drawing -----------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        if (width <= 0 || height <= 0) return
        if (pendingRender) {
            pendingRender = false
            PerfTrace.end("timeline-render", "timed=${timed.size} allday=${allDay.size}")
            PerfTrace.mark("timeline-drawn")
            com.monthbird.app.perf.PerfBaseline.onFrameDrawn()
            com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("mode")
        }

        val d = density
        val members = m.members.size.coerceAtLeast(1)
        val dayW = dayW()
        val memberW = memberW()
        val gutter = gutterW

        // Header row (scrolls horizontally with the columns).
        drawHeader(canvas, m, dayW, gutter, d)
        drawAllDay(canvas, m, dayW, memberW, gutter, d)

        val top = gridTop()
        val px = pxPerMin()

        // Time grid, clipped below the fixed header band.
        canvas.save()
        canvas.clipRect(gutter, top, width.toFloat(), height.toFloat())
        canvas.translate(-scrollX, -scrollY)

        drawHourLines(canvas, top, px, d)
        drawDaySeparators(canvas, m, dayW, d)
        drawEvents(canvas, top, px, d)
        drawNowLine(canvas, m, px, d)

        canvas.restore()

        // Fixed time gutter.
        canvas.save()
        canvas.clipRect(0f, top, gutter, height.toFloat())
        canvas.translate(0f, -scrollY)
        drawHourLabels(canvas, px, d)
        canvas.restore()

        if (timed.isEmpty() && allDay.isEmpty() && m.emptyText.isNotEmpty()) {
            textPaint.textSize = (14f * d * m.fontScale).coerceAtLeast(12f * d)
            textPaint.color = mutedColor
            val textW = textPaint.measureText(m.emptyText)
            canvas.drawText(
                m.emptyText,
                (width - textW) / 2f,
                top + (height - top) / 2f,
                textPaint,
            )
        }
    }

    private fun drawHeader(canvas: Canvas, m: Model, dayW: Float, gutter: Float, d: Float) {
        // Positions come from headerH, not fixed dp: on a short View the header
        // shrinks, and a baseline still at 31 dp would draw the date below the
        // band and over the first hour line.
        val h = headerH
        val weekdayPx = (10f * d * m.fontScale).coerceAtLeast(9f * d).coerceAtMost(h * 0.30f)
        val datePx = (16f * d * m.fontScale).coerceAtLeast(13f * d).coerceAtMost(h * 0.44f)
        textPaint.textSize = weekdayPx
        textPaint.color = mutedColor
        textPaint.textAlign = Paint.Align.CENTER
        datePaint.textSize = datePx
        datePaint.color = baseColor
        datePaint.textAlign = Paint.Align.CENTER
        val radius = min(14f * d, h * 0.28f)
        val weekdayBaseline = h * 0.34f
        val dateBaseline = h * 0.78f

        canvas.save()
        canvas.clipRect(gutter, 0f, width.toFloat(), h)
        canvas.translate(-scrollX, 0f)
        for (i in 0 until 7) {
            val day = m.days[i]
            val centerX = gutter + i * dayW + dayW / 2f
            val weekday = m.dayLabels.getOrNull(i) ?: day.dayOfWeek.name.take(3)
            canvas.drawText(weekday, centerX, weekdayBaseline, textPaint)
            val dateText = day.dayOfMonth.toString()
            val cy = dateBaseline
            if (day == m.today) {
                fillPaint.color = accentColor
                canvas.drawCircle(centerX, cy - datePx * 0.35f, radius, fillPaint)
                datePaint.color = 0xFFF7F5EF.toInt()
            }
            canvas.drawText(dateText, centerX, cy, datePaint)
            datePaint.color = baseColor
        }
        textPaint.textAlign = Paint.Align.LEFT
        datePaint.textAlign = Paint.Align.LEFT
        canvas.restore()
    }

    private fun drawAllDay(
        canvas: Canvas,
        m: Model,
        dayW: Float,
        memberW: Float,
        gutter: Float,
        d: Float,
    ) {
        if (!hasAllDay()) return
        val bandTop = headerH
        canvas.save()
        canvas.clipRect(gutter, bandTop, width.toFloat(), gridTop())
        canvas.translate(-scrollX, 0f)
        // The pill row can be squeezed to 14 px on a short View; a 10 dp text
        // size would then be taller than its own row and the label would be
        // clipped by the pill rather than by the text. Size from the row.
        textPaint.textSize = (10f * d * m.fontScale)
            .coerceAtLeast(9f * d)
            .coerceAtMost(allDayRowH * 0.62f)
        for (slot in allDay) {
            if (slot.lane > 1) continue
            val left = gutter + slot.dayIndex * dayW + slot.memberIndex * memberW
            val top = bandTop + slot.lane * allDayRowH + 2f * d
            val color = colorFor(m, slot.memberIndex)
            fillPaint.color = color
            fillPaint.alpha = 0x2A
            canvas.drawRect(
                left + 2f * d, top, left + memberW - 2f * d, top + allDayRowH - 3f * d,
                fillPaint,
            )
            fillPaint.alpha = 0xFF
            fillPaint.color = color
            canvas.drawRect(
                left + 2f * d, top, left + 3.5f * d, top + allDayRowH - 3f * d, fillPaint,
            )
            textPaint.color = baseColor
            drawEllipsized(
                canvas, slot.title,
                left + 6f * d, top + allDayRowH - 8f * d,
                memberW - 10f * d,
            )
        }
        canvas.restore()
        linePaint.strokeWidth = 1f * d
        linePaint.alpha = 0x33
        canvas.drawLine(0f, gridTop() - 1f, width.toFloat(), gridTop() - 1f, linePaint)
        linePaint.alpha = 0xFF
    }

    private fun drawHourLines(canvas: Canvas, top: Float, px: Float, d: Float) {
        linePaint.strokeWidth = 1f * d
        linePaint.alpha = 0x22
        val first = floor(scrollY / (60f * px)).toInt().coerceAtLeast(0)
        val last = min(24, ((scrollY + height) / (60f * px)).toInt() + 1)
        for (hour in first..last) {
            val y = hour * 60f * px
            canvas.drawLine(gutterW, y, contentW(), y, linePaint)
        }
        linePaint.alpha = 0xFF
    }

    private fun drawDaySeparators(canvas: Canvas, m: Model, dayW: Float, d: Float) {
        linePaint.strokeWidth = 1f * d
        linePaint.alpha = 0x40
        for (i in 0..7) {
            val x = gutterW + i * dayW
            canvas.drawLine(x, 0f, x, contentH(), linePaint)
        }
        // Member sub-columns are lighter than day boundaries.
        linePaint.alpha = 0x18
        for (i in 0 until 7) {
            for (j in 1 until max(1, m.members.size)) {
                val x = gutterW + i * dayW + j * memberW()
                canvas.drawLine(x, 0f, x, contentH(), linePaint)
            }
        }
        linePaint.alpha = 0xFF
    }

    private fun drawEvents(canvas: Canvas, top: Float, px: Float, d: Float) {
        val visibleTop = scrollY
        val visibleBottom = scrollY + (height - gridTop())
        for (slot in timed) {
            val y1 = slot.startMin * px
            val y2 = slot.endMin * px
            if (y2 < visibleTop || y1 > visibleBottom) continue
            val left = gutterW + slot.dayIndex * dayW() + slot.memberIndex * memberW()
            val laneW = memberW() / slot.lanes
            val x1 = left + slot.lane * laneW + 1.5f * d
            val x2 = x1 + laneW - 3f * d
            val h = (y2 - y1).coerceAtLeast(16f * d)
            val color = colorFor(model ?: return, slot.memberIndex)

            fillPaint.color = color
            fillPaint.alpha = if (slot.aggregate) 0x38 else 0x26
            canvas.drawRect(x1, y1 + 1f * d, x2, y1 + h, fillPaint)
            fillPaint.alpha = 0xFF
            canvas.drawRect(x1, y1 + 1f * d, x1 + 3f * d, y1 + h, fillPaint)

            // A task's slot is outlined, an event's is not. Both can be the
            // same colour and the same height, and "go shopping at 09:00" and
            // "dentist at 09:00" are not the same kind of hour: one is a thing
            // to attend, the other a thing to do. A dashed outline says that in
            // a way that survives a 3-px-wide block and needs no legend.
            if (slot.occurrence.isTask) {
                taskStroke.pathEffect = taskDash
                taskStroke.strokeWidth = (1.2f * d).coerceAtLeast(1f)
                taskStroke.color = color
                canvas.drawRect(x1, y1 + 1f * d, x2, y1 + h, taskStroke)
                taskStroke.pathEffect = null
            }

            if (slot.aggregate) {
                textPaint.color = baseColor
                textPaint.textSize =
                    (10f * d * (model?.fontScale ?: 1f)).coerceAtLeast(9f * d)
                canvas.drawText(
                    "+" + slot.overflowCount, x1 + 5f * d, y1 + h / 2f + 4f * d, textPaint,
                )
                continue
            }

            // Level of detail: a 15-minute block at default zoom is ~9 dp
            // tall. Fitting a title into it produces an unreadable smear and
            // costs a text measure per block per frame. Short or narrow
            // blocks draw as colour only; taller ones add the title, and the
            // time appears only when there is room for two lines.
            val lanePixelW = x2 - x1
            textPaint.color = baseColor
            val textSize = (10f * d * (model?.fontScale ?: 1f)).coerceAtLeast(9f * d)
            textPaint.textSize = textSize
            val pad = 5f * d
            when {
                h >= 44f * d && lanePixelW >= 44f * d -> {
                    val timeSize = (8.5f * d * (model?.fontScale ?: 1f)).coerceAtLeast(8f * d)
                    textPaint.textSize = timeSize
                    textPaint.color = mutedColor
                    canvas.drawText(slot.timeLabel, x1 + pad, y1 + 11f * d, textPaint)
                    textPaint.textSize = textSize
                    textPaint.color = baseColor
                    drawEllipsized(
                        canvas, slot.title, x1 + pad, y1 + 22f * d,
                        lanePixelW - pad * 1.2f,
                    )
                }
                h >= 26f * d && lanePixelW >= 44f * d -> {
                    drawEllipsized(
                        canvas, slot.title, x1 + pad, y1 + textSize + 3f * d,
                        lanePixelW - pad * 1.2f,
                    )
                }
            }
        }
    }

    private fun drawNowLine(canvas: Canvas, m: Model, px: Float, d: Float) {
        if (m.today !in m.days) return
        val now = java.time.LocalTime.now()
        val y = (now.hour * 60 + now.minute + now.second / 60f) * px
        if (y < scrollY || y > scrollY + (height - gridTop())) return
        linePaint.color = accentColor
        linePaint.strokeWidth = 1.5f * d
        canvas.drawLine(gutterW, y, contentW(), y, linePaint)
        canvas.drawCircle(gutterW + 2f * d, y, 3f * d, fillPaint.apply { color = accentColor })
        linePaint.color = mutedColor
    }

    private fun drawHourLabels(canvas: Canvas, px: Float, d: Float) {
        textPaint.textSize = hourTextPx
        textPaint.color = mutedColor
        val first = floor(scrollY / (60f * px)).toInt().coerceAtLeast(0)
        val last = min(23, ((scrollY + height) / (60f * px)).toInt() + 1)
        for (hour in first..last) {
            val y = hour * 60f * px + 4f * d
            if (y < gridTop()) continue
            canvas.drawText(hourLabels[hour], 3f * d, y, textPaint)
        }
    }

    private fun colorFor(m: Model, memberIndex: Int): Int {
        val member = m.members.getOrNull(memberIndex) ?: return accentColor
        return if (member.color != 0) member.color
        else dotColors.getOrNull(member.colorIndex.mod(max(1, dotColors.size))) ?: accentColor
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

    private companion object {
        /** dp per minute; index 2 ≈ 54 dp per hour. */
        val ZOOM_DP_PER_MIN = floatArrayOf(0.4f, 0.6f, 0.9f, 1.35f, 2f)
        const val STEP_RATIO = 1.5f
        const val STEP_UP = 1.23f
        const val MAX_LANES = 3
    }
}
