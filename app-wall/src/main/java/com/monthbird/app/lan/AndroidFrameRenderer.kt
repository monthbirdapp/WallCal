package com.monthbird.app.lan

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.monthbird.app.hub.render.FrameOutcome
import com.monthbird.app.hub.render.FrameRenderer
import com.monthbird.app.hub.render.RenderFailure
import com.monthbird.app.hub.render.RenderedFrame
import com.monthbird.app.ui.MonthGridView
import com.monthbird.app.ui.MonthModelBuilder
import com.monthbird.app.ui.OffscreenRender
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

    override val formats: Set<String> = setOf("png")

    /**
     * The panel this device is rendering for.
     *
     * Read from the window manager's current configuration rather than from a
     * stored setting, so a device whose resolution was changed (the wall's own
     * display-size picker does this) answers with what it is showing now.
     */
    override val defaultSize: Pair<Int, Int>?
        get() = context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    /** Colour output only for now; palette quantisation is a separate step. */
    override fun supports(palette: String?): Boolean = palette == null

    override fun render(
        widthPx: Int,
        heightPx: Int,
        palette: String?,
        format: String,
    ): FrameOutcome {
        if (format != "png") {
            return FrameOutcome.Failed(RenderFailure.BadRequest("format '$format' is not PNG"))
        }
        val snapshot = WallSnapshot.current
            ?: return FrameOutcome.Failed(
                RenderFailure.Unavailable("the wall has not drawn a frame yet")
            )

        // Do the View work on the main thread and hand back the encoded bytes.
        var failure: RenderFailure? = null
        var bytes: ByteArray? = null
        val latch = CountDownLatch(1)
        val posted = main.post {
            try {
                val view = MonthGridView(context).apply {
                    setPalette(snapshot.palette)
                    setModel(snapshot.model)
                }
                val bitmap = OffscreenRender.toBitmap(view, widthPx, heightPx)
                if (bitmap == null) {
                    failure = RenderFailure.BadRequest("cannot render ${widthPx}x$heightPx")
                } else {
                    bytes = OffscreenRender.png(bitmap)
                    bitmap.recycle()
                }
            } catch (t: Throwable) {
                failure = RenderFailure.Unavailable(t.message ?: "render failed")
            } finally {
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
        return FrameOutcome.Ok(
            RenderedFrame(
                bytes = out,
                contentType = "image/png",
                // The snapshot's own key plus the sizes: a remote panel asking
                // for 800x480 must not receive a cached 1280x800 frame.
                contentKey = "${MonthModelBuilder.contentKey(snapshot.model)}@$widthPx,$heightPx",
            )
        )
    }
}
