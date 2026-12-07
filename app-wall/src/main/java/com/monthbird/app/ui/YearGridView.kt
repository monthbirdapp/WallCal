package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ui.theme.GridPalette
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.min

/**
 * YEAR_VIEW_DESIGN v1.0 (2026-12-07): twelve month cards, 4x3, NEVER
 * scrolls — the year exists to answer "哪天 / 哪月忙 / 跳过去" in one glance,
 * and scrolling would turn it back into a long month list.
 *
 * A classic View like every hot list (AGENTS #11): 504 cells is the
 * heaviest single draw on the wall, so one onDraw pass, reused paints,
 * the four density colours precomputed, and every flip is a瞬切 (no tween —
 * a slide animation is 30fps x 1000 draws on a Mali-400).
 *
 * Scale: DESIGN_BASELINE 4.1 — width-only, against the view's own design
 * width (1424 with the sidebar expanded; a collapsed sidebar just widens
 * the cells, which the spec explicitly allows).
 */
class YearGridView(context: Context) : View(context) {

    interface Listener {
        /** A date cell was tapped: jump to the day view of that date. */
        fun onDayTap(date: LocalDate) {}
        /** A card header was tapped: open that month in the month view. */
        fun onMonthTap(month: YearMonth) {}
        /** Horizontal fling: -1 = previous year, +1 = next. */
        fun onSwipeYear(direction: Int) {}
    }

    /** One mini month: per-day event count + important-day marks. */
    data class MonthCard(
        val month: YearMonth,
        /** Blank leading cells before day 1 (first-day-of-week dependent). */
        val leading: Int,
        /** day -> event count that day (the 4-tier density source, §3.1). */
        val counts: Map<Int, Int>,
        /** Days carrying an important-day mark (§3.2 priority 2). */
        val important: Set<Int>,
        /** Card-head count (§2.3: the ONE number the card carries). */
        val eventCount: Int,
    )

