package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import java.time.LocalDate
import kotlin.math.abs

/**
 * WEEK_VIEW_DESIGN §4 (v1.0, 周视图合并 2026-12-07): the LIST mode — seven
 * date groups stacked vertically, each a 48-design-px header plus its event
 * rows. The whole week reads top to bottom; empty days keep only their
 * header (§4.1 — four empty headers are the skeleton of "most days are
 * free", and an empty row per day would push the busy days off screen).
 *
 * A classic View like every hot list (AGENTS #11): one onDraw pass, Paint
 * text, no Compose measure. Drag scrolls with edge-resist, a fling carries
 * (OverScroller), a horizontal fling flips the week, a header tap selects
 * the day, a row tap opens the detail page.
 */
class WeekListView(context: Context) : View(context) {

    interface Listener {
        fun onDaySelected(day: LocalDate)
        fun onEventSelected(occurrence: Occurrence)
        fun onSwipe(direction: Int)
    }

    /** One event row inside a group (§4.1 table). */
    data class Row(
        val time: String,
        val title: String,
        /** Duration ("45 分钟") or place; empty = none. */
        val tail: String,
        val feedIndex: Int,
        val occurrence: Occurrence,
    )

    data class Group(
        val date: LocalDate,
        val weekday: String,
        val dateText: String,
        val isToday: Boolean,
        val isSelected: Boolean,
        val count: Int,
        val rows: List<Row>,
    )

    data class Model(
        val groups: List<Group>,
        val fontScale: Float = 1f,
        val uiScale: Float = 1f,
        /** Locale labels: the 今天 pill, an empty day's count text. */
        val todayLabel: String = "今天",
        val noneLabel: String = "无安排",
        val itemSuffix: String = "项",
    )

    var listener: Listener? = null

    private var model: Model? = null
    private var scrollY = 0f
    private val scroller = OverScroller(context)

