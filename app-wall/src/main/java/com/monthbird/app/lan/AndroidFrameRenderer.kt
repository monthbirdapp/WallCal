package com.monthbird.app.lan

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.monthbird.app.hub.render.FrameOutcome
import com.monthbird.app.hub.render.FrameRenderer
import com.monthbird.app.hub.render.PaletteQuantizer
import com.monthbird.app.hub.render.Palettes
import com.monthbird.app.hub.render.RenderFailure
import com.monthbird.app.hub.render.RenderedFrame
import com.monthbird.app.hub.render.RleEncoder
import com.monthbird.app.ui.MonthModelBuilder
import com.monthbird.app.ui.OffscreenRender
import com.monthbird.app.ui.WallPanelView
import com.monthbird.app.ui.WallSnapshot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Serves `/render` by drawing the wall's own month grid offscreen.
 *
 * This is the payoff of the headless-render design: the frame comes from
 * `MonthGridView.onDraw` — the same code the panel runs, with the same palette,
 * the same `MonthGridLayout` geometry and the same fonts. A client showing this
 * image is showing the wall, not an approximation of it. Compare that with a
 * second rasteriser: every difference between the two would be a bug nobody
 * would notice until a customer compared a photo of the wall with the preview.
 *
 * Two constraints shape the implementation:
 *
 *  - **`View` work belongs on the main thread.** Measure, layout and draw touch
 *    internal state that is not thread-safe, so this class marshals onto the
 *    looper and blocks the calling network thread. A few milliseconds of
 *    request-thread blocking is the correct trade; touching a `View` from a
 *    pool thread is a crash waiting for a slow day.
 *  - **The snapshot may be absent.** Before the wall composes (headless hub,
 *    or the first second after boot) there is nothing to draw, and inventing a
 *    default month would show a remote panel a calendar the wall never
 *    displayed. [RenderFailure.Unavailable] says exactly that.
 */
class AndroidFrameRenderer(private val context: Context) : FrameRenderer {

    private val main = Handler(Looper.getMainLooper())

    override val formats: Set<String> = setOf("png", "rle")

    /**
     * The panel this device is rendering for.
     *
     * Read from the window manager's current configuration rather than from a
     * stored setting, so a device whose resolution was changed (the wall's own
     * display-size picker does this) answers with what it is showing now.
     */
    override val defaultSize: Pair<Int, Int>?
        get() = context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    /**
     * Discrete-pigment palettes are supported; `null` means "leave the colours
     * alone" for CFA and true-pigment panels.
     *
     * Anything not in [Palettes.BY_ID] is refused rather than approximated: a
     * typo in a palette name that silently produced a mono image would be blamed
     * on the panel.
     */
    override fun supports(palette: String?): Boolean =
        palette == null || Palettes.BY_ID.containsKey(palette.lowercase())

