package com.monthbird.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.dp

/**
 * Guards the two numbers every screen depends on. These are not style
 * preferences: a smaller value puts a control where the frame eats the touch
 * or where a finger misses it, and neither failure shows up in a screenshot.
 */
class TouchTargetTest {

    @Test
    fun `minimum target matches the platform recommendation`() {
        // 48 dp is Android's own minimum for a touch target; the wall made it
        // a token rather than leaving each screen to pick 40 or 44.
        assertEquals(48f, Touch.minTarget.value)
        assertTrue(Touch.comfortableTarget.value > Touch.minTarget.value)
        assertTrue(Touch.minGap.value > 0f)
    }

    @Test
    fun `pixel conversion follows the ui scale`() {
        // density 2.0 on a 1280x800 panel at uiScale 1 → 96 px.
        assertEquals(96f, Touch.minTargetPx(density = 2f, uiScale = 1f))
        // The display-size picker enlarges dp and sp together, so a target
        // must grow with it: the finger does not get smaller.
        assertEquals(144f, Touch.minTargetPx(density = 2f, uiScale = 1.5f))
        // Font scale is deliberately absent from this function: 1.3× text
        // must not inflate the hit area and squeeze out a row.
        assertEquals(96f, Touch.minTargetPx(density = 2f, uiScale = 1f))
    }

    @Test
    fun `edge inset defaults are zero because occlusion is per device`() {
        // This used to assert 24 dp, on the reasoning that frame hardware covers
        // 10-20 dp. But that is a property of *one* piece of hardware, and the
        // default applied it to every panel: 60 px at 240 dpi, which on an
        // 800x480 screen was 15% of the width and 25% of the height. The LX04
        // speaker reports no cutout and no stable insets at all, so it was
        // losing a quarter of its height to a frame it does not have.
        //
        // The value is set per device; the default must not spend space that
        // nobody asked for.
        val d = EdgeInsets.Default
        listOf(d.left, d.top, d.right, d.bottom).forEach {
            assertEquals(0f, it.value)
        }
    }

    @Test
    fun `no inset is expressible`() {
        assertEquals(0f, EdgeInsets.None.left.value)
        assertEquals(0f, EdgeInsets.None.bottom.value)
    }
}
