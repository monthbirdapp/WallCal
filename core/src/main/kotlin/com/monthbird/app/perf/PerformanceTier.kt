package com.monthbird.app.perf

/**
 * Presentation tier derived from hardware, never from the marketing model.
 * The tier only affects motion and decoration; data behaviour is identical on
 * every device (see docs/WallCal/PERF_BASELINE.md).
 *
 * The reference device for the product is LOW: 1 GB RAM and a CPU around
 * 1.2 GHz. A device is only HIGH when it comfortably exceeds the daily driver
 * baseline.
 */
enum class PerformanceTier {
    LOW,
    MID,
    HIGH;

    val allowsRipple: Boolean get() = this != LOW
    val allowsTransitions: Boolean get() = this != LOW

    companion object {
        /**
         * @param ramMb total physical RAM; 0 when unknown.
         * @param lowRamDevice the platform's own low-RAM flag.
         * @param cores available processors; 0 when unknown.
         * @param maxCpuMhz highest reported core frequency; 0 when unknown.
         */
        fun classify(
            ramMb: Int,
            lowRamDevice: Boolean,
            cores: Int,
            maxCpuMhz: Int,
        ): PerformanceTier {
            if (ramMb in 1..1_536) return LOW
            if (lowRamDevice && (ramMb == 0 || ramMb <= 2_048)) return LOW
            if (cores in 1..4 && maxCpuMhz in 1..1_600) return LOW
            if (ramMb > 4_096 && cores >= 6 && maxCpuMhz >= 2_000) return HIGH
            return MID
        }
    }
}
