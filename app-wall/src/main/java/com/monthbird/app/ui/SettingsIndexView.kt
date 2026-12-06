package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.min

/**
 * Settings index, drawn by a classic View.
 *
 * The index is nine title/subtitle rows. In Compose that is ~45 measured text
 * nodes and cost ~670 ms of the settings-open frame on the reference panel;
 * the same rows are a few hundred microseconds here. Tap targets and the
 * press-to-frame baseline come from the same hit test.
 */
class SettingsIndexView(context: Context) : View(context), RegionSource {

    interface Listener {
        fun onOpen(key: String)
        fun onPress(key: String)
    }

    data class Row(val key: String, val title: String, val summary: String)

    /**
     * A group is one card with a header above it. The headers say what the
     * grouping *is* (PERSONAL_HOME §3.1: 这个家 / 这块屏 / 本机) — the
     * boundary already existed in code; the label is what was missing.
     */
    data class Group(val title: String, /** Index of the group's first row. */
                     val start: Int)

    data class Model(
        val rows: List<Row>,
        /** Groups in display order; starts must be ascending, first = 0. */
        val groups: List<Group>,
        val cardColor: Int,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null

    /**
     * The row whose section is open beside the index (two-column layout, or a
     * returning sub-page). Highlighted so "where am I" survives the scroll —
     * the index stays visible while the right column changes.
     */
    private var selectedRow: Int = -1

    /** Current scroll offset in px; 0 when the content fits. */
    private var scroll = 0f

    fun setSelected(row: Int?) {
        val next = row ?: -1
        if (selectedRow != next) {
            selectedRow = next
            invalidate()
        }
    }

    private var textColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val summaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val card = RectF()

    private val touchSlop =
        android.view.ViewConfiguration.get(context).scaledTouchSlop

    /** Down y and the offset at down time; a drag is a scroll, not a tap. */
    private var downY = 0f
    private var downScroll = 0f
    private var scrolled = false

    /**
     * Pressed-row wash. The index is the one surface where a mis-tap costs the
     * most (it opens a whole settings page), so the tapped row must visibly
     * respond before the page transition starts.
     */
    private var pressBg = 0x1A3E5A4B

    fun setPalette(p: GridPalette) {
        textColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        this.model = model
        invalidate()
    }

    // ---- geometry ----------------------------------------------------------

    private val density: Float
        get() = resources.displayMetrics.density * (model?.uiScale ?: 1f)

    private fun gap(): Float = 12f * density

    private fun cardPad(): Float = 4f * density

    /**
     * Rows shrink to fit when the window is short (portrait wall); the index
     * must never need a scroll gesture of its own.
     */
    private fun rowH(): Float {
        // Fixed preferred height, floored at the touch target. The index
        // scrolls when the content is taller than the view — squeezing rows
        // to "fit" cut the last rows off the screen entirely once the
        // settings list grew past a dozen entries.
        val minRowH = com.monthbird.app.ui.theme.Touch.minTargetPx(density, model?.uiScale ?: 1f)
        return maxOf(64f * density, minRowH)
    }

    /** Total drawn height: group headers + cards + gaps. */
    private fun contentHeight(): Float {
        val m = model ?: return 0f
        val rh = rowH()
        val pad = cardPad()
        return groupTop(m.groups.size, rh, pad) + pad
    }

    private fun maxScroll(): Float =
        maxOf(0f, contentHeight() - height)

    private fun clampScroll(v: Float): Float = v.coerceIn(0f, maxScroll())

    /** Header band above each group card, in px. */
    private fun headerH(): Float = 26f * density

    /**
     * Where group [g]'s card starts: every earlier group contributes its rows
     * plus a header band and the inter-card gap/padding.
     */
    private fun groupTop(g: Int, rh: Float, pad: Float): Float {
        val m = model ?: return 0f
        var top = pad
        for (i in 0 until g) {
            val next = if (i + 1 < m.groups.size) m.groups[i + 1].start else m.rows.size
            top += (next - m.groups[i].start) * rh + gap() + pad + headerH()
        }
        return top
    }

    private fun groupAt(y: Float, rh: Float, pad: Float): Int {
        val m = model ?: return -1
        for (g in m.groups.indices) {
            val top = groupTop(g, rh, pad)
            val rows = (if (g + 1 < m.groups.size) m.groups[g + 1].start else m.rows.size) -
                m.groups[g].start
            if (y >= top + headerH() && y < top + headerH() + pad * 2f + rh * rows) return g
        }
        return -1
    }

    private fun rowAt(y: Float): Int {
        val m = model ?: return -1
        if (m.rows.isEmpty()) return -1
        val rh = rowH()
        val pad = cardPad()
        val g = groupAt(y + scroll, rh, pad)
        if (g < 0) return -1
        val within = ((y + scroll - groupTop(g, rh, pad) - headerH() - pad) / rh).toInt()
        val row = m.groups[g].start + within
        val end = if (g + 1 < m.groups.size) m.groups[g + 1].start else m.rows.size
        return if (row in m.groups[g].start until end) row else -1
    }

    private fun cardBounds(): List<RectF> {
        val m = model ?: return emptyList()
        val rh = rowH()
        val pad = cardPad()
        return m.groups.indices.map { g ->
            val rows = (if (g + 1 < m.groups.size) m.groups[g + 1].start else m.rows.size) -
                m.groups[g].start
            val top = groupTop(g, rh, pad) + headerH()
            RectF(0f, top, width.toFloat(), top + pad * 2f + rh * rows)
        }
    }

    // ---- input -------------------------------------------------------------

    // ---- region geometry (touch + press highlight) --------------------------

    override fun regionAt(x: Float, y: Float): Int {
        val index = rowAt(y + scroll)
        return if (index >= 0) index else RegionSource.NO_REGION
    }

    override fun regionBounds(id: Int): Rect? {
        val m = model ?: return null
        if (id !in m.rows.indices) return null
        val rh = rowH()
        val pad = cardPad()
        // The group holding [id], then the row's offset inside that card —
        // the same walk rowAt() does, so hit test and highlight cannot drift.
        val g = m.groups.indexOfLast { it.start <= id }
        val top = groupTop(g, rh, pad) + headerH() + pad + (id - m.groups[g].start) * rh - scroll
        return Rect(0, top.toInt(), width, (top + rh).toInt())
    }

    override fun isRegionClickable(id: Int): Boolean {
        val m = model ?: return false
        return id in m.rows.indices
    }

    private val press = RegionPressTracker(this, this)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                downScroll = scroll
                scrolled = false
                val index = rowAt(event.y)
                val m = model
                if (m != null && index in m.rows.indices) {
                    listener?.onPress(m.rows[index].key)
                }
                press.onDown(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = downY - event.y
                if (!scrolled && kotlin.math.abs(dy) > touchSlop) {
                    scrolled = true
                    press.onCancel()
                }
                if (scrolled) scroll = clampScroll(downScroll + dy)
            }
            MotionEvent.ACTION_UP -> {
                if (scrolled) {
                    scrolled = false
                } else if (press.onUp(event, touchSlop.toFloat())) {
                    val index = rowAt(event.y)
                    val m = model
                    if (m != null && index in m.rows.indices) {
                        listener?.onOpen(m.rows[index].key)
                    }
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                scrolled = false
                press.onCancel()
            }
        }
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() {
        press.onCancel()
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ---- drawing -----------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        if (width <= 0 || height <= 0 || m.rows.isEmpty()) return
        val d = density
        val rh = rowH()
        val pad = cardPad()
        val titleSize = (15f * d * m.fontScale).coerceAtLeast(13f * d)
        val summarySize = (11.5f * d * m.fontScale).coerceAtLeast(10f * d)

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.translate(0f, -scroll)
        cardPaint.color = m.cardColor
        for (bounds in cardBounds()) {
            canvas.drawRoundRect(bounds, 16f * d, 16f * d, cardPaint)
        }

        for (g in m.groups.indices) {
            summaryPaint.textSize = (12f * d * m.fontScale).coerceAtLeast(10.5f * d)
            summaryPaint.color = mutedColor
            canvas.drawText(
                m.groups[g].title, pad + 14f * d,
                groupTop(g, rh, pad) + summaryPaint.textSize,
                summaryPaint,
            )
        }

        for (i in m.rows.indices) {
            val g = m.groups.indexOfLast { it.start <= i }
            var top = groupTop(g, rh, pad) + headerH() + pad + (i - m.groups[g].start) * rh
            val row = m.rows[i]
            val centerY = top + rh / 2f

            val isSelected = i == selectedRow
            if (isSelected && !press.isPressed(i)) {
                cardPaint.color = pressBg
                canvas.drawRoundRect(
                    pad / 2f, top, width - pad / 2f, top + rh, 12f * d, 12f * d, cardPaint,
                )
            }
            if (press.isPressed(i)) {
                cardPaint.color = pressBg
                canvas.drawRoundRect(
                    pad / 2f, top, width - pad / 2f, top + rh, 12f * d, 12f * d, cardPaint,
                )
            }

            // Leading accent tick, no icon font or vector drawable. The open
            // section's tick is full-accent and thicker; the rest stay quiet.
            cardPaint.color = accentColor
            val tickW = if (isSelected) 4.5f * d else 3f * d
            val tickH = 18f * d
            canvas.drawRoundRect(
                pad + 14f * d, centerY - tickH / 2f,
                pad + 14f * d + tickW, centerY + tickH / 2f,
                tickW / 2f, tickW / 2f, cardPaint,
            )

            titlePaint.textSize = titleSize
            titlePaint.color = textColor
            val textX = pad + 30f * d
            canvas.drawText(row.title, textX, centerY - 3f * d, titlePaint)

            summaryPaint.textSize = summarySize
            summaryPaint.color = mutedColor
            drawEllipsized(
                canvas, row.summary, textX, centerY + summarySize + 2f * d,
                width - textX - 34f * d,
            )

            chevronPaint.textSize = (18f * d * m.fontScale).coerceAtLeast(15f * d)
            chevronPaint.color = mutedColor
            chevronPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("\u203A", width - pad - 14f * d, centerY + 6f * d, chevronPaint)
            chevronPaint.textAlign = Paint.Align.LEFT

            val groupEnd = if (g + 1 < m.groups.size) m.groups[g + 1].start else m.rows.size
            if (i != groupEnd - 1) {
                hairlinePaint.color = mutedColor
                hairlinePaint.alpha = 0x26
                hairlinePaint.strokeWidth = 1f
                canvas.drawLine(
                    textX, top + rh, width - pad - 16f * d, top + rh, hairlinePaint,
                )
                hairlinePaint.alpha = 0xFF
            }
        }
        canvas.restore()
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
        if (summaryPaint.measureText(text) <= maxWidth) {
            canvas.drawText(text, x, baseline, summaryPaint)
            return
        }
        val ellipsis = "\u2026"
        val chars = summaryPaint.breakText(
            text, true, maxWidth - summaryPaint.measureText(ellipsis), null,
        )
        if (chars > 0) canvas.drawText(text, 0, chars, x, baseline, summaryPaint)
        canvas.drawText(
            ellipsis, x + summaryPaint.measureText(text, 0, chars), baseline, summaryPaint,
        )
    }
}
