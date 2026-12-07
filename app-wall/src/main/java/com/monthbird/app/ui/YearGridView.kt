package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import com.monthbird.app.hub.render.YearGridLayout
import kotlin.math.min

/**
 * 年视图 (反馈 2026-12-06): twelve mini months on one wall.
 *
 * A traditional View like the month grid — 36 cells of month cards is still
 * the wall's hot path, and one `onDraw` pass over it costs a fraction of what
 * Compose text would on the low-end reference panel. The projection is
 * deliberately sparse: a day is either busy (full-brightness numeral, its
 * first feeds as dots) or quiet (dim numeral). No counts, no titles — the
 * year answers "where is the action", and the month answers everything else.
 *
 * Geometry: 4 columns x 3 rows in landscape, every mini month drawn at the
 * 6-row height (so months align across the grid), and the whole canvas
 * scrolls vertically when the viewport is shorter than three rows of cards.
 * Horizontal flings page years via [Listener.onSwipeYear].
 */
class YearGridView(context: Context) : View(context) {

    interface Listener {
        /** Horizontal fling: -1 = swipe right (previous year), +1 = next. */
        fun onSwipeYear(direction: Int) {}
    }

    /** One mini month: its grid origin plus per-day feed dots. */
    data class MonthCard(
        val month: YearMonth,
        /** Blank leading cells before day 1 (first-day-of-week dependent). */
        val leading: Int,
        /** day -> up to three feed indices; a key present = a busy day. */
        val dots: Map<Int, IntArray>,
    )

