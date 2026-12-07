package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.max
import kotlin.math.min

/**
 * Agenda list for one day, drawn by a traditional View.
 *
 * Compose text is the single most expensive thing on the wall's low-end
 * reference panel: one agenda row measured ~35 ms in a debug build, so an
 * eleven-row day cost ~400 ms per composition — paid on every mode switch and
 * every detail open. The same rows are a few hundred microseconds of
 * `Paint` work here, and the wall never scrolls an agenda anyway: it draws
 * what fits and reports "+N".
 *
 * [setModel] replaces the snapshot; [listener] reports row taps.
 */
class AgendaListView(context: Context) : View(context), RegionSource {

    interface Listener {
        fun onEventClick(occurrence: Occurrence)
    }

    data class Row(
        val label: String,
        val feedIndex: Int,
        val reminder: Boolean,
        /**
         * A scheduled checklist rather than an event.
         *
         * Drawn as a filled square instead of a round dot. Shape, not colour: a
         * task and an event can share a member's colour, and on a 320 dp panel a
         * second palette would be indistinguishable. A square reads at any size
         * and needs no legend for "this is a thing to do, not a thing to attend".
         */
        val task: Boolean = false,
        val occurrence: Occurrence,
        // 时间轨样式 (MONTH_VIEW_DESIGN §8): the time gets its own column in
        // the feed colour, the title its own line, progress/assignee a muted
        // second line. Empty → the row falls back to the one-line [label].
        val time: String = "",
        val title: String = "",
        val sub: String = "",
        // SIDE_PANEL §4 (v1.0): rows arrive PRE-GROUPED by start time. The
        // group's first row carries the time label; every row carries its
        // span of the group's vertical line so the stroke reads as one
        // continuous rail through the group.
        /** Only the group head draws the time text. */
        val showTime: Boolean = true,
        /** This row STARTS a group (line begins mid-row, gap above). */
        val lineTop: Boolean = true,
        /** This row ENDS a group (line stops mid-row, not at the border). */
        val lineBottom: Boolean = true,
        /** 0-based group ordinal, for the §4.5 now-line split. */
        val groupIndex: Int = 0,
        /** §4.6 (v1.1): "→ 09:20" inline after the title; empty = none. */
        val endTime: String = "",
        /** §4.5: this row's group is already over — draws at 55%. */
        val past: Boolean = false,
        // §4.1.1 (v1.2): the group mixes 2+ feeds → the rail goes NEUTRAL
        // (onSurfaceVariant @45%), not a gradient. Judged by feed SOURCE
        // (feedIndex), never by colour value — two same-coloured feeds are
        // still mixed because their sources differ.
        val railNeutral: Boolean = false,
    )

    data class Model(
        /** Rows handed to the renderer; may be fewer than [total]. */
        val rows: List<Row>,
        val total: Int,
        /** Pre-formatted overflow hint, e.g. "+224". */
        val more: String?,
        val fontScale: Float = 1.0f,
        val uiScale: Float = 1.0f,
        /**
         * §4.5 (v1.1): 0-based ordinal of the FIRST group that starts after
         * "now" (产品 2026-12-07: the now-line sits on the GROUP boundary,
         * not a time-proportional interpolation — the timeline is a grouped
         * list, not a scaled axis). Groups with a smaller index draw at 55%.
         * -1 = selected day is not today: no line, no dimming.
         */
        val nowGroupIndex: Int = -1,
    )

    var listener: Listener? = null

    private var model: Model? = null

    // §5.3 (v1.1): a month-grid chip tap lands here — the row gets a 12%
    // primary wash for one second and the list scrolls it into view. The
    // ONLY confirmation; no detail window opens from the grid.
    private var highlightKey: String? = null
    private var highlightUntil = 0L

    /** Scroll [key]'s row into view and wash it for 1s. */
    fun highlight(key: String) {
        val m = model ?: return
        if (key == highlightKey && System.currentTimeMillis() < highlightUntil) return
        highlightKey = key
        highlightUntil = System.currentTimeMillis() + 1000
        val (_, rowH, _) = metrics() ?: return
        m.rows.indexOfFirst { occurrenceKey(it.occurrence) == key }.takeIf { it >= 0 }?.let { i ->
            val top = i * rowH
            scrollY = when {
                top < scrollY -> top
                top + rowH > scrollY + height -> top + rowH - height
                else -> scrollY
            }
        }
        invalidate()
        postInvalidateDelayed(1100)
    }

