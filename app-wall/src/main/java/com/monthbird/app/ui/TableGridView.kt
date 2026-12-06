package com.monthbird.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.monthbird.app.PerfTrace
import com.monthbird.app.hub.render.TableLayout
import com.monthbird.app.table.Cell
import com.monthbird.app.table.Table
import com.monthbird.app.ui.theme.GridPalette
import kotlin.math.abs

/**
 * A table on the wall: timetable, meal plan, chore chart.
 *
 * This is the sibling of [MonthGridView] and shares its structure — one
 * traditional View, one `onDraw`, geometry from a pure `:hub` object, regions
 * from [RegionSource] — but not its model. The difference is the product idea:
 *
 *  - a **month cell is a projection**. It points at a date, and tapping it asks
 *    for *something else* (the agenda). An empty day is a day with nothing on.
 *  - a **table cell is the content**. It holds its own text, and tapping it
 *    edits *that cell*. An empty cell is a cell the household has not filled in,
 *    and it is still a cell you can write in.
 *
 * That is why there is a `Listener.onCellTap(row, col)` where the month grid has
 * `onDaySelected(day)`, and why nothing here knows about occurrences, feeds or
 * dates. A table has one job: show the cells you typed, and let you type.
 */
class TableGridView(context: Context) : View(context), RegionSource {

    interface Listener {
        /** A data cell was tapped; the editor opens on it. */
        fun onCellTap(row: Int, col: Int)
    }

    /**
     * Everything this view draws.
     *
     * [todayCol] and [todayRow] are resolved by the caller rather than read from
     * a clock here: a timetable's "now" is a weekday column, a meal plan's is a
     * meal row, and the View should not decide which kind of table it has. -1
     * means "this axis has no now".
     */
    data class Model(
        val table: Table,
        val todayCol: Int = -1,
        val todayRow: Int = -1,
        val fontScale: Float = 1f,
        val uiScale: Float = 1f,
        /** False for a viewer: no press feedback, no tap. */
        val editable: Boolean = true,
        /** Shown when the table has no cells at all. */
        val emptyText: String = "",
    )

    var listener: Listener? = null

    private var model: Model? = null
    private var palette: GridPalette = DUMMY_PALETTE