    /** Everything the year draws, one immutable snapshot. */
    data class Model(
        val year: Int,
        val cards: List<MonthCard>,
        val today: LocalDate,
        /** First column of the week — the weekday strip needs it, the mini
         *  grids encode it only through each card's [MonthCard.leading]. */
        val firstDayOfWeek: java.time.DayOfWeek = java.time.DayOfWeek.MONDAY,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null

    // ---- palette (same tokens the month grid uses) ---------------------------

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var dotColors = intArrayOf()
    private var todayBg = 0xFFE7F2EC.toInt()
    private var onBg = 0xFF1C1B1F.toInt()
    private var ruleColor = 0xFFB7B1A5.toInt()
    private var facsimile = false

    /** Locales whose weekday FULL name ends in the distinguishing character. */
    private val cjkLanguages = setOf("zh", "ja", "ko")

    fun setPalette(p: com.monthbird.app.ui.theme.GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        dotColors = p.dots.toIntArray()
        todayBg = p.todayBg
        onBg = p.onFill
        ruleColor = p.outline
        facsimile = p.facsimile
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        if (model.year != this.model?.year) scrollY = 0f
        this.model = model
        invalidate()
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---- geometry ------------------------------------------------------------

    private val cols = YearGridLayout.COLS
    private val rows = YearGridLayout.ROWS

    private var geometry: YearGridLayout.Metrics? = null

    /**
     * Fixed card layout (反馈: 固定高度, 上下可滚动): a card is the month label
     * plus a six-row mini grid, so every month aligns no matter how many rows
     * it actually uses. Content height is fixed at 3 x cardH; a short viewport
     * scrolls (the weekday-free year has no header to clip under).
     *
     * All constants live in [YearGridLayout] (hub, jvmTest-locked); this view
     * only resolves the screen-derived design scale and multiplies.
     */
    private fun metrics(): YearGridLayout.Metrics {
        geometry?.let { if (it.cellW == width / cols.toFloat()) return it }
        val m = model
        val dm = resources.displayMetrics
        val screenScale = com.monthbird.app.hub.render.DesignBaseline
            .designScale(dm.widthPixels, dm.heightPixels)
        val g = com.monthbird.app.hub.render.YearGridLayout.measure(
            widthPx = width,
            heightPx = height,
            uiScale = m?.uiScale ?: 1f,
            fontScale = m?.fontScale ?: 1f,
            designScale = screenScale,
        ) ?: return com.monthbird.app.hub.render.YearGridLayout.Metrics(
            cellW = 0f, cardH = 0f, contentH = 0f, labelH = 0f, headerH = 0f,
            headerText = 0f, miniRowH = 0f, dayText = 0f, labelSize = 0f,
            dotR = 0f, designScale = 0f,
        )
        geometry = g
        return g
    }

    private fun maxScroll(): Float {
        val g = metrics()
        return (g.contentH - height).coerceAtLeast(0f)
    }

    private var scrollY = 0f

    // ---- input: vertical scroll + horizontal year fling ----------------------
    //
    // The velocity decision is written out rather than delegated to
    // GestureDetector: on the wall the detector's fling kept not firing for
    // the same gesture the month grid handles (found on device — the arrows
    // paged, a fast horizontal swipe did nothing).

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private val flingVelocityPxS = 1800f
    private var downY = 0f
    private var downX = 0f
    private var dragged = false
    private var scrollStart = 0f
    private var velocityX = 0f
    private var lastX = 0f
    private var lastT = 0L
    private var downT = 0L

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        }
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragged = false
                scrollStart = scrollY
                lastX = event.x
                lastT = event.eventTime
                downT = event.eventTime
                velocityX = 0f
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragged && maxScroll() > 0f &&
                    kotlin.math.abs(dy) > touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx)
                ) {
                    dragged = true
                }
                val dt = (event.eventTime - lastT).coerceAtLeast(1)
                val inst = (event.x - lastX) / dt * 1000f
                velocityX = velocityX * 0.7f + inst * 0.3f
                lastX = event.x
                lastT = event.eventTime
                if (dragged) {
                    scrollY = (scrollStart - dy).coerceIn(0f, maxScroll())
                    invalidate()
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                // A horizontal release — the dominant axis is X and it is fast
                // enough to read as a page flick — pages the year. Two speeds:
                // the per-move low-pass AND the whole-gesture average, because
                // injected/uneven event streams undershoot the low-pass (a
                // 3-sample swipe read ~3.2k px/s against an 8k px/s gesture).
                val dx = event.x - downX
                val dy = event.y - downY
                val moved = kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop
                val total = dx / ((event.eventTime - downT).coerceAtLeast(1)) * 1000f
                val fast = kotlin.math.abs(velocityX) > flingVelocityPxS ||
                    kotlin.math.abs(total) > flingVelocityPxS
                if (moved && kotlin.math.abs(dx) > kotlin.math.abs(dy) && fast &&
                    kotlin.math.sign(velocityX.coerceAtLeast(0.001f)) ==
                    kotlin.math.sign(total)
                ) {
                    listener?.onSwipeYear(if (dx < 0) 1 else -1)
                }
                dragged = false
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                dragged = false
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ---- draw ------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val t0 = android.os.SystemClock.uptimeMillis()
        val g = metrics()
        scrollY = scrollY.coerceIn(0f, maxScroll())
        // 反馈 2026-12-06: the scrolled cards must stop at this View's top —
        // the AndroidView host does not clip by default.
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.save()
        canvas.translate(0f, -scrollY)
        val locale = Locale.getDefault()
        for (i in 0 until min(m.cards.size, cols * rows)) {
            val card = m.cards[i]
            val col = i % cols
            val row = i / cols
            val left = col * g.cellW
            val top = row * g.cardH
            drawCard(canvas, m, card, g, left, top, locale)
        }
        canvas.restore()
        com.monthbird.app.PerfTrace.mark(
            "year-onDraw ${android.os.SystemClock.uptimeMillis() - t0}ms"
        )
    }

    /** One mini month at [left]/[top] (grid coordinates). */
    private fun drawCard(
        canvas: Canvas,
        m: Model,
        card: MonthCard,
        g: YearGridLayout.Metrics,
        left: Float,
        top: Float,
        locale: Locale,
    ) {
        val labelCx = left + g.cellW / 2f
        // Month label centred above the mini grid.
        textPaint.textSize = g.labelSize
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.color = baseColor
        val labelBase = top + g.labelBaselineFromCardTop()
        canvas.drawText(
            card.month.month.getDisplayName(TextStyle.FULL, locale),
            labelCx, labelBase, textPaint,
        )
        textPaint.typeface = Typeface.DEFAULT
        // Weekday initials (反馈 2026-12-06 缺了周): one muted strip per card,
        // the same narrow forms the month header uses.
        textPaint.textSize = g.headerText
        textPaint.color = mutedColor
        val gridTop = top + g.gridTopFromCardTop()
        val inset = g.gridInset()
        val numColW = g.numColW()
        for (c in 0 until 7) {
            val dow = m.firstDayOfWeek.plus((c.toLong()))
            // CJK narrow forms are all "星" (星期一 → 星) — the strip must
            // keep the single distinguishing character (日一二…), not one
            // repeated glyph (found on device).
            val full = dow.getDisplayName(TextStyle.FULL, locale)
            val label = if (locale.language in cjkLanguages) full.takeLast(1)
            else dow.getDisplayName(TextStyle.NARROW, locale)
            canvas.drawText(
                label,
                left + inset + numColW * (c + 0.5f),
                top + g.headerBaselineFromCardTop(),
                textPaint,
            )
        }
        val days = card.month.lengthOfMonth()
        val todayMonth = YearMonth.from(m.today) == card.month
        textPaint.textSize = g.dayText
        for (day in 1..days) {
            val index = card.leading + day - 1
            val r = index / 7
            val c = index % 7
            val cx = left + inset + numColW * (c + 0.5f)
            val cy = gridTop + g.miniRowH * (r + 0.5f)
            val isToday = todayMonth && day == m.today.dayOfMonth
            val dots = card.dots[day]
            val busy = dots != null && dots.isNotEmpty()
            if (isToday) {
                // Today keeps the month view's disc language, scaled down, and
                // shares the numeral's exact centre — the disc is drawn around
                // the same point the baseline centers on.
                discPaint.color = accentColor
                canvas.drawCircle(cx, cy, g.todayDiscR(), discPaint)
            }
            textPaint.typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textPaint.color = when {
                isToday -> onBg
                busy -> baseColor
                else -> mutedColor
            }
            // textAlign is CENTER: draw at cx directly. A manual -w/2 offset
            // double-shifted every numeral left of its column, which is also
            // why the today disc read as crooked (found on device).
            canvas.drawText(day.toString(), cx, cy + g.dayText / 3f, textPaint)
            if (busy && dotColors.isNotEmpty()) {
                val count = min(dots!!.size, 3)
                // 反馈: dots only — no "+N", the year is an overview. They sit
                // just under the numeral, inside this row's pitch — outside
                // read as bleeding onto the next week (found on device).
                val spacing = g.dotR * 3f
                val startX = cx - (count - 1) * spacing / 2f
                val dotY = cy + g.dayText * 0.75f
                for (i in 0 until count) {
                    dotPaint.color = dotColors[dots[i].mod(dotColors.size)]
                    canvas.drawCircle(startX + i * spacing, dotY, g.dotR, dotPaint)
                }
            }
        }
    }
}
