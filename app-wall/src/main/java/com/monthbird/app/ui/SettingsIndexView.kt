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

    data class Model(
        val rows: List<Row>,
        /** Index of the first row of the second card. */
        val secondCardStart: Int,
        val cardColor: Int,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
    )

    var listener: Listener? = null

    private var model: Model? = null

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
        val m = model ?: return 0f
        val preferred = 64f * density
        val total = height - gap() - 2f * cardPad() * 2f
        if (total <= 0f || m.rows.isEmpty()) return preferred
        // The floor is the touch target, not 40 dp: a short portrait window
        // used to squeeze rows below what a finger can hit reliably.
        val minRowH = com.monthbird.app.ui.theme.Touch.minTargetPx(density, m.uiScale)
        return min(preferred, total / m.rows.size).coerceAtLeast(minRowH)
    }

    private fun rowAt(y: Float): Int {
        val m = model ?: return -1
        if (m.rows.isEmpty()) return -1
        val rh = rowH()
        val firstCardRows = m.secondCardStart
        val secondCardRows = m.rows.size - firstCardRows

        var top = 0f
        for (i in 0 until m.rows.size) {
            if (i == 0) {
                top = cardPad()
            } else if (i == firstCardRows) {
                top += gap() + cardPad()
            }
            if (y >= top && y < top + rh) return i
            top += rh
        }
        return -1
    }

    private fun cardBounds(): List<RectF> {
        val m = model ?: return emptyList()
        val rh = rowH()
        val first = m.secondCardStart
        val second = m.rows.size - first
        val pad = cardPad()
        val left = 0f
        val right = width.toFloat()
        val firstTop = 0f
        val firstBottom = pad * 2f + rh * first
        val secondTop = firstBottom + gap()
        val secondBottom = secondTop + pad * 2f + rh * second
        return listOf(
            RectF(left, firstTop, right, firstBottom),
            RectF(left, secondTop, right, secondBottom),
        )
    }

    // ---- input -------------------------------------------------------------

    // ---- region geometry (touch + press highlight) --------------------------

    override fun regionAt(x: Float, y: Float): Int {
        val index = rowAt(y)
        return if (index >= 0) index else RegionSource.NO_REGION
    }

    override fun regionBounds(id: Int): Rect? {
        val m = model ?: return null
        if (id !in m.rows.indices) return null
        val rh = rowH()
        // Closed form matching rowAt(): the first card starts at cardPad(),
        // and crossing into the second card adds the gap plus that card's own
        // top padding. Written as arithmetic rather than as a second walk so
        // the two can only disagree by changing this one line.
        val top = cardPad() + id * rh +
            if (id >= m.secondCardStart) gap() + cardPad() else 0f
        return Rect(0, top.toInt(), width, (top + rh).toInt())
    }

    override fun isRegionClickable(id: Int): Boolean {
        val m = model ?: return false
        return id in m.rows.indices
    }

    private val press = RegionPressTracker(this, this)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val index = rowAt(event.y)
            val m = model
            if (m != null && index in m.rows.indices) {
                listener?.onPress(m.rows[index].key)
            }
            press.onDown(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> press.onMove(event)
            MotionEvent.ACTION_UP -> {
                if (press.onUp(event, touchSlop.toFloat())) {
                    val index = rowAt(event.y)
                    val m = model
                    if (m != null && index in m.rows.indices) {
                        listener?.onOpen(m.rows[index].key)
                    }
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> press.onCancel()
        }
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

        cardPaint.color = m.cardColor
        for (bounds in cardBounds()) {
            canvas.drawRoundRect(bounds, 16f * d, 16f * d, cardPaint)
        }

        val firstCardRows = m.secondCardStart
        var top = pad
        for (i in m.rows.indices) {
            if (i == firstCardRows) top += gap() + pad
            val row = m.rows[i]
            val centerY = top + rh / 2f

            if (press.isPressed(i)) {
                cardPaint.color = pressBg
                canvas.drawRoundRect(
                    pad / 2f, top, width - pad / 2f, top + rh, 12f * d, 12f * d, cardPaint,
                )
            }

            // Leading accent tick, no icon font or vector drawable.
            cardPaint.color = accentColor
            val tickW = 3f * d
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

            if (i != m.rows.size - 1 && i != firstCardRows - 1) {
                hairlinePaint.color = mutedColor
                hairlinePaint.alpha = 0x26
                hairlinePaint.strokeWidth = 1f
                canvas.drawLine(
                    textX, top + rh, width - pad - 16f * d, top + rh, hairlinePaint,
                )
                hairlinePaint.alpha = 0xFF
            }
            top += rh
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