    // TextPaint, not Paint: TextUtils.ellipsize takes a TextPaint, and sizing
    // the cell text to the cell without ellipsizing it is how a long entry
    // overflows into its neighbour.
    private val textPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
    }
    private val headerPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val boldFace = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val serifBoldFace = Typeface.create(Typeface.SERIF, Typeface.BOLD)

    private var facsimile = false
    private var cellBg = 0
    private var pressBg = 0
    private var todayBg = 0
    private var textColor = 0
    private var mutedColor = 0
    private var accentColor = 0
    private var ruleColor = 0

    private fun metrics(): TableLayout.Metrics? {
        val m = model ?: return null
        val t = m.table
        return TableLayout.measure(
            widthPx = width,
            heightPx = height,
            rows = t.rowCount(),
            cols = t.colCount(),
            densityPx = resources.displayMetrics.density,
            uiScale = m.uiScale,
            fontScale = m.fontScale,
        )
    }

    /** Distance the table is scrolled up when it is taller than the view. */
    private var scroll = 0f

    private fun maxScroll(met: TableLayout.Metrics): Float =
        (met.totalH - height).coerceAtLeast(0f)

    fun setPalette(p: GridPalette) {
        palette = p
        cellBg = p.paper
        pressBg = (p.accent and 0x00FFFFFF) or (0x18 shl 24)
        todayBg = p.todayBg
        textColor = p.text
        mutedColor = p.muted
        accentColor = p.accent
        ruleColor = p.outline
        facsimile = p.facsimile
        invalidate()
    }

    private var lastDrawnTable: Table? = null

    fun setModel(model: Model) {
        if (this.model == model) return
        val previous = this.model?.table
        this.model = model
        // A different table restarts at the top: keeping a scroll offset from a
        // longer table would leave the new one part-way down for no reason the
        // user can see. An edit to the same table keeps the offset, because the
        // cell being typed in may be the one off-screen.
        if (previous == null || model.table.id != previous.id) scroll = 0f
        if (model.table != lastDrawnTable) PerfTrace.start("table-draw")
        invalidate()
        a11yHelper.invalidateRoot()
    }

    // ---- geometry helpers ---------------------------------------------------

    private fun viewRect(cell: TableLayout.Cell): Rect = Rect(
        cell.left.toInt(),
        (cell.top - scroll).toInt(),
        (cell.left + cell.width).toInt(),
        (cell.top - scroll + cell.height).toInt(),
    )

    override fun regionAt(x: Float, y: Float): Int? {
        val m = model ?: return null
        val met = metrics() ?: return null
        // The hit test runs in table space, so it has to add the scroll back.
        val hit = met.cellAt(x, y + scroll) ?: return null
        if (hit.row < 0 || hit.col < 0) return null
        return hit.row * m.table.colCount() + hit.col
    }

    override fun regionBounds(id: Int): Rect? {
        val m = model ?: return null
        val met = metrics() ?: return null
        val cols = m.table.colCount()
        val cell = met.cellRect(id / cols, id % cols) ?: return null
        return viewRect(cell)
    }

    override fun isRegionClickable(id: Int): Boolean = model?.editable == true

    private val a11yHelper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int =
            regionAt(x, y) ?: HOST_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            val m = model ?: return
            for (row in 0 until m.table.rowCount()) {
                for (col in 0 until m.table.colCount()) {
                    virtualViewIds.add(row * m.table.colCount() + col)
                }
            }
        }

        override fun onPopulateNodeForVirtualView(
            id: Int,
            node: AccessibilityNodeInfoCompat,
        ) {
            val m = model
            val bounds = regionBounds(id)
            if (m == null || bounds == null) {
                node.contentDescription = ""
                node.setBoundsInParent(Rect())
                return
            }
            val cols = m.table.colCount()
            val row = id / cols
            val col = id % cols
            val text = m.table.cells[com.monthbird.app.table.CellKey(row, col)]?.text.orEmpty()
            // The cell's *address* as well as its text: "周二, 第2节, 数学". A
            // TalkBack user needs the row and column to know where they are, and
            // an empty cell says only its address — which is still useful.
            node.contentDescription = listOf(
                m.table.colLabel(col),
                m.table.rowLabel(row),
                text,
            ).filter { it.isNotBlank() }.joinToString(", ")
            node.className = "android.widget.Button"
            node.isClickable = m.editable
            node.isFocusable = m.editable
            node.setBoundsInParent(bounds)
            if (m.editable) node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(
            id: Int,
            action: Int,
            arguments: android.os.Bundle?,
        ): Boolean {
            val m = model ?: return false
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK && m.editable) {
                val cols = m.table.colCount()
                listener?.onCellTap(id / cols, id % cols)
                return true
            }
            return false
        }
    }

    init {
        ViewCompat.setAccessibilityDelegate(this, a11yHelper)
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    // ---- drawing ------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val drawT0 = android.os.SystemClock.uptimeMillis()
        val m = model ?: return
        val met = metrics() ?: return
        val t = m.table
        val fresh = t !== lastDrawnTable
        if (fresh) {
            lastDrawnTable = t
            PerfTrace.end("table-draw")
            com.monthbird.app.perf.PerfBaseline.onFrameDrawn()
            // The mode switch into a table is measured by the same mark the
            // month/week switch uses: from the finger-down on the status bar to
            // the first table frame.
            com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("mode")
        }

        val sx = TableLayout.horizontalOffset(met, width)
        // Vertical centring only when the table fits; when it scrolls, the top
        // of the table is the top of the content.
        val sy = if (maxScroll(met) > 0f) 0f else TableLayout.verticalOffset(met, height)
        canvas.save()
        // Clip to the View. A table taller than its slot scrolls (see
        // maxScroll), but a View measured smaller than its minimum row height —
        // which is what a 320 dp panel does to an eight-period timetable —
        // would otherwise paint over the size controls below it. The clip is
        // the View's own bounds, so it cannot hide anything a scroll could
        // reach.
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.translate(sx, sy - scroll)

        // Header row tint, drawn under everything: the weekday strip of a
        // timetable and the meal names of a meal plan are labels, and a wash
        // says so without a second font weight.
        fillPaint.color = todayBg
        canvas.drawRect(
            met.gridLeft, met.gridTop - met.headerH,
            met.gridLeft + met.cellW * met.cols, met.gridTop,
            fillPaint,
        )

        // Rules first so text sits on top. One rect outline per cell would be
        // 4x the draw calls of two runs of lines, and on a 1 GB panel the count
        // is the cost.
        rulePaint.color = ruleColor
        rulePaint.strokeWidth = if (facsimile) 1.5f else 1f
        val bottom = met.gridTop + met.cellH * met.rows
        for (r in 0..met.rows) {
            val y = met.gridTop + r * met.cellH
            canvas.drawLine(0f, y, met.gridLeft + met.cellW * met.cols, y, rulePaint)
        }
        for (c in 0..met.cols) {
            val x = met.gridLeft + c * met.cellW
            canvas.drawLine(x, met.gridTop - met.headerH, x, bottom, rulePaint)
        }
        canvas.drawLine(0f, met.gridTop - met.headerH, 0f, bottom, rulePaint)
        canvas.drawLine(
            met.gridLeft - 1f, met.gridTop - met.headerH,
            met.gridLeft - 1f, bottom, rulePaint,
        )

        // Today's column: a wash under the data cells plus brackets at both
        // edges, so "it is Friday, this is today's lessons" is visible across
        // the room. The wash alone was invisible on the classic palette (a
        // near-white tint on near-white paper); the edge marks are what carry
        // the signal on a low-contrast skin.
        if (m.todayCol in 0 until met.cols) {
            val left = met.gridLeft + m.todayCol * met.cellW
            val right = left + met.cellW
            fillPaint.color = (accentColor and 0x00FFFFFF) or (0x1C shl 24)
            canvas.drawRect(left, met.gridTop, right, bottom, fillPaint)
            rulePaint.color = accentColor
            rulePaint.strokeWidth = 2.5f
            canvas.drawLine(left, met.gridTop - met.headerH, left, bottom, rulePaint)
            canvas.drawLine(right, met.gridTop - met.headerH, right, bottom, rulePaint)
            rulePaint.color = ruleColor
            rulePaint.strokeWidth = if (facsimile) 1.5f else 1f
        }

        // Column headers.
        headerPaint.textSize = met.labelTextPx
        headerPaint.typeface = if (facsimile) serifBoldFace else boldFace
        headerPaint.color = if (m.todayCol >= 0) accentColor else textColor
        for (c in 0 until met.cols) {
            val cx = met.gridLeft + c * met.cellW + met.cellW / 2f
            val cy = met.gridTop - met.headerH / 2f + met.labelTextPx * 0.36f
            val label = TextUtils.ellipsize(
                t.colLabel(c), headerPaint, met.cellW - 4f, TextUtils.TruncateAt.END
            )
            canvas.drawText(label, 0, label.length, cx, cy, headerPaint)
        }

        // Row labels.
        labelPaint.textSize = met.labelTextPx
        labelPaint.typeface = if (facsimile) serifBoldFace else Typeface.DEFAULT
        labelPaint.color = if (m.todayRow >= 0) accentColor else mutedColor
        for (r in 0 until met.rows) {
            val cy = met.gridTop + r * met.cellH + met.cellH / 2f + met.labelTextPx * 0.36f
            val label = TextUtils.ellipsize(
                t.rowLabel(r), labelPaint, met.labelW - 6f, TextUtils.TruncateAt.END
            )
            canvas.drawText(label, 0, label.length, met.labelW - 6f, cy, labelPaint)
        }

        // Data cells.
        textPaint.textSize = met.textPx
        textPaint.typeface = if (facsimile) Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        else Typeface.DEFAULT
        for (r in 0 until met.rows) {
            for (c in 0 until met.cols) {
                val id = r * met.cols + c
                val rect = met.cellRect(r, c) ?: continue
                if (press.isPressed(id)) {
                    fillPaint.color = pressBg
                    canvas.drawRect(
                        rect.left + 1f, rect.top + 1f,
                        rect.left + rect.width - 1f, rect.top + rect.height - 1f,
                        fillPaint,
                    )
                }
                val cell = t.cells[com.monthbird.app.table.CellKey(r, c)] ?: continue
                if (cell.colorIndex >= 0 && palette.dots.isNotEmpty()) {
                    // A coloured cell paints a bar down its left edge rather than
                    // a fill: the text stays at full contrast, and a row of
                    // colour still reads as a group.
                    fillPaint.color = palette.dots[cell.colorIndex.mod(palette.dots.size)]
                    canvas.drawRect(
                        rect.left + 2f, rect.top + 3f,
                        rect.left + 2f + met.cellW * 0.05f, rect.top + rect.height - 3f,
                        fillPaint,
                    )
                }
                if (cell.text.isEmpty()) continue
                textPaint.color = textColor
                val maxW = rect.width - met.cellW * TableLayout.CELL_PAD_OF_CELL * 2f
                val shown = TextUtils.ellipsize(
                    cell.text, textPaint, maxW, TextUtils.TruncateAt.END
                )
                canvas.drawText(
                    shown, 0, shown.length,
                    rect.left + rect.width / 2f,
                    rect.top + rect.height / 2f + met.textPx * 0.36f,
                    textPaint,
                )
            }
        }

        // An all-empty table is not a broken render: say so rather than showing
        // a grid of nothing. Drawn as an overlay with a paper backdrop, not as
        // text sitting in one cell — centred on the grid it straddles the rules,
        // which is what makes it read as a note about the table rather than as
        // the contents of whichever cell happens to be in the middle.
        if (t.cells.isEmpty() && m.emptyText.isNotEmpty()) {
            textPaint.color = mutedColor
            textPaint.textSize = met.textPx
            val text = TextUtils.ellipsize(
                m.emptyText, textPaint, width * 0.7f, TextUtils.TruncateAt.END
            )
            // Centred in the *visible* slot, not in the whole table: an empty
            // 8-row timetable scrolls, and a note pinned to the table's middle
            // scrolled away with it, so the part of the grid on screen looked
            // like an empty table with no explanation.
            val cx = met.gridLeft + met.cellW * met.cols / 2f
            val cy = scroll + height / 2f
            val halfW = textPaint.measureText(text.toString()) / 2f + met.textPx
            val halfH = met.textPx * 0.9f
            fillPaint.color = palette.paper
            canvas.drawRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH, fillPaint)
            canvas.drawText(
                text, 0, text.length, cx, cy + met.textPx * 0.36f, textPaint,
            )
        }

        canvas.restore()
        if (fresh) {
            PerfTrace.mark(
                "table-onDraw ${android.os.SystemClock.uptimeMillis() - drawT0}ms"
            )
        }
    }

    // ---- touch --------------------------------------------------------------

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startScroll = 0f
    private var dragged = false
    private val press = RegionPressTracker(this, this)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                startScroll = scroll
                dragged = false
                press.onDown(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                val met = metrics()
                // A table taller than its view scrolls with the finger; a shorter
                // one has nothing to scroll and leaves the gesture to the press
                // tracker.
                if (met != null && maxScroll(met) > 0f &&
                    (abs(dy) > touchSlop || abs(event.x - downX) > touchSlop)
                ) {
                    dragged = true
                    press.onCancel()
                    scroll = (startScroll - dy).coerceIn(0f, maxScroll(met))
                    invalidate()
                } else {
                    press.onMove(event)
                }
            }
            MotionEvent.ACTION_UP -> {
                val tapped = press.onUp(event, touchSlop.toFloat())
                if (tapped && !dragged) {
                    regionAt(event.x, event.y)?.let { id ->
                        val cols = model?.table?.colCount() ?: return@let
                        if (id >= 0) {
                            listener?.onCellTap(id / cols, id % cols)
                            a11yHelper.sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
                        }
                    }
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

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        a11yHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        a11yHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        a11yHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private companion object {
        val DUMMY_PALETTE = GridPalette(
            selectedBg = 0, todayBg = 0, onFill = 0,
            text = 0, accent = 0, muted = 0,
            dots = emptyList(), paper = -1, outline = 0, dim = 0, todayStroke = 0,
        )
    }
}
