package io.github.monthbirdapp.monthbird.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayScaleTest {

    @Test
    fun `classifies common wall panels`() {
        assertEquals("16:10", DisplayScale.ratioLabel(1280, 800))
        assertEquals("16:10", DisplayScale.ratioLabel(1920, 1200))
        assertEquals("16:9", DisplayScale.ratioLabel(1920, 1080))
        // 1024x600 is a 16:9-class photo frame, not exactly 16:9.
        assertEquals("16:9", DisplayScale.ratioLabel(1024, 600))
        assertEquals("4:3", DisplayScale.ratioLabel(1024, 768))
        assertEquals("3:2", DisplayScale.ratioLabel(2160, 1440))
    }

    @Test
    fun `presets stay inside the panel's ratio family`() {
        val modes = DisplayScale.presets(1280, 800)
        assertEquals(UiResolution(1280, 800, 1f), modes.first())
        // Everything offered must be 16:10 (allowing rounding in the presets).
        modes.forEach {
            val ratio = it.width.toFloat() / it.height
            assertTrue("$it is not 16:10", kotlin.math.abs(ratio - 1.6f) < 0.02f)
            assertTrue("$it is larger than native", it.width <= 1280 && it.height <= 800)
        }
        assertTrue(modes.any { it.width == 1024 && it.height == 640 })
    }

    @Test
    fun `scale grows as the resolution shrinks`() {
        val modes = DisplayScale.presets(1920, 1200)
        val native = modes.first()
        val smaller = modes.first { it.width == 1280 }
        assertEquals(1f, native.scale)
        assertEquals(1.5f, smaller.scale)
        assertEquals("1.5", DisplayScale.formatScale(smaller.scale))
    }

    @Test
    fun `portrait keeps the orientation`() {
        val modes = DisplayScale.presets(800, 1280)
        assertEquals(800, modes.first().width)
        assertEquals(1280, modes.first().height)
        modes.drop(1).forEach {
            assertTrue("$it is not portrait", it.height > it.width)
            assertTrue(it.height <= 1280 && it.width <= 800)
        }
    }

    @Test
    fun `never offers modes too short for the wall layout`() {
        val modes = DisplayScale.presets(1280, 800)
        modes.forEach { assertTrue("$it", it.height >= 540) }
        // 800x500 exists as a standard 16:10 mode but leaves no agenda room.
        assertTrue(modes.none { it.width == 800 })
    }

    @Test
    fun `small 1024x600 frames still get bigger-UI modes`() {
        val modes = DisplayScale.presets(1024, 600)
        assertEquals("16:9", DisplayScale.ratioLabel(1024, 600))
        assertTrue(modes.size >= 2)
        assertTrue(modes.any { it.width == 960 && it.height == 540 })
    }

    @Test
    fun `16 by 9 and 4 by 3 panels only get their own modes`() {
        val wide = DisplayScale.presets(1920, 1080)
        wide.forEach {
            assertTrue("$it is not 16:9", kotlin.math.abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f)
        }
        assertTrue(wide.any { it.width == 1280 && it.height == 720 })

        val fourThree = DisplayScale.presets(1024, 768)
        fourThree.forEach {
            assertTrue("$it is not 4:3", kotlin.math.abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f)
        }
        assertTrue(fourThree.any { it.width == 800 && it.height == 600 })
        assertTrue(fourThree.none { it.height == 720 })
    }

    @Test
    fun `unknown ratios still return the native mode`() {
        assertEquals(1, DisplayScale.presets(1000, 900).size)
        assertNull(DisplayScale.ratioLabel(1000, 900))
    }

    @Test
    fun `scale parsing is defensive`() {
        assertEquals(1.25f, DisplayScale.parseScale("1.25"))
        assertEquals(1f, DisplayScale.parseScale(null))
        assertEquals(1f, DisplayScale.parseScale("nonsense"))
        assertEquals(1f, DisplayScale.parseScale("99"))
        assertEquals("1.0", DisplayScale.formatScale(1f))
        assertEquals("1.25", DisplayScale.formatScale(1.24999f))
    }
}
