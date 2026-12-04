package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.max
import kotlin.math.min

/**
 * A checklist, drawn by a traditional View.
 *
 * A checklist row is text plus a tick box, which is exactly the shape Compose
 * text measured at ~35 ms per row on the reference panel. Fifteen shopping items
 * would be half a second of composition every time the list changed — and this
 * list changes on *every tick*, so that cost would be paid several times a day
 * in the one place a family is standing in front of the wall pressing things.
 *
 * Unlike the agenda, this list scrolls: a shopping list has no natural length
 * and the wall cannot report "+N" for something people work through top to
 * bottom.
 *
 * [setModel] replaces the snapshot, [listener] reports taps on a row (to edit)
 * and on its box (to tick).
 */
class ChecklistView(context: Context) : View(context), RegionSource {

    interface Listener {
        /** The tick box was tapped: flip this item. */
        fun onToggle(itemId: String)

        /** The row body was tapped: open the item's editor. */
        fun onRowClick(itemId: String)
    }

    /** One drawn line, flattened so `onDraw` does no model work. */
    data class Row(
        val id: String,
        val text: String,
        val done: Boolean,
        /** Pre-formatted trailing hint: a due day, or "" for a plain line. */
        val hint: String = "",
        /** Colour index from the household palette, -1 for default ink. */
        val colorIndex: Int = -1,
    )

    data class Model(
        val title: String,
        val rows: List<Row>,
        /** Progress line, e.g. "2 / 5". Empty hides it. */
        val progress: String = "",
        /** Pre-formatted schedule line for a task, or "" for a plain list. */
        val dueLabel: String = "",
        /** The task has been closed as a whole. */
        val closed: Boolean = false,
        val emptyText: String = "",
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
        /**
         * Draw the title band.
         *
         * Off on a short panel, where the chip row above already says the title
         * and "2 / 5": on 320 dp the band cost ~46 px of a ~200 px view, which is
         * about two rows. Kept for a tall panel, where the space is free and a
         * standing heading reads better than a floating chip.
         */
        val showHeader: Boolean = true,
    )

    var listener: Listener? = null

    private var model: Model? = null

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    private var pressBg = 0x1A3E5A4B
    private var dotColors = intArrayOf()
    private var facsimile = false

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strikePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** Vertical scroll offset in content pixels; 0 shows the top. */
    private var scroll = 0f
    private var scrolledSinceDown = false
    private var downY = 0f
    private var startScroll = 0f