    data class Model(
        val year: Int,
        val cards: List<MonthCard>,
        val today: LocalDate,
        val firstDayOfWeek: java.time.DayOfWeek = java.time.DayOfWeek.MONDAY,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null

    // ---- palette ------------------------------------------------------------

    private var onSurface = 0xFF26211D.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var primary = 0xFF3E5A4B.toInt()
    private var outlineColor = 0x33808080
    private var surface = 0xFFFFFFFF.toInt()
    private var paper = 0xFFFFFCF5.toInt()

    /** §3.1 density fills: mix(surfaceVariant, primary, α), precomputed. */
    private val densityFills = IntArray(3)

    /** §3.3 leading-cell numeral: mix(bg, onSurfaceVariant, 0.30). */
    private var leadingColor = 0
    /** §5 weekday strip: mix(bg, onSurface, 0.52) — NOT onSurfaceVariant. */
    private var weekdayColor = 0

    fun setPalette(p: GridPalette) {
        onSurface = p.text
        mutedColor = p.muted
        primary = p.accent
        outlineColor = p.outline
        surface = p.surface
        paper = p.paper
        // §3.1 (v1.1): alpha is the FG weight — bg*(1-f) + fg*f. The first
        // cut had f as the BG weight, which silently inverted all three
        // density tiers (busiest day palest, no crash, no log).
        fun mix(a: Int, b: Int, f: Float): Int {
            fun ch(shift: Int): Int {
                val ca = a ushr shift and 0xFF
                val cb = b ushr shift and 0xFF
                return (ca * (1 - f) + cb * f).toInt().coerceIn(0, 255) shl shift
            }
            return 0xFF000000.toInt() or ch(16) or ch(8) or ch(0)
        }
        val alphas = floatArrayOf(0.18f, 0.42f, 0.72f)
        for (i in alphas.indices) densityFills[i] = mix(surface, primary, alphas[i])
        leadingColor = mix(paper, mutedColor, 0.30f)
        // 0.48: under the old (wrong) mix this call read 52% dark and looked
        // right by accident; with fg-weight alpha the same visual needs 0.48.
        weekdayColor = mix(paper, onSurface, 0.48f)
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        this.model = model
        pressed = null
        invalidate()
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // §2 (v1.1): vertical constants are design px, NEVER multiplied by d
    // (horizontal still is). Font sizes follow fontScale only.
    private val CARD_GAP_Y = 20f   // row gap between card rows (fixed)
    private val HEAD = 52f         // 12 pad + 26 month line + 14 weekday line
    private val FOOT = 12f         // bottom pad inside the card
    private val CELL_GAP_Y = 3f    // vertical gap between cell rows (fixed)

    // ---- geometry (§2): everything derives from the real box ----------------

    private fun designScale(): Float =
        (width / 1424f).coerceAtLeast(0.5f) * (model?.uiScale ?: 1f)

    private var d = 1f
    private var cardW = 0f
    private var cardH = 0f
    private var cellW = 0f
    private var cellH = 0f

    private fun computeGeometry() {
        if (width == 0 || height == 0) return
        d = designScale()
        // §2.2 (v1.1): d is HORIZONTAL only. Vertical is solved from the real
        // card height with fixed design-px constants (head 52, gap 3, pad 12),
        // and type follows fontScale alone — folding d into them let a
        // collapsed sidebar (d=1.31) grow the header and silently squeeze
        // the cell height (31.4 -> 29) while cardW widened.
        val gapX = 24f * d
        cardW = (width - 3 * gapX) / 4f
        cardH = (height - 2 * CARD_GAP_Y) / 3f
        cellW = (cardW - 2 * 12f * d - 6 * 3f * d) / 7f
        cellH = (cardH - HEAD - FOOT - 5 * CELL_GAP_Y) / 6f
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        computeGeometry()
    }

    // ---- input: tap cell/header, horizontal year flip, press feedback -------
    //
    // No vertical anything (§4: the year does not scroll), no fling detector:
    // the same hand-rolled axis decision the month grid uses, minus scroll.

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var lastX = 0f
    private var velocityX = 0f
    private var lastT = 0L
    private var downT = 0L

    /** Pressed cell "card:slot" for the transient 8% darken (§4, no tween). */
    private var pressed: Pair<Int, Int>? = null

    private fun cellAt(x: Float, y: Float): Pair<Int, Int>? {
        if (cellW <= 0f || cellH <= 0f) return null
        val gapX = 24f * d
        val gapY = CARD_GAP_Y
        val col = ((x) / (cardW + gapX)).toInt()
        val row = ((y) / (cardH + gapY)).toInt()
        if (col !in 0..3 || row !in 0..2) return null
        val lx = x - col * (cardW + gapX)
        val ly = y - row * (cardH + gapY)
        if (lx > cardW || ly > cardH) return null
        // Grid-local slot: mirror onDraw exactly - horizontal offsets are
        // d-scaled, vertical (head 52, cell gap 3) are fixed design px.
        val gx = lx - 12f * d
        val gy = ly - HEAD
        if (gx < 0 || gy < 0) return null
        val c = (gx / (cellW + 3f * d)).toInt()
        val r = (gy / (cellH + CELL_GAP_Y)).toInt()
        if (c !in 0..6 || r !in 0..5) return null
        return row * 4 + col to r * 7 + c
    }

    private fun isHeaderAt(x: Float, y: Float): Int? {
        val gapX = 24f * d
        val gapY = CARD_GAP_Y
        val col = (x / (cardW + gapX)).toInt()
        val row = (y / (cardH + gapY)).toInt()
        if (col !in 0..3 || row !in 0..2) return null
        val lx = x - col * (cardW + gapX)
        val ly = y - row * (cardH + gapY)
        if (lx > cardW || ly > cardH) return null
        // head = 12 top pad + 26 month line (+ the 14 weekday line), fixed px.
        return if (ly <= HEAD) row * 4 + col else null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; lastX = event.x
                lastT = event.eventTime; downT = event.eventTime
                moved = false; velocityX = 0f
                pressed = cellAt(event.x, event.y)
                if (pressed != null) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dt = (event.eventTime - lastT).coerceAtLeast(1)
                velocityX = velocityX * 0.7f + (event.x - lastX) / dt * 1000f * 0.3f
                lastX = event.x; lastT = event.eventTime
                if (!moved && kotlin.math.abs(event.x - downX) > touchSlop) moved = true
            }
            MotionEvent.ACTION_UP -> {
                val oldPressed = pressed
                pressed = null
                val dx = event.x - downX
                val dy = event.y - downY
                val m = model ?: return true
                if (moved && kotlin.math.abs(dx) > width / 6f) {
                    listener?.onSwipeYear(if (dx < 0) 1 else -1)
                    performClick()
                    return true
                }
                if (!moved && kotlin.math.abs(dy) < touchSlop) {
                    val hit = oldPressed
                    if (hit != null && hit != cellAt(event.x, event.y)) return true
                    val cardIndex = hit?.first ?: run {
                        val header = isHeaderAt(event.x, event.y)
                        if (header != null) {
                            listener?.onMonthTap(m.cards[header].month)
                            performClick()
                        }
                        return true
                    }
                    val card = m.cards.getOrNull(cardIndex) ?: return true
                    val slot = hit.second
                    val date = gridStart(card).plusDays(slot.toLong())
                    if (date.month == card.month.month && date.year == card.month.year) {
                        listener?.onDayTap(date)
                        performClick()
                    }
                    // 头部以外/补位格: no response (§4).
                    return true
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                invalidate()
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
        if (cardW <= 0f) computeGeometry()
        val t0 = android.os.SystemClock.uptimeMillis()
        val locale = Locale.getDefault()
        val gapX = 24f * d
        val gapY = CARD_GAP_Y
        for (i in 0 until min(m.cards.size, 12)) {
            val col = i % 4
            val row = i / 4
            drawCard(
                canvas, m, m.cards[i], i,
                left = col * (cardW + gapX),
                top = row * (cardH + gapY),
                locale = locale,
            )
        }
        com.monthbird.app.PerfTrace.mark(
            "year-onDraw ${android.os.SystemClock.uptimeMillis() - t0}ms"
        )
    }

    /** First cell (slot 0) of a card's 42-slot grid. */
    private fun gridStart(card: MonthCard): LocalDate =
        card.month.minusMonths(1).atEndOfMonth()
            .minusDays((card.leading - 1).toLong())

    private fun weekdayLabel(dow: java.time.DayOfWeek, locale: Locale): String =
        if (locale.language in setOf("zh", "ja", "ko")) {
            // CJK: the distinguishing last character (日一二三四五六).
            dow.getDisplayName(TextStyle.FULL, locale).takeLast(1)
        } else {
            // Latin etc.: TWO letters — narrow forms collide (S S T T), and
            // single letters collide worse (§5: 禁止单字母).
            dow.getDisplayName(TextStyle.SHORT, locale)
                .take(2).uppercase(locale)
        }

    /** One month card at [left]/[top] (§2.3/§3). */
    private fun drawCard(
        canvas: Canvas,
        m: Model,
        card: MonthCard,
        index: Int,
        left: Float,
        top: Float,
        locale: Locale,
    ) {
        // inset/12d/radius/cell gaps horizontally are d-scaled; vertical
        // constants stay fixed design px (§2.2 v1.1).
        val inset = 12f * d
        // card body: surface + 1px outline, radius 20.
        fillPaint.color = surface
        canvas.drawRoundRect(
            android.graphics.RectF(left, top, left + cardW, top + cardH),
            20f, 20f, fillPaint,
        )
        strokePaint.color = outlineColor
        strokePaint.strokeWidth = 1f
        canvas.drawRoundRect(
            android.graphics.RectF(left, top, left + cardW, top + cardH),
            20f, 20f, strokePaint,
        )

        // head: month name 20/600 left, event count 12 right (§2.3 — one
        // number, no "N 天有安排" summary rows).
        val fs = m.fontScale
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 20f * fs
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.color = onSurface
        val headBase = top + 12f + 20f * fs
        // §2.3 (v1.1): NUMERIC month - the month/day pages already read
        // 12月7日; 一月/十二月 here would put two spellings in one calendar.
        val monthName = if (locale.language == "zh" || locale.language == "ja") {
            card.month.monthValue.toString() + "月"
        } else {
            card.month.month.getDisplayName(TextStyle.SHORT, locale)
        }
        canvas.drawText(monthName, left + inset, headBase, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = 12f * fs
        textPaint.color = mutedColor
        // §2.3 (v1.1): SAME baseline as the month name (it floated 8d above
        // the line), and 0 shows nothing - 11 bare "0"s is noise.
        if (card.eventCount > 0) {
            canvas.drawText(
                card.eventCount.toString(), left + cardW - inset,
                headBase, textPaint,
            )
        }

        // weekday strip: centred on each column's centre line (§5).
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = 12f * fs
        // §5 weight 500: sans-serif-medium (DEFAULT_MEDIUM doesn't exist).
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.color = weekdayColor
        val weekBase = top + 12f + 26f + 12f * fs
        val gridLeft = left + inset
        for (c in 0 until 7) {
            val dow = m.firstDayOfWeek.plus(c.toLong())
            canvas.drawText(
                weekdayLabel(dow, locale),
                gridLeft + cellW * (c + 0.5f) + 3f * d * c,
                weekBase, textPaint,
            )
        }

        // cells: vertical is fixed design px, horizontal follows d.
        val gridTop = top + HEAD
        val gapCellY = CELL_GAP_Y
        val gapCellX = 3f * d
        textPaint.typeface = Typeface.DEFAULT
        val start = gridStart(card)
        for (slot in 0 until 42) {
            val r = slot / 7
            val c = slot % 7
            val cl = gridLeft + c * (cellW + gapCellX)
            val ct = gridTop + r * (cellH + gapCellY)
            // §3.3: leading/trailing cells carry the REAL date of the
            // neighbouring month (29, 30, 31...) — negative or overflowed
            // numbers read as a bug, not as context.
            val date = start.plusDays(slot.toLong())
            val inMonth = date.month == card.month.month && date.year == card.month.year
            val cx = cl + cellW / 2f
            val cy = ct + cellH / 2f

            if (!inMonth) {
                // §3.3 leading/trailing: faint 11sp numeral only — no fill,
                // no dot, no tap. Its job is "this row does not start at 1".
                textPaint.textSize = 11f * fs
                textPaint.color = leadingColor
                canvas.drawText(date.dayOfMonth.toString(), cx, cy + 4f * fs, textPaint)
                continue
            }

            val day = date.dayOfMonth
            val count = card.counts[day] ?: 0
            // density fill §3.1: four tiers, never a gradient.
            if (count > 0) {
                fillPaint.color = when {
                    count >= 6 -> densityFills[2]
                    count >= 3 -> densityFills[1]
                    else -> densityFills[0]
                }
                canvas.drawRoundRect(
                    android.graphics.RectF(cl, ct, cl + cellW, ct + cellH),
                    6f, 6f, fillPaint,
                )
            }
            if (pressed?.first == index && pressed?.second == slot) {
                // §4 press feedback: darken 8%, instant, no animation.
                fillPaint.color = 0x14000000
                canvas.drawRoundRect(
                    android.graphics.RectF(cl, ct, cl + cellW, ct + cellH),
                    6f, 6f, fillPaint,
                )
            }

            textPaint.textSize = 13f * fs
            textPaint.color = onSurface
            canvas.drawText(day.toString(), cx, cy + 4.5f * fs, textPaint)

            // §3.2 priority 2: important-day dot Ø5 top-right, inset 7 —
            // clear of the centred numeral (cells are ≥42 wide).
            if (day in card.important) {
                dotPaint.color = primary
                canvas.drawCircle(
                    cl + cellW - 7f - 2.5f,
                    ct + 7f + 2.5f, 2.5f, dotPaint,
                )
            }

            // §3.2 priority 1: today = 2px onSurface ring, EXPANDED 3,
            // radius 9 — deep brown on any density fill, never primary
            // (an orange-family ring would drown in the orange block).
            if (card.month == YearMonth.from(m.today) && day == m.today.dayOfMonth) {
                strokePaint.color = onSurface
                strokePaint.strokeWidth = 2f
                canvas.drawRoundRect(
                    android.graphics.RectF(
                        cl - 3f, ct - 3f,
                        cl + cellW + 3f, ct + cellH + 3f,
                    ),
                    9f, 9f, strokePaint,
                )
            }
        }
        textPaint.textAlign = Paint.Align.CENTER
    }
}
