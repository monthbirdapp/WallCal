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
    private val hourLabels = Array(24) { "%02d:00".format(it) }

    // Scroll / zoom state in content pixels.
    private var scrollX = 0f
    private var scrollY = 0f
    private var zoomIndex = 2
    /** Pinch progress relative to the current zoom bucket. */
    private var zoomFactor = 1f
    private var anchorSet = false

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
        if (!anchorSet && height > 0) anchorScroll()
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
    private val gutterW: Float get() = 46f * density
    private val headerH: Float get() = 44f * density
    private val allDayRowH: Float get() = 20f * density

    private fun hasAllDay(): Boolean = allDay.isNotEmpty()

    private fun allDayH(): Float =
        if (!hasAllDay()) 0f else allDayRowH * 2f + 6f * density

    private fun gridTop(): Float = headerH + allDayH()

    private fun memberCount(): Int = model?.members?.size ?: 0

    private fun dayW(): Float {
        val minW = colW * max(1, memberCount())
        val fillW = (width - gutterW) / 7f
        return max(minW, fillW)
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
        scrollY = (scrollY + dy).coerceIn(0f, maxScrollY())
        invalidate()
    }

    private fun clampScroll() {
        scrollX = scrollX.coerceIn(0f, maxScrollX())
        scrollY = scrollY.coerceIn(0f, maxScrollY())
    }

    /** First show lands on the morning; today lands an hour before now. */
    private fun anchorScroll() {
        val m = model ?: return
        if (height <= 0) return
        anchorSet = true
        scrollY = if (m.today in m.days) {
            val now = java.time.LocalTime.now()
            (now.hour * 60 + now.minute - 90).coerceAtLeast(0) * pxPerMin()
        } else {
            7 * 60 * pxPerMin()
        }
        scrollY = scrollY.coerceIn(0f, maxScrollY())
        invalidate()
    }

    private fun adjustZoom(factor: Float, focusY: Float) {
        if (factor.isNaN() || factor <= 0f) return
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
        textPaint.textSize = (10f * d * m.fontScale).coerceAtLeast(9f * d)
        textPaint.color = mutedColor
        textPaint.textAlign = Paint.Align.CENTER
        datePaint.textSize = (16f * d * m.fontScale).coerceAtLeast(13f * d)
        datePaint.color = baseColor
        datePaint.textAlign = Paint.Align.CENTER
        val radius = 14f * d

        canvas.save()
        canvas.clipRect(gutter, 0f, width.toFloat(), headerH)
        canvas.translate(-scrollX, 0f)
        for (i in 0 until 7) {
            val day = m.days[i]
            val centerX = gutter + i * dayW + dayW / 2f
            val weekday = m.dayLabels.getOrNull(i) ?: day.dayOfWeek.name.take(3)
            canvas.drawText(weekday, centerX, 15f * d, textPaint)
            val dateText = day.dayOfMonth.toString()
            val cy = 31f * d
            if (day == m.today) {
                fillPaint.color = accentColor
                canvas.drawCircle(centerX, cy - 5f * d, radius, fillPaint)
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
        textPaint.textSize = (10f * d * m.fontScale).coerceAtLeast(9f * d)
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
        textPaint.textSize = (9.5f * d * (model?.fontScale ?: 1f)).coerceAtLeast(8.5f * d)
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
