package io.github.monthbirdapp.monthbird.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppTypeScaleTest {

    @Test
    fun `same level grows with device class`() {
        val phone = AppType.scaleFor(1.15f, 400)
        val tablet = AppType.scaleFor(1.15f, 1280)
        val tv = AppType.scaleFor(1.15f, 1920)
        assertEquals(1.15f, phone, 0.0001f)
        assertTrue(tablet > phone)
        assertTrue(tv > tablet)
    }

    @Test
    fun `levels stay ordered at every width`() {
        for (width in listOf(400, 800, 1024, 1280, 1920)) {
            val levels = AppType.SCALES.map { AppType.scaleFor(it, width) }
            assertEquals(levels.sorted(), levels)
        }
    }

    @Test
    fun `standard level is only bumped on wall devices`() {
        assertEquals(1.0f, AppType.scaleFor(1.0f, 800), 0.0001f)
        assertTrue(AppType.scaleFor(1.0f, 1024) > 1.0f)
        assertTrue(AppType.scaleFor(1.0f, 1920) > AppType.scaleFor(1.0f, 1024))
    }
}