    // Geometry, computed once per model/size change: group tops let taps and
    // paints share one table.
    private var groupTops: FloatArray = FloatArray(0)
    private var headerH = 0f
    private var rowH = 0f
    private var contentH = 0f

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var dividerColor = 0x33808080
    private var surfaceColor = 0xFFFFFFFF.toInt()
    private var feedColors = intArrayOf()

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        // WEEK v1.2: hairline floor is 1.4:1 — @40% (1.50:1). The @18% I
        // first shipped measured 1.13:1, indistinguishable from divider.
        dividerColor = p.muted and 0x00FFFFFF or (0x66 shl 24)
        surfaceColor = p.surface
        feedColors = p.dots.toIntArray()
        textPaint.color = baseColor
        invalidate()
    }

    fun setModel(m: Model) {
        if (this.model == m) return
        this.model = m
        computeGeometry()
        scrollY = scrollY.coerceIn(0f, maxScroll())
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        computeGeometry()
    }

    private fun density(): Float =
        resources.displayMetrics.density * (model?.uiScale ?: 1f)

    /**
     * Design px → px on the view's OWN design width: the week list sits
     * beside the 448 panel, so its canvas is 1448, not 1920 (设计复核 A,
     * 2026-12-07 — the 1920 denominator scaled everything to 0.75× while
     * the panel's designPx stayed 1.0, two scales on one screen).
     */
    private fun designScale(): Float {
        val dm = resources.displayMetrics
        // DESIGN_BASELINE 4.1 (复检二): view-level scale is WIDTH-ONLY.
        // The list scrolls by its real height, so folding height in again
        // double-counted it (816/1080 = 0.755, one pixel unchanged twice).
        return (width / 1448f).coerceAtLeast(0.5f) * (model?.uiScale ?: 1f)
    }

    private fun computeGeometry() {
        val m = model ?: return
        val d = designScale()
        headerH = 48f * d
        rowH = 48f * d
        groupTops = FloatArray(m.groups.size + 1)
        var y = 0f
        for ((i, g) in m.groups.withIndex()) {
            groupTops[i] = y
            y += headerH + g.rows.size * rowH
        }
        groupTops[m.groups.size] = y
        contentH = y
    }

    private fun maxScroll(): Float = (contentH - height).coerceAtLeast(0f)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll())
            invalidate()
        }
    }

    private enum class Touched { NONE, HEADER, ROW }

    /** (kind, groupIndex, rowIndex-within-group). */
    private fun hit(x: Float, y: Float): Triple<Touched, Int, Int> {
        val m = model ?: return Triple(Touched.NONE, -1, -1)
        val viewY = y + scrollY
        for ((i, g) in m.groups.withIndex()) {
            val top = groupTops[i]
            when {
                viewY < top -> break
                viewY < top + headerH -> return Triple(Touched.HEADER, i, -1)
                viewY < top + headerH + g.rows.size * rowH -> {
                    val r = ((viewY - top - headerH) / rowH).toInt()
                    return Triple(Touched.ROW, i, r)
                }
            }
        }
        return Triple(Touched.NONE, -1, -1)
    }

    // ---- touch: drag scroll + fling + tap + horizontal week flip ----------
    private var downY = 0f
    private var downX = 0f
    private var scrollStart = 0f
    private var dragged = false
    private var velocityTracker: VelocityTracker? = null
    private val gesture = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float,
            ): Boolean {
                // A dominant horizontal fling flips the week (§4.2); the
                // vertical one hands the velocity to the scroller.
                if (abs(vx) > abs(vy) * 1.4f && abs(vx) > 600f) {
                    listener?.onSwipe(if (vx < 0) 1 else -1)
                    return true
                }
                scroller.fling(
                    0, scrollY.toInt(), 0, -vy.toInt(),
                    0, 0, -Int.MAX_VALUE / 2, Int.MAX_VALUE / 2,
                )
                invalidate()
                return true
            }
        },
    )
    private val touchSlop = android.view.ViewConfiguration.get(context)
        .scaledTouchSlop

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gesture.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                scrollStart = scrollY
                dragged = false
                scroller.forceFinished(true)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()?.apply { addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = event.y - downY
                if (!dragged && abs(dy) > touchSlop &&
                    abs(dy) > abs(event.x - downX)
                ) {
                    dragged = true
                }
                if (dragged) {
                    scrollY = (scrollStart - dy).coerceIn(0f, maxScroll())
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                if (!dragged && abs(event.x - downX) < touchSlop &&
                    abs(event.y - downY) < touchSlop
                ) {
                    val (kind, gi, ri) = hit(event.x, event.y)
                    val g = model?.groups?.getOrNull(gi)
                    when (kind) {
                        Touched.HEADER -> g?.let { listener?.onDaySelected(it.date) }
                        Touched.ROW -> g?.rows?.getOrNull(ri)?.let {
                            listener?.onEventSelected(it.occurrence)
                        }
                        else -> {}
                    }
                    performClick()
                } else if (dragged) {
                    // fling handled by the GestureDetector above
                    gesture.onTouchEvent(event)
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                dragged = false
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val d = designScale()
        val pad = 24f * d
        val timeColW = 88f * d
        val barH = 16f * d
        val barW = 4f * d
        val viewBottom = height + scrollY

        for ((i, g) in m.groups.withIndex()) {
            val top = groupTops[i]
            if (top > viewBottom) break
            val headerBottom = top + headerH
            if (headerBottom < scrollY) continue

            // §4.1 selected day: 4px primary rail down the header's left.
            if (g.isSelected) {
                bgPaint.color = accentColor
                canvas.drawRect(0f, top, 4f * d, headerBottom, bgPaint)
            }
            var x = pad
            // weekday 15/600 muted, date 26/700 onSurface, 8 gap.
            textPaint.textSize = 15f * d * m.fontScale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = if (g.isSelected) accentColor else mutedColor
            var baseline = top + headerH / 2 +
                (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(g.weekday, x, baseline, textPaint)
            x += textPaint.measureText(g.weekday) + 8f * d
            textPaint.textSize = 26f * d * m.fontScale
            textPaint.color = if (g.isSelected) accentColor else baseColor
            baseline = top + headerH / 2 + (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(g.dateText, x, baseline, textPaint)
            x += textPaint.measureText(g.dateText) + 8f * d
            if (g.isToday) {
                // 今天 pill: primary @14%, 26 high, 13/600 primary.
                textPaint.textSize = 13f * d * m.fontScale
                val pillW = textPaint.measureText(m.todayLabel) + 20f * d
                bgPaint.color = accentColor and 0x00FFFFFF or (0x24 shl 24)
                val pillTop = top + (headerH - 26f * d) / 2
                canvas.drawRoundRect(
                    RectF(x, pillTop, x + pillW, pillTop + 26f * d),
                    13f * d, 13f * d, bgPaint,
                )
                textPaint.color = accentColor
                canvas.drawText(
                    m.todayLabel,
                    x + 10f * d,
                    pillTop + 13f * d + (textPaint.descent() + textPaint.ascent()) / 2,
                    textPaint,
                )
                x += pillW + 8f * d
            }
            // right-aligned count.
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textSize = 13f * d * m.fontScale
            textPaint.color = mutedColor
            val label = if (g.count == 0) m.noneLabel else "${g.count} ${m.itemSuffix}"
            baseline = top + headerH / 2 + (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(label, width - pad - textPaint.measureText(label), baseline, textPaint)

            // rows.
            for ((r, row) in g.rows.withIndex()) {
                val rowTop = headerBottom + r * rowH
                if (rowTop + rowH < scrollY) continue
                if (rowTop > viewBottom) break
                val feed = feedColors[row.feedIndex.mod(feedColors.size.coerceAtLeast(1))]
                var rx = pad
                // time 13/600, feed-mixed; all-day shows 全天.
                textPaint.textSize = 13f * d * m.fontScale
                textPaint.typeface = Typeface.DEFAULT_BOLD
                textPaint.color = feed
                baseline = rowTop + rowH / 2 + (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(row.time, rx, baseline, textPaint)
                rx += timeColW
                // colour bar 4x16, rounded.
                bgPaint.color = feed
                canvas.drawRoundRect(
                    RectF(rx, rowTop + (rowH - barH) / 2, rx + barW, rowTop + (rowH + barH) / 2),
                    1.5f * d, 1.5f * d, bgPaint,
                )
                rx += barW + 12f * d
                // title 17/500, MIDDLE ellipsis, reserving 40% for the tail.
                textPaint.typeface = Typeface.DEFAULT
                textPaint.textSize = 17f * d * m.fontScale
                textPaint.color = baseColor
                baseline = rowTop + rowH / 2 + (textPaint.descent() + textPaint.ascent()) / 2
                var titleEnd = width - pad
                if (row.tail.isNotEmpty()) {
                    textPaint.textSize = 13f * d * m.fontScale
                    textPaint.color = mutedColor
                    val tailW = textPaint.measureText(row.tail)
                    titleEnd = width - pad - tailW
                    canvas.drawText(row.tail, width - pad - tailW, baseline, textPaint)
                    textPaint.textSize = 17f * d * m.fontScale
                    textPaint.color = baseColor
                }
                val avail = (titleEnd - rx).coerceAtLeast(0f)
                drawEllipsized(canvas, canvas, rx, baseline, avail, row.title, textPaint, d)
            }
            // group divider 1px, inset 24.
            linePaint.color = dividerColor
            // 1 PHYSICAL px: d≈0.97 AA-splits the hairline across two rows
            // and halves its contrast (复检二: measured 1.22:1, target 1.50).
            linePaint.strokeWidth = 1f
            val dividerY = headerBottom + g.rows.size * rowH
            canvas.drawLine(pad, dividerY, width - pad, dividerY, linePaint)
        }
    }

    /** MIDDLE ellipsis with a Paint, one pass — no StaticLayout. */
    private fun drawEllipsized(
        canvas: Canvas,
        @Suppress("UNUSED_PARAMETER") c2: Canvas,
        left: Float,
        baseline: Float,
        avail: Float,
        text: String,
        paint: Paint,
        d: Float,
    ): Float {
        if (paint.measureText(text) <= avail) {
            canvas.drawText(text, left, baseline, paint)
            return left + paint.measureText(text)
        }
        val dots = "…"
        val dotsW = paint.measureText(dots)
        var end = text.length
        while (end > 0 && paint.measureText(text, 0, end) + dotsW > avail) end--
        val shown = text.substring(0, end) + dots
        canvas.drawText(shown, left, baseline, paint)
        return left + paint.measureText(shown)
    }
}