    private fun occurrenceKey(o: Occurrence): String = o.uid ?: o.localId ?: o.title

    private fun highlightActive(): Boolean =
        highlightKey != null && System.currentTimeMillis() < highlightUntil

    private var baseColor = 0xFF1C1B1F.toInt()
    private var mutedColor = 0xFF6B675E.toInt()
    private var accentColor = 0xFF3E5A4B.toInt()
    /** §4.3 fade bands fade FROM this (the card's surface) to transparent. */
    private var bgColor = 0xFFFFFFFF.toInt()

    private val cellBgPaint = Paint()
    /**
     * Pressed-row wash. A low-alpha accent reads as "held" on both skins and
     * needs no ripple — the low-end tier disables ripples outright.
     */
    private var pressBg = 0x1A3E5A4B
    private var dotColors = intArrayOf()
    /** Facsimile skin: printed rows use a serif, like the grid numerals. */
    private var facsimile = false
    private var serifRegular: android.graphics.Typeface = android.graphics.Typeface.DEFAULT

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }


    fun setPalette(p: GridPalette) {
        baseColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        dotColors = p.dots.toIntArray()
        facsimile = p.facsimile
        serifRegular = android.graphics.Typeface.create(
            android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL,
        )
        textPaint.typeface = if (facsimile) serifRegular else android.graphics.Typeface.DEFAULT
        textPaint.color = baseColor
        ringPaint.color = accentColor
        invalidate()
    }

    /** The card's own surface colour, for the scroll fade bands. */
    fun setBackground(color: Int) {
        bgColor = color
        invalidate()
    }

    fun setModel(model: Model) {
        if (this.model == model) return
        // A different day (or a changed list) starts at the top.
        scrollY = 0f
        this.model = model
        invalidate()
    }

    private fun metrics(): Triple<Float, Float, Int>? {
        val m = model ?: return null
        if (width <= 0 || height <= 0) return null
        val density = resources.displayMetrics.density * m.uiScale
        val textSize = (14f * density * m.fontScale).coerceAtLeast(12f * density)
        // 时间轨行 (MONTH_VIEW_DESIGN §8): a time column, a colour rail, and a
        // two-line block (title + member/progress) — the mock's generous pitch.
        // The floor is the touch target; a 0.85× font setting used to slip
        // under it.
        val minRowH = com.monthbird.app.ui.theme.Touch.minTargetPx(
            resources.displayMetrics.density, m.uiScale,
        )
        val rowH = (56f * density * m.fontScale).coerceAtLeast(minRowH)
        // The list SCROLLS (反馈 2026-12-06): fit is the viewport row count,
        // not a cap on content.
        val fit = (height / rowH).toInt().coerceAtLeast(1)
        return Triple(textSize, rowH, fit)
    }

    /** How much of the row content hides below the fold right now. */
    private fun maxScroll(): Float {
        val m = model ?: return 0f
        val (_, rowH, _) = metrics() ?: return 0f
        return (m.rows.size * rowH - height).coerceAtLeast(0f)
    }

    private var scrollY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
            downY = event.y
            scrollStart = scrollY
            dragged = false
            if (press.onDown(event)) return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                // 反馈 2026-12-06: the agenda scrolls; once the drag wins the
                // gesture it never ends in a row tap.
                // §4.3 (v1.0): the edge resists — up to 24px of overscroll is
                // visible while the finger holds, then snaps back on release.
                // A rubber-band transform is banned (per-frame redraw), but a
                // bounded clamp is one integer that already invalidates.
                val overscroll = 24f * resources.displayMetrics.density
                if (!dragged && maxScroll() > 0f &&
                    kotlin.math.abs(dy) > touchSlop
                ) {
                    dragged = true
                    scrollY = (scrollStart - dy).coerceIn(0f, maxScroll())
                    press.onCancel()
                    invalidate()
                } else if (dragged) {
                    scrollY = when {
                        scrollStart - dy < 0f ->
                            (scrollStart - dy).coerceAtLeast(-overscroll)
                        scrollStart - dy > maxScroll() ->
                            (scrollStart - dy).coerceAtMost(maxScroll() + overscroll)
                        else -> scrollStart - dy
                    }
                    invalidate()
                } else {
                    press.onMove(event)
                }
            }
            MotionEvent.ACTION_UP -> {
                // §4.3: the rebound is a SNAP to the bound, no animator —
                // same SPEED-tier philosophy as the panel width itself.
                if (scrollY < 0f || scrollY > maxScroll()) {
                    scrollY = scrollY.coerceIn(0f, maxScroll())
                    invalidate()
                }
                if (!dragged && press.onUp(event, touchSlop.toFloat())) {
                    val index = regionAt(0f, event.y)
                    val row = index?.let { model?.rows?.getOrNull(it) }
                    if (row != null) listener?.onEventClick(row.occurrence)
                    performClick()
                }
                dragged = false
            }
            MotionEvent.ACTION_CANCEL -> {
                press.onCancel()
                dragged = false
            }
        }
        return true
    }

    // ---- region geometry (touch + press highlight) --------------------------

    override fun regionAt(x: Float, y: Float): Int? {
        val (_, rowH, _) = metrics() ?: return null
        val index = ((y + scrollY) / rowH).toInt()
        return if (index in 0 until (model?.rows?.size ?: 0)) index else null
    }

    override fun regionBounds(id: Int): Rect? {
        val (_, rowH, _) = metrics() ?: return null
        return Rect(0, (id * rowH).toInt(), width, ((id + 1) * rowH).toInt())
    }

    override fun isRegionClickable(id: Int): Boolean = id in 0 until (model?.rows?.size ?: 0)

    private val press = RegionPressTracker(this, this)

    private val touchSlop =
        android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var scrollStart = 0f
    private var dragged = false

    override fun onDetachedFromWindow() {
        press.onCancel()
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val (textSize, rowH, _) = metrics() ?: return
        val density = resources.displayMetrics.density * m.uiScale
        scrollY = scrollY.coerceIn(0f, maxScroll())
        // 反馈 2026-12-06: rows slide under the card header — clip at this
        // View's own top edge (the AndroidView host does not clip).
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.save()
        canvas.translate(0f, -scrollY)
        textPaint.textSize = textSize
        textPaint.color = baseColor

        val left = 4f * density
        val right = width - 4f * density
        // 时间轨几何 (§8): time column, colour rail, two-line text block.
        val timePaint = textPaint
        val timeCol = textSize * 3.4f
        // §4: time column, then the group line (3px) 12px to its right.
        val railX = left + timeCol + 12f * density
        val textX = railX + 3f * density + 8f * density
        val subSize = textSize * 0.85f

        // An empty day is a normal state, not a failed render — but a blank band
        // looks like one. Say so, with the same phrase the wall's Compose list
        // uses, so the remote frame is not the one place a blank day is
        // ambiguous.
        if (m.rows.isEmpty()) {
            textPaint.color = mutedColor
            val baseline = rowH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(
                resources.getString(com.monthbird.app.R.string.no_events),
                left,
                baseline,
                textPaint,
            )
            canvas.restore()
            return
        }

        // §5.3 highlight wash: a 12% primary band behind the tapped chip's
        // row, drawn before the row content like the press wash.
        val hlActive = highlightActive()
        val hlRow = if (hlActive) {
            m.rows.indexOfFirst { occurrenceKey(it.occurrence) == highlightKey }
        } else -1
        // §4.5: groups before the now-group sit at 55% (线上方透明度 55%).
        val dimPaintAlpha = (255 * 0.55f).toInt()
        var nowLineY = -1f
        if (m.nowGroupIndex >= 0) {
            val first = m.rows.indexOfFirst { it.groupIndex == m.nowGroupIndex }
            nowLineY = if (first >= 0) first * rowH else m.rows.size * rowH
        }
        for ((i, row) in m.rows.withIndex()) {
            val rowTop = i * rowH
            val centerY = rowTop + rowH / 2f
            val dimmed = row.past
            // Pressed-row wash: same rectangle the tracker invalidates, so a
            // slide-off only repaints this band rather than the whole list.
            if (press.isPressed(i) || i == hlRow) {
                cellBgPaint.color = pressBg
                canvas.drawRect(0f, rowTop, width.toFloat(), rowTop + rowH, cellBgPaint)
            }
            val feed =
                if (dotColors.isEmpty()) accentColor
                else dotColors[row.feedIndex.mod(dotColors.size)]
            var textRight = right
            if (row.reminder) {
                // A small accent ring is the classic-View stand-in for the bell:
                // visible at a glance, no icon font, no extra layout pass.
                val ringR = textSize * 0.28f
                ringPaint.strokeWidth = (1.4f * density).coerceAtLeast(1f)
                ringPaint.color = accentColor
                if (dimmed) ringPaint.alpha = dimPaintAlpha
                canvas.drawCircle(right - ringR, centerY, ringR, ringPaint)
                ringPaint.alpha = 255
                textRight = right - ringR * 3f
            }
            if (row.title.isNotEmpty()) {
                // §4: the time label is a group COORDINATE, muted, drawn once
                // per group — nine identical "18:00"s made the eye compare
                // rows instead of reading them. The feed colour moved to the
                // line, where grouping is visible.
                if (row.showTime) {
                    timePaint.typeface = android.graphics.Typeface.DEFAULT_BOLD
                    timePaint.color = mutedColor
                    if (dimmed) timePaint.alpha = dimPaintAlpha
                    val timeBaseline = rowTop + rowH / 2f -
                        (timePaint.descent() + timePaint.ascent()) / 2f
                    canvas.drawText(row.time, left, timeBaseline, timePaint)
                    timePaint.alpha = 255
                }
                // The group's vertical line: 3px, rounded, feed colour of the
                // group head, drawn as one segment spanning this row's part
                // of the group — mid-row ends leave the §4 group gap.
                // §4.1.1 (v1.2): mixed-feed groups draw the rail in muted
                // @45% instead of any feed colour — no gradient, ever.
                dotPaint.color = if (row.railNeutral) mutedColor else feed
                if (row.railNeutral) {
                    // 45% neutral; a past group stacks the §4.5 55% on top.
                    dotPaint.alpha =
                        (255 * 45 / 100).let { if (dimmed) it * 55 / 100 else it }
                } else if (dimmed) dotPaint.alpha = dimPaintAlpha
                val lineL = railX
                val lineR = railX + 3f * density
                val lineT = rowTop + if (row.lineTop) rowH * 0.2f else 0f
                val lineB = rowTop + if (row.lineBottom) rowH * 0.8f else rowH
                canvas.drawRoundRect(
                    lineL, lineT, lineR, lineB,
                    1.5f * density, 1.5f * density, dotPaint,
                )
                dotPaint.alpha = 255
                val titleBaseline = rowTop + textSize * 1.25f
                textPaint.typeface = if (facsimile) serifRegular else android.graphics.Typeface.DEFAULT
                textPaint.color = baseColor
                if (dimmed) textPaint.alpha = dimPaintAlpha
                // §4.6 (v1.1): the end time rides IN the title line —
                // "→ 09:20" at the sub size, muted, never a second row.
                val endTag = if (row.endTime.isNotEmpty()) "\u2192 " + row.endTime else ""
                val endSize = subSize
                val endW = if (endTag.isNotEmpty()) {
                    textPaint.textSize = endSize
                    textPaint.measureText(endTag) + 6f * density
                } else 0f
                textPaint.textSize = textSize
                val titleW = drawEllipsized(
                    canvas, row.title, textX, titleBaseline,
                    (textRight - textX - endW).coerceAtLeast(0f),
                )
                if (endTag.isNotEmpty()) {
                    textPaint.textSize = endSize
                    textPaint.color = mutedColor
                    canvas.drawText(endTag, textX + titleW + 6f * density, titleBaseline, textPaint)
                    textPaint.textSize = textSize
                }
                if (row.sub.isNotEmpty()) {
                    textPaint.textSize = subSize
                    textPaint.color = mutedColor
                    drawEllipsized(
                        canvas, row.sub, textX, rowTop + textSize * 1.25f + subSize * 1.2f,
                        textRight - textX,
                    )
                    textPaint.textSize = textSize
                }
                textPaint.alpha = 255
            } else {
                // One-line fallback (callers that only supply label).
                textPaint.color = baseColor
                if (dimmed) textPaint.alpha = dimPaintAlpha
                val baseline = centerY - (textPaint.descent() + textPaint.ascent()) / 2f
                drawEllipsized(canvas, row.label, textX, baseline, textRight - textX)
                textPaint.alpha = 255
            }
        }
        // §4.5 (v1.1): the now-line — 1px across the event column at the
        // past/future GROUP boundary (产品口径 2026-12-07), Ø6 primary dot on
        // the left end. Drawn in content space so it scrolls with the day.
        if (nowLineY >= 0f) {
            ringPaint.style = Paint.Style.FILL
            ringPaint.color = accentColor
            canvas.drawRect(railX, nowLineY, right, nowLineY + density, ringPaint)
            canvas.drawCircle(railX + 3f * density, nowLineY, 3f * density, ringPaint)
            ringPaint.style = Paint.Style.STROKE
        }
        canvas.restore()
        // §4.4 (v1.1): the sticky time label — CONDITIONAL render. Only when
        // the viewport-top group's own label has scrolled out of view; a
        // 26px CARD-solid band with a 1px 20% bottom rule, no shadow, no
        // animation. Replaced when the next group's head reaches the pin.
        if (scrollY > 0f) {
            var pinned: AgendaListView.Row? = null
            var headIdx = -1
            for ((i, row) in m.rows.withIndex()) {
                if (row.showTime) {
                    if (i * rowH <= scrollY) {
                        pinned = row
                        headIdx = i
                    } else break
                }
            }
            if (pinned != null && headIdx >= 0) {
                val pinH = 26f * density
                val bgPaint = cellBgPaint
                bgPaint.color = bgColor
                canvas.drawRect(0f, 0f, width.toFloat(), pinH, bgPaint)
                bgPaint.color = (mutedColor and 0x00FFFFFF) or (0x33 shl 24)
                canvas.drawRect(0f, pinH - density, width.toFloat(), pinH, bgPaint)
                timePaint.typeface = android.graphics.Typeface.DEFAULT_BOLD
                timePaint.color = mutedColor
                timePaint.textSize = textSize
                val baseline = pinH / 2f - (timePaint.descent() + timePaint.ascent()) / 2f
                canvas.drawText(pinned.time, left, baseline, timePaint)
            }
        }
        // §4.3: 8px fade bands top and bottom — surface colour fading to
        // transparent, two gradient rects drawn AFTER the restore so they pin
        // to the viewport, not the scrolled content. Paint, not blur.
        if (m.rows.isNotEmpty() && (scrollY > 0f || scrollY < maxScroll())) {
            val fade = 8f * density
            val topOnly = scrollY <= 0f
            val bottomOnly = scrollY >= maxScroll()
            val grad = android.graphics.LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(bgColor, bgColor and 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            val fadePaint = Paint()
            if (!topOnly) {
                val g = android.graphics.LinearGradient(
                    0f, 0f, 0f, fade,
                    bgColor, bgColor and 0x00FFFFFF,
                    android.graphics.Shader.TileMode.CLAMP,
                )
                fadePaint.shader = g
                canvas.drawRect(0f, 0f, width.toFloat(), fade, fadePaint)
            }
            if (!bottomOnly) {
                val g = android.graphics.LinearGradient(
                    0f, height.toFloat(), 0f, height - fade,
                    bgColor, bgColor and 0x00FFFFFF,
                    android.graphics.Shader.TileMode.CLAMP,
                )
                fadePaint.shader = g
                canvas.drawRect(0f, height - fade, width.toFloat(), height.toFloat(), fadePaint)
            }
        }
    }

    /** Draw one line, ellipsized at [maxWidth]; returns the DRAWN width. */
    private fun drawEllipsized(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        maxWidth: Float,
    ): Float {
        if (maxWidth <= 0f) return 0f
        if (textPaint.measureText(text) <= maxWidth) {
            canvas.drawText(text, x, baseline, textPaint)
            return textPaint.measureText(text)
        }
        val ellipsis = "\u2026"
        val chars = textPaint.breakText(text, true, maxWidth - textPaint.measureText(ellipsis), null)
        if (chars > 0) canvas.drawText(text, 0, chars, x, baseline, textPaint)
        canvas.drawText(ellipsis, x + textPaint.measureText(text, 0, chars), baseline, textPaint)
        return textPaint.measureText(text, 0, chars) + textPaint.measureText(ellipsis)
    }
}
