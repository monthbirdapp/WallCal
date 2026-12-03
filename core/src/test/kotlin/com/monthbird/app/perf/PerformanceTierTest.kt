package com.monthbird.app.perf

import kotlin.test.Test
import kotlin.test.assertEquals

class PerformanceTierTest {

    @Test
    fun referenceDeviceIsLow() {
        assertEquals(PerformanceTier.LOW, PerformanceTier.classify(1_024, lowRamDevice = true, cores = 4, maxCpuMhz = 1_200))
        assertEquals(PerformanceTier.LOW, PerformanceTier.classify(2_048, lowRamDevice = true, cores = 8, maxCpuMhz = 1_800))
        assertEquals(PerformanceTier.LOW, PerformanceTier.classify(0, lowRamDevice = false, cores = 4, maxCpuMhz = 1_200))
    }

    @Test
    fun midRangeKeepsTransitionsButNotEveryEffect() {
        val tier = PerformanceTier.classify(3_072, lowRamDevice = false, cores = 8, maxCpuMhz = 2_000)
        assertEquals(PerformanceTier.MID, tier)
        assertEquals(true, tier.allowsTransitions)
        assertEquals(true, tier.allowsRipple)
    }

    @Test
    fun flagshipIsHigh() {
        val tier = PerformanceTier.classify(8_192, lowRamDevice = false, cores = 8, maxCpuMhz = 2_800)
        assertEquals(PerformanceTier.HIGH, tier)
        assertEquals(true, tier.allowsRipple)
    }

    @Test
    fun lowTierDisablesRippleAndTransitions() {
        val tier = PerformanceTier.classify(1_024, lowRamDevice = true, cores = 4, maxCpuMhz = 1_200)
        assertEquals(false, tier.allowsRipple)
        assertEquals(false, tier.allowsTransitions)
    }
}
