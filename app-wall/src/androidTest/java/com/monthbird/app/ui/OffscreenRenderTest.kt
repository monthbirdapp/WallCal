package com.monthbird.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monthbird.app.ui.theme.GridPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/**
 * Proves the claim the headless-render design rests on: drawing a `View` into a
 * detached bitmap produces the same pixels the attached one paints.
 *
 * This is the assertion that replaced "build a scene IR so three renderers can
 * agree". If it holds, a remote panel showing `/render` output is showing the
 * wall's real frame, not an approximation — and `onDraw` never has to be
 * reimplemented for a second backend.
 *
 * It also covers the other half: a synthetic `MotionEvent` reaches the same
 * selection path a finger does, including `RegionSource`'s 48dp padding.
 *
 * Every test runs its body on the main looper. A `View` builds a `Handler` in
 * its constructor and `AccessibilityEvent` dispatch needs a looper; constructing
 * one on the instrumentation thread throws. The app never does that either —
 * views are created on the main thread — so the test follows the same rule
 * instead of working around it.
 */
@RunWith(AndroidJUnit4::class)
class OffscreenRenderTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var error: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** The reference panel: RK3326 / 1280x800 at density 2. */
    private val w = 1280
    private val h = 800

    private fun palette() = GridPalette(
        selectedBg = 0xFFE8DEFF.toInt(),
        todayBg = 0xFFE7F2EC.toInt(),
        onFill = 0xFF1C1B1F.toInt(),
        text = 0xFF1C1B1F.toInt(),
        accent = 0xFF3E5A4B.toInt(),
        muted = 0xFF6B675E.toInt(),
        dots = listOf(0xFF3E5A4B.toInt(), 0xFFB3261E.toInt(), 0xFF1B5E88.toInt()),
        paper = 0xFFFFFFFF.toInt(),
        outline = 0xFFD0CCC4.toInt(),
    )

    /**
     * A month with a bit of everything: a full six rows, a today ring, a
     * selection, titled events, an overflow count and a dots-only day.
     */
    private fun model() = MonthGridView.Model(
        month = YearMonth.of(2026, 12),
        leadingBlanks = 2,
        selectedDay = 9,
        today = 14,
        dots = mapOf(3 to listOf(0, 1), 7 to listOf(2), 20 to listOf(0, 0, 1, 2)),
        events = mapOf(
            9 to listOf(
                MonthGridView.DayEvent("牙医 15:30", 0),
                MonthGridView.DayEvent("家长会", 1),
            ),
            14 to listOf(MonthGridView.DayEvent("体检", 2)),
            21 to List(5) { MonthGridView.DayEvent("事件 $it", it % 3) },
        ),
        counts = mapOf(9 to 2, 14 to 1, 21 to 8),
        fontScale = 1.0f,
        uiScale = 1.0f,
        showTitles = true,
    )

    private fun view(): MonthGridView = MonthGridView(context).apply {
        setPalette(palette())
        setModel(model())
    }

    private fun pixels(bmp: Bitmap): IntArray =
        IntArray(bmp.width * bmp.height).also {
            bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        }

    @Test
    fun offscreenFrameEqualsTheAttachedFrame() = onMain {
        // Offscreen: no window, no display, exactly the /render path.
        val offscreen = view()
        val offBitmap = OffscreenRender.toBitmap(offscreen, w, h)
        assertNotNull("offscreen render must produce a bitmap", offBitmap)

        // Attached: laid out by hand at the same size, then drawn through a
        // second canvas — the same calls the window system makes.
        val attached = view()
        attached.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
        )
        attached.layout(0, 0, w, h)
        val attachedBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        attached.draw(Canvas(attachedBitmap))

        val a = pixels(offBitmap!!)
        val b = pixels(attachedBitmap)

        // Report the first differing pixel rather than "arrays differ" — a
        // coordinate is what makes a failure actionable.
        var firstDiff = -1
        for (i in a.indices) {
            if (a[i] != b[i]) { firstDiff = i; break }
        }
        if (firstDiff >= 0) {
            val x = firstDiff % w
            val y = firstDiff / w
            assertEquals(
                "pixel ($x,$y) differs; offscreen=${Integer.toHexString(a[firstDiff])} " +
                    "attached=${Integer.toHexString(b[firstDiff])}",
                b[firstDiff], a[firstDiff],
            )
        }

        // Not an empty canvas: the day numbers and event text must have painted
        // something. Without this a bug that skipped onDraw entirely would pass.
        assertTrue("the frame must not be blank", a.distinct().size > 8)
    }

    @Test
    fun offscreenRenderDoesNotLeakTheWrongSize() = onMain {
        // Geometry comes from the canvas, so a second call at another size must
        // not reuse the first layout.
        val v = view()
        val small = OffscreenRender.toBitmap(v, 800, 480)!!
        assertEquals(800, small.width)
        assertEquals(480, small.height)

        val large = OffscreenRender.toBitmap(v, 1920, 1080)!!
        assertEquals(1920, large.width)
        assertEquals(1080, large.height)

        // A 1920-wide frame is not a stretched 800-wide one: the text floor and
        // the cell pitch both change with the canvas.
        assertTrue(
            "different panel sizes must produce different frames",
            !pixels(small).contentEquals(pixels(Bitmap.createScaledBitmap(large, 800, 480, false))),
        )
    }

    @Test
    fun aSyntheticTapSelectsTheDayUnderIt() = onMain {
        val v = view()
        val selected = ArrayList<Int>()
        v.listener = object : MonthGridView.Listener {
            override fun onDaySelected(day: Int) { selected += day }
        }
        // Lay out first: metrics() needs non-zero width/height.
        assertNotNull(OffscreenRender.toBitmap(v, w, h))

        val met = com.monthbird.app.hub.render.MonthGridLayout.measure(
            widthPx = w,
            heightPx = h,
            leadingBlanks = 2,
            daysInMonth = 31,
            densityPx = context.resources.displayMetrics.density,
            uiScale = 1f,
            fontScale = 1f,
        )!!
        val cell = met.cellFor(day = 9, leadingBlanks = 2, daysInMonth = 31)!!
        val cx = cell.left + cell.width / 2f
        val cy = cell.top + cell.height / 2f

        assertTrue("the tap must be handled", OffscreenRender.tap(v, cx, cy))
        assertEquals("tapping the centre of day 9 must select day 9", listOf(9), selected)
    }

    @Test
    fun aTapOutsideEveryCellSelectsNothing() = onMain {
        val v = view()
        val selected = ArrayList<Int>()
        v.listener = object : MonthGridView.Listener {
            override fun onDaySelected(day: Int) { selected += day }
        }
        assertNotNull(OffscreenRender.toBitmap(v, w, h))

        // Far above the grid: leading blanks of row 0, day 1 starts at column 2.
        OffscreenRender.tap(v, 8f, 4f)
        assertTrue("a tap on a blank must not select a day: $selected", selected.isEmpty())
    }

    @Test
    fun pngIsAValidDocument() = onMain {
        val bmp = OffscreenRender.toBitmap(view(), w, h)!!
        val bytes = OffscreenRender.png(bmp)
        assertTrue("png must not be empty", bytes.size > 1024)
        // PNG magic, so a controller can sniff the content type.
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])
    }
}
