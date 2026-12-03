package com.monthbird.app.ui

import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * A self-drawn view made of several independently clickable pieces.
 *
 * The wall's hot surfaces are single Views that paint many cells — the month
 * grid's 42 days, the agenda's rows, the settings index's entries. Three
 * different consumers need to answer "which piece is under this point?": the
 * touch handler, the painter (for the pressed highlight) and the accessibility
 * virtual tree.
 *
 * Answering it in three places is how a view ends up highlighting Tuesday when
 * Thursday was tapped. Implement this once and all three ask here.
 */
internal interface RegionSource {

    /** Region under a point, or null. Implementations pad the hit test. */
    fun regionAt(x: Float, y: Float): Int?

    /** Painted bounds of a region — the highlight must not cover the padding. */
    fun regionBounds(id: Int): Rect?

    /** False for blanks and decoration: no press feedback, no virtual node. */
    fun isRegionClickable(id: Int): Boolean

    companion object {
        const val NO_REGION = -1
    }
}

/**
 * Press state for a [RegionSource]-backed view.
 *
 * Owns the press lifecycle so every such view behaves the same way, including
 * the two cases that are easy to forget and impossible to miss once shipped:
 *
 *  - **slide off**: the finger leaves the region, so the highlight must go and
 *    the release must not fire. This is what tells a user "not here".
 *  - **cancel**: an ancestor (a scroll container, a parent gesture) takes the
 *    stream over. Without handling it the region stays lit forever.
 *
 * Only the touched rectangle is invalidated. A full `invalidate()` on a 1080p
 * panel repaints the whole month grid for a 2 px colour change.
 */
internal class RegionPressTracker(
    private val view: View,
    private val source: RegionSource,
) {
    var pressedRegion: Int = RegionSource.NO_REGION
        private set

    private var inside = false
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    /** True when the region should paint its pressed colour. */
    fun isPressed(id: Int): Boolean =
        id == pressedRegion && inside && pressedRegion != RegionSource.NO_REGION

    /**
     * Feeds one event. Returns true when it was consumed as a press on a
     * clickable region, so the caller can skip its gesture detector.
     */
    fun onDown(event: MotionEvent): Boolean {
        val id = source.regionAt(event.x, event.y)
        if (id == null || !source.isRegionClickable(id)) {
            reset()
            return false
        }
        pressedRegion = id
        inside = true
        downX = event.x
        downY = event.y
        downTime = event.eventTime
        repaint(id)
        return true
    }

    /** Re-evaluates whether the finger is still over the region it started on. */
    fun onMove(event: MotionEvent) {
        if (pressedRegion == RegionSource.NO_REGION) return
        val nowInside = source.regionAt(event.x, event.y) == pressedRegion
        if (nowInside != inside) {
            inside = nowInside
            repaint(pressedRegion)
        }
    }

    /**
     * Ends the press. Returns true when this was a tap (released inside, and
     * not a drag), which is when the caller should fire its click.
     */
    fun onUp(event: MotionEvent, touchSlop: Float): Boolean {
        if (pressedRegion == RegionSource.NO_REGION) return false
        val moved = kotlin.math.abs(event.x - downX) > touchSlop ||
            kotlin.math.abs(event.y - downY) > touchSlop
        val wasInside = inside && !moved
        // A long hold that never moved is still a tap: the wall has no
        // long-press affordance, and requiring a quick release would reject
        // slow, deliberate taps from older users.
        val tapped = wasInside
        val id = pressedRegion
        reset()
        repaint(id)
        // A synthetic event stream can deliver DOWN then UP with no time
        // between them; that is still a completed press.
        if (event.eventTime < downTime) return false
        return tapped
    }

    /** Ancestor stole the stream, or the view was detached mid-press. */
    fun onCancel() {
        if (pressedRegion == RegionSource.NO_REGION) return
        val id = pressedRegion
        reset()
        repaint(id)
    }

    private fun reset() {
        pressedRegion = RegionSource.NO_REGION
        inside = false
    }

    private fun repaint(id: Int) {
        if (id == RegionSource.NO_REGION) return
        val bounds = source.regionBounds(id)
        if (bounds == null) view.invalidate()
        else view.invalidate(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }
}

/**
 * Grows a hit rectangle to the minimum touch target around its centre.
 *
 * A 16 dp icon needs a 48 dp finger area; the drawn glyph stays 16 dp and only
 * the hit test grows.
 */
internal fun padToMinTarget(r: RectF, minPx: Float): RectF {
    val p = padRect(r.left, r.top, r.right, r.bottom, minPx)
    return RectF(p[0], p[1], p[2], p[3])
}

/**
 * [padToMinTarget] over plain floats: left, top, right, bottom in and out.
 *
 * Split out so the rule can be tested without the Android framework — see the
 * note on [nearestCentre].
 */
internal fun padRect(l: Float, t: Float, r: Float, b: Float, minPx: Float): FloatArray {
    val w = r - l
    val h = b - t
    if (w >= minPx && h >= minPx) return floatArrayOf(l, t, r, b)
    val dx = ((minPx - w) / 2f).coerceAtLeast(0f)
    val dy = ((minPx - h) / 2f).coerceAtLeast(0f)
    return floatArrayOf(l - dx, t - dy, r + dx, b + dy)
}

/**
 * Resolves a point against padded rectangles by nearest centre.
 *
 * Padding small regions makes their hit areas overlap. Picking the first match
 * would make the answer depend on storage order, so a tight cluster of icon
 * buttons would highlight whichever happened to be declared first. Nearest
 * centre is stable under reordering and matches what a user expects when
 * tapping the gap between two icons — they get the closer one.
 *
 * Takes plain floats rather than [RectF] so the geometry is unit-testable
 * without the Android framework: `RectF.width()` is a stub in local JVM tests
 * and throws, which would have meant testing the padding rule never at all.
 */
internal fun nearestCentre(
    pointX: Float,
    pointY: Float,
    candidates: List<RectF>,
): Int = nearestCentreByCentre(
    pointX,
    pointY,
    candidates.map { floatArrayOf(it.left, it.top, it.right, it.bottom) },
)

/** [rects] are left/top/right/bottom quadruples. */
internal fun nearestCentreByCentre(
    pointX: Float,
    pointY: Float,
    rects: List<FloatArray>,
): Int {
    var best = RegionSource.NO_REGION
    var bestDistance = Float.MAX_VALUE
    rects.forEachIndexed { index, r ->
        val dx = pointX - (r[0] + r[2]) / 2f
        val dy = pointY - (r[1] + r[3]) / 2f
        val d = dx * dx + dy * dy
        if (d < bestDistance) {
            bestDistance = d
            best = index
        }
    }
    return best
}