    override fun render(
        widthPx: Int,
        heightPx: Int,
        palette: String?,
        format: String,
    ): FrameOutcome {
        val colors = palette?.let { Palettes.BY_ID[it.lowercase()] }
        if (format !in formats) {
            return FrameOutcome.Failed(
                RenderFailure.BadRequest("format '$format' is not supported")
            )
        }
        val snapshot = WallSnapshot.forRendering()
        // Remember the space this frame is in, so a following /tap resolves
        // against the same geometry the client measured its coordinates on.
        WallSnapshot.lastRenderSize = widthPx to heightPx

        // Do the View work on the main thread. Quantisation and encoding happen
        // on the same thread because they need the pixels, which are only valid
        // before the bitmap is recycled.
        var failure: RenderFailure? = null
        var bytes: ByteArray? = null
        var contentType = "image/png"
        val latch = CountDownLatch(1)
        val posted = main.post {
            var bitmap: Bitmap? = null
            try {
                // The whole wall, not just the grid: status bar, month title,
                // weekday row, grid and the day's agenda. This was a bare
                // MonthGridView, which is one component of the wall — a remote
                // panel saw a grid with no date and no events beside it, so
                // "the remote frame is the wall's own frame" was a claim the
                // code did not support. See WallPanelView for the boundary.
                val twoPane = (widthPx / context.resources.displayMetrics.density) >= 960f
                val view = WallPanelView(context).apply {
                    setModel(
                        WallPanelView.Model(
                            month = snapshot.model,
                            palette = snapshot.palette,
                            // The drawn day's events, derived from the same model
                            // the grid is about to draw, so the ring and the list
                            // cannot disagree.
                            selectedDayEvents = snapshot.selectedDayEvents(),
                            today = snapshot.today,
                            weekStart = snapshot.weekStart,
                            prefs = snapshot.prefs,
                            twoPane = twoPane,
                            fontScale = snapshot.model.fontScale,
                            uiScale = snapshot.model.uiScale,
                            remindMark = context.getString(
                                com.monthbird.app.R.string.checklist_remind_mark
                            ),
                            // Set only in table mode: the frame is then the
                            // table and nothing else.
                            table = snapshot.table?.let { t ->
                                com.monthbird.app.ui.TableGridView.Model(
                                    table = t,
                                    todayCol = com.monthbird.app.ui.tableNowCol(t),
                                    todayRow = com.monthbird.app.ui.tableNowRow(t),
                                    fontScale = snapshot.model.fontScale,
                                    uiScale = snapshot.model.uiScale,
                                    emptyText = context.getString(
                                        com.monthbird.app.R.string.table_empty
                                    ),
                                    editable = false,
                                )
                            },
                            // Same rule for a list: the frame is the list and
                            // nothing else, and the label logic (a list with a
                            // day is a task) is decided by the domain, not here.
                            checklist = snapshot.checklist?.let { list ->
                                com.monthbird.app.ui.ChecklistView.Model(
                                    title = list.title,
                                    rows = list.items.map { item ->
                                        com.monthbird.app.ui.ChecklistView.Row(
                                            id = item.id,
                                            text = item.text,
                                            done = item.done,
                                            hint = item.due?.toString().orEmpty(),
                                            colorIndex = item.colorIndex,
                                        )
                                    },
                                    progress = list.progress,
                                    dueLabel = list.due?.toString().orEmpty(),
                                    closed = list.done,
                                    emptyText = context.getString(
                                        com.monthbird.app.R.string.checklist_empty
                                    ),
                                    fontScale = snapshot.model.fontScale,
                                    uiScale = snapshot.model.uiScale,
                                )
                            },
                        )
                    )
                }
                bitmap = OffscreenRender.toBitmap(view, widthPx, heightPx)
                val frame = bitmap
                if (frame == null) {
                    failure = RenderFailure.BadRequest("cannot render ${widthPx}x$heightPx")
                } else {
                    val pixels = IntArray(widthPx * heightPx)
                    frame.getPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
                    when {
                        // Indexed output: quantise first, then pick a container.
                        colors != null -> {
                            val indices = PaletteQuantizer.quantize(
                                pixels, widthPx, heightPx, colors,
                            )
                            if (format == "rle") {
                                bytes = RleEncoder.encode(indices, widthPx, heightPx, colors)
                                contentType = "application/vnd.monthbird.rle"
                            } else {
                                bytes = indexedPng(indices, widthPx, heightPx, colors)
                                contentType = "image/png"
                            }
                        }
                        else -> {
                            bytes = OffscreenRender.png(frame)
                            contentType = "image/png"
                        }
                    }
                }
            } catch (t: Throwable) {
                failure = RenderFailure.Unavailable(t.message ?: "render failed")
            } finally {
                bitmap?.recycle()
                latch.countDown()
            }
        }
        if (!posted) {
            return FrameOutcome.Failed(RenderFailure.Unavailable("main thread is shutting down"))
        }
        // 20 s is far beyond a month-grid draw (single-digit ms on the reference
        // panel). Reaching it means the looper is wedged, which is a real
        // problem to report rather than to wait out.
        if (!latch.await(20, TimeUnit.SECONDS)) {
            return FrameOutcome.Failed(RenderFailure.Unavailable("main thread did not respond"))
        }

        failure?.let { return FrameOutcome.Failed(it) }
        val out = bytes
            ?: return FrameOutcome.Failed(RenderFailure.Unavailable("no frame produced"))
        // Through WallSnapshot, not the month builder: in table mode the frame
        // identity is the table's, and a month-derived scene would tell a client
        // that editing Tuesday changed nothing — so its /tap would be accepted
        // against a frame it is not looking at.
        val scene = WallSnapshot.contentKey()
        return FrameOutcome.Ok(
            RenderedFrame(
                bytes = out,
                contentType = contentType,
                // Cache identity: everything that changes the bytes.
                cacheKey = "$scene@${widthPx}x$heightPx/${palette ?: "rgb"}/$format",
                // Display identity: what a following /tap must quote back. It
                // excludes size, palette and format on purpose — two panels at
                // different resolutions are looking at the same moment of the
                // same wall, and a tap from either must be accepted.
                sceneGen = scene,
            )
        )
    }

    /** Read by the route on every request; it belongs in the cache key. */
    override fun currentSceneGen(): String? = WallSnapshot.contentKey()


    /**
     * A palette PNG: same geometry, indices into [colors].
     *
     * Written via Android's own encoder rather than a hand-rolled PNG writer.
     * The image is built as an ARGB bitmap whose colours are exactly the palette
     * entries, so `compress(PNG)` emits a palette chunk on its own — the file is
     * already a legal indexed PNG and needs no diffing from us.
     */
    private fun indexedPng(indices: ByteArray, w: Int, h: Int, colors: IntArray): ByteArray {
        val argb = IntArray(w * h) { i ->
            colors[indices[i].toInt() and 0xFF]
        }
        val bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
        return try {
            OffscreenRender.png(bmp)
        } finally {
            bmp.recycle()
        }
    }
}