    /** Index of the row drawn pressed, or -1. */
    private var pressed = -1

    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        dotColors = p.dots.toIntArray()
        facsimile = p.facsimile
        val face = if (facsimile) {
            android.graphics.Typeface.create(
                android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL,
            )
        } else {
            android.graphics.Typeface.DEFAULT
        }
        textPaint.typeface = face
        hintPaint.typeface = face
        textPaint.color = baseColor
        invalidate()
    }

    fun setModel(model: Model) {
        val sameList = this.model?.title == model.title
        if (this.model == model) return
        this.model = model
        // A tick must not move the list under the finger: only a different list
        // resets the scroll.
        if (!sameList) scroll = 0f
        clampScroll()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Wrap content vertically when the parent allows it, so a three-item list
        // in a Box does not claim the whole panel.
        val h = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> Int.MAX_VALUE / 2
            else -> MeasureSpec.getSize(heightMeasureSpec)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    // ---- geometry ----------------------------------------------------------

    private fun density(): Float =
        resources.displayMetrics.density * (model?.uiScale ?: 1f)

    private fun fontOf(): Float = model?.fontScale ?: 1f

    /**
     * Height of the title band above the rows.
     *
     * Zero when the model says the chrome above already carries the title — the
     * whole View's geometry is derived from this, so returning 0 removes the
     * band from drawing, hit-testing and scrolling in one place rather than
     * leaving three offsets to disagree.
     */
    private fun headerH(): Float =
        if (model?.showHeader == false) 0f else 46f * density() * fontOf()

    /**
     * Row height: comfortable, but never so tall that a 15-item shopping list
     * shows four of them on a 320 dp panel.
     */
    private fun rowH(): Float {
        val d = density()
        val comfortable = 44f * d * fontOf().coerceAtLeast(0.9f)
        val h = height.toFloat()
        // Aim for at least six rows when the View is short, without going below
        // a readable line.
        val compact = if (h > 0f) (h - headerH()) / 6f else comfortable
        return comfortable.coerceAtMost(max(compact, 30f * d))
    }

    private fun contentH(): Float {
        val m = model ?: return 0f
        return headerH() + m.rows.size * rowH()
    }

    private fun maxScroll(): Float = (contentH() - height).coerceAtLeast(0f)

    private fun clampScroll() {
        scroll = scroll.coerceIn(0f, maxScroll())
    }

    /** Row index at a view-space y, or -1 above the rows / past the end. */
    private fun rowAt(y: Float): Int {
        val m = model ?: return -1
        val top = headerH() - scroll
        if (y < top) return -1
        val index = ((y - top) / rowH()).toInt()
        return if (index in m.rows.indices) index else -1
    }

    private fun boxRect(index: Int): Rect {
        val d = density()
        val top = headerH() - scroll + index * rowH()
        val size = min(rowH() * 0.5f, 20f * d)
        val cy = top + rowH() / 2f
        val left = 12f * d
        return Rect(
            left.toInt(), (cy - size / 2f).toInt(),
            (left + size).toInt(), (cy + size / 2f).toInt(),
        )
    }

    private fun hitIsBox(index: Int, x: Float): Boolean {
        val box = boxRect(index)
        val d = density()
        // A generous band: the tick is the most-used target on this screen and a
        // 20 px box would need pixel accuracy on a cheap panel.
        return x >= box.left - 8f * d && x <= box.right + 8f * d
    }

    // ---- RegionSource -------------------------------------------------------

    private fun regionCount(): Int = model?.rows?.size ?: 0

    override fun regionAt(x: Float, y: Float): Int? {
        val index = rowAt(y)
        return if (index in 0 until regionCount()) index else null
    }

    override fun regionBounds(id: Int): Rect? {
        if (id !in 0 until regionCount()) return null
        val top = headerH() - scroll + id * rowH()
        return Rect(0, top.toInt(), width, (top + rowH()).toInt())
    }

    override fun isRegionClickable(id: Int): Boolean = id in 0 until regionCount()

    // ---- touch --------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val m = model ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                startScroll = scroll
                scrolledSinceDown = false
                val index = rowAt(event.y)
                if (index >= 0) {
                    pressed = index
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (!scrolledSinceDown && kotlin.math.abs(dy) > touchSlop) {
                    scrolledSinceDown = true
                    pressed = -1
                }
                if (scrolledSinceDown) {
                    scroll = (startScroll - dy).coerceIn(0f, maxScroll())
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val index = pressed
                pressed = -1
                invalidate()
                if (scrolledSinceDown) return true
                if (index < 0 || index >= m.rows.size) return true
                val row = m.rows[index]
                if (hitIsBox(index, event.x)) {
                    listener?.onToggle(row.id)
                } else {
                    listener?.onRowClick(row.id)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                pressed = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    // ---- draw ---------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val d = density()
        val rowH = rowH()

        canvas.save()
        // Clip to the View: rows below the fold must not paint over whatever the
        // screen put underneath, which on a short panel is the size controls.
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        if (headerH() > 0f) drawHeader(canvas, m, d)

        val fontPx = (16f * d * fontOf()).coerceAtLeast(13f * d)
            .coerceAtMost(rowH * 0.52f)
        textPaint.textSize = fontPx
        hintPaint.textSize = (fontPx * 0.78f).coerceAtLeast(10f * d)

        var top = headerH() - scroll
        for ((index, row) in m.rows.withIndex()) {
            val rowTop = top + index * rowH
            // Skip rows fully outside the viewport; a long list must not cost
            // per-row work for rows nobody can see.
            if (rowTop + rowH < headerH() || rowTop > height) continue

            if (index == pressed) {
                fillPaint.color = pressBg
                canvas.drawRect(
                    0f, rowTop, width.toFloat(), rowTop + rowH, fillPaint,
                )
            }

            drawTick(canvas, row, index, d)

            val textX = 12f * d + min(rowH * 0.5f, 20f * d) + 12f * d
            val baseline = rowTop + rowH / 2f - (fontPx * 0.36f)

            // Hint on the right, so the text ellipsizes against it rather than
            // running underneath.
            var textRight = width.toFloat() - 12f * d
            if (row.hint.isNotEmpty()) {
                hintPaint.color = mutedColor
                val hintW = hintPaint.measureText(row.hint)
                canvas.drawText(row.hint, textRight - hintW, baseline, hintPaint)
                textRight -= hintW + 10f * d
            }

            // A ticked line is muted with a strike: the wall's job is to show what
            // is left, so done items recede without disappearing.
            textPaint.color = if (row.done) mutedColor else baseColor

            val room = textRight - textX
            if (room > 0f) {
                val shown = ellipsize(row.text, textPaint, room)
                canvas.drawText(shown, textX, baseline, textPaint)
                if (row.done) {
                    strikePaint.color = mutedColor
                    strikePaint.strokeWidth = 1.5f * d
                    val w = textPaint.measureText(shown)
                    val y = rowTop + rowH / 2f
                    canvas.drawLine(textX, y, textX + w, y, strikePaint)
                }
            }
        }

        if (m.rows.isEmpty() && m.emptyText.isNotEmpty()) {
            textPaint.color = mutedColor
            textPaint.textSize = fontPx
            val w = textPaint.measureText(m.emptyText)
            canvas.drawText(
                m.emptyText,
                (width - w) / 2f,
                headerH() + (height - headerH()) / 2f,
                textPaint,
            )
        }

        canvas.restore()
    }

    private fun drawHeader(canvas: Canvas, m: Model, d: Float) {
        val h = headerH()
        textPaint.color = baseColor
        textPaint.textSize = (18f * d * fontOf()).coerceAtLeast(14f * d)
            .coerceAtMost(h * 0.5f)
        var x = 12f * d
        val baseline = h * 0.62f
        canvas.drawText(ellipsize(m.title, textPaint, width * 0.5f), x, baseline, textPaint)
        x += textPaint.measureText(m.title) + 10f * d

        // "2 / 5" plus the task's day, right-aligned on the header band: they are
        // both facts about the whole list, not about a row.
        hintPaint.color = mutedColor
        hintPaint.textSize = (12f * d * fontOf()).coerceAtLeast(10f * d)
        val bits = listOfNotNull(
            m.progress.takeIf { it.isNotEmpty() },
            m.dueLabel.takeIf { it.isNotEmpty() },
        )
        var right = width.toFloat() - 12f * d
        for (bit in bits.asReversed()) {
            val w = hintPaint.measureText(bit)
            canvas.drawText(bit, right - w, baseline, hintPaint)
            right -= w + 12f * d
        }

        // Hairline under the header, so the title reads as a band rather than as
        // the first row.
        fillPaint.color = (mutedColor and 0x00FFFFFF) or (0x22 shl 24)
        canvas.drawRect(0f, h - 1f, width.toFloat(), h, fillPaint)
    }

    private fun drawTick(canvas: Canvas, row: Row, index: Int, d: Float) {
        val box = boxRect(index)
        val r = box.width() / 2f
        val cx = box.exactCenterX()
        val cy = box.exactCenterY()
        val color = if (row.colorIndex >= 0 && dotColors.isNotEmpty()) {
            dotColors[row.colorIndex.mod(dotColors.size)]
        } else {
            accentColor
        }

        if (row.done) {
            fillPaint.color = color
            canvas.drawCircle(cx, cy, r, fillPaint)
            // A tick mark, not a filled square: at 20 px it reads at a glance.
            boxPaint.color = 0xFFF7F5EF.toInt()
            boxPaint.strokeWidth = 2f * d
            boxPaint.style = Paint.Style.STROKE
            val p = android.graphics.Path()
            p.moveTo(cx - r * 0.45f, cy)
            p.lineTo(cx - r * 0.1f, cy + r * 0.35f)
            p.lineTo(cx + r * 0.5f, cy - r * 0.4f)
            canvas.drawPath(p, boxPaint)
        } else {
            boxPaint.color = if (row.colorIndex >= 0) color else mutedColor
            boxPaint.strokeWidth = 1.5f * d
            canvas.drawCircle(cx, cy, r, boxPaint)
        }
    }

    /** Ellipsize without allocating a substring per frame where possible. */
    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ell = "…"
        var hi = text.length
        while (hi > 0 && paint.measureText(text, 0, hi) + paint.measureText(ell) > maxWidth) {
            hi--
        }
        return text.substring(0, hi) + ell
    }
}
