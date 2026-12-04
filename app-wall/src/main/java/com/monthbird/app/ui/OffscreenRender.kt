package com.monthbird.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.ByteArrayOutputStream

/**
 * Draws an ordinary `View` without a window, and feeds it synthetic touches.
 *
 * This is the whole of "headless rendering" for this app, and the reason there
 * is no scene IR: the month grid already knows how to paint itself, so the only
 * thing missing was a way to give it a `Canvas` and a size nobody attached to a
 * display. `measure` + `layout` + `draw(Canvas(Bitmap))` provides that, and
 * [tap] completes the loop for remote input.
 *
 * Three things this buys over a re-implementation:
 *
 *  - **the output is the wall's output, pixel for pixel** — same `onDraw`, same
 *    fonts, same palette; a "preview" that looked merely similar would be a
 *    second renderer to keep in sync;
 *  - **hit-testing is not re-derived** — [tap] dispatches real `MotionEvent`s,
 *    so `RegionSource`, the 48dp padding, the press wash and the slide-off
 *    cancel all apply without a line of new logic;
 *  - **no privilege** — none of this crosses a process or touches the system
 *    input stack, so it needs no `MONITOR_INPUT` or `INJECT_EVENTS`.
 *
 * Note what it does *not* do: a `ComposeView` has no window here and will not
 * compose, so Compose screens need a `VirtualDisplay` + `Presentation` instead
 * (see `docs/WallCal/HEADLESS_RENDER.md` §4.2). Every hot surface on the wall —
 * month grid, week view, agenda, settings index — is a classic `View`, which is
 * why this is enough for the calendar body.
 */
object OffscreenRender {

    /**
     * Renders [view] at [widthPx] x [heightPx] into a fresh bitmap.
     *
     * The caller keeps ownership of the returned bitmap. Re-measuring on each
     * call is deliberate: `MonthGridLayout` sizes everything from the canvas
     * dimensions, so a cached layout would silently serve the previous panel
     * size after a resolution change.
     *
     * @return null when either dimension is non-positive, rather than throwing
     * from `Bitmap.createBitmap`.
     */
    fun toBitmap(view: View, widthPx: Int, heightPx: Int): Bitmap? {
        if (widthPx <= 0 || heightPx <= 0) return null
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    /** Lossless PNG bytes, for `GET /render?format=png`. */
    fun png(bitmap: Bitmap, quality: Int = 100): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, quality, out)
        return out.toByteArray()
    }

    /**
     * Delivers a tap at ([x], [y]) to [view] as a real down/up pair.
     *
     * The 40 ms gap matters: a zero-duration pair can be treated as a
     * long-press candidate or dropped depending on the gesture detector, while
     * 40 ms is a normal finger tap. `ACTION_UP` at the same coordinates also
     * lets slide-off logic see a genuine in-region release.
     *
     * Coordinates are the view's own pixels — the same space the bitmap uses —
     * so a client that received an image can send back what it saw without
     * knowing anything about density.
     */
    fun tap(view: View, x: Float, y: Float): Boolean {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0)
        return try {
            val handled = view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(up) || handled
        } finally {
            down.recycle()
            up.recycle()
        }
    }
}
