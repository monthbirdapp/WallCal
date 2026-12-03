package com.monthbird.app.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.monthbird.app.perf.PerformanceTier
import java.io.File

/**
 * One-time hardware classification. Uses the platform low-RAM flag plus
 * /proc and sysfs so the result matches the actual device rather than the
 * model name. See docs/WallCal/PERF_BASELINE.md.
 */
object DeviceProfile {

    @Volatile
    private var cached: PerformanceTier? = null

    fun tier(context: Context): PerformanceTier =
        cached ?: synchronized(this) {
            cached ?: detect(context.applicationContext).also { cached = it }
        }

    private fun detect(context: Context): PerformanceTier {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice ?: false
        val ramMb = totalRamMb()
        val cores = Runtime.getRuntime().availableProcessors()
        val maxMhz = maxCpuMhz(cores)
        return PerformanceTier.classify(ramMb, lowRam, cores, maxMhz)
    }

    private fun totalRamMb(): Int = runCatching {
        File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemTotal:") }
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.getOrNull(1)
                ?.toLong()
                ?.div(1024)
                ?.toInt()
        }
    }.getOrNull() ?: 0

    /** Highest core frequency in MHz; 0 when the kernel does not expose it. */
    private fun maxCpuMhz(cores: Int): Int {
        var maxKhz = 0
        for (i in 0 until cores.coerceAtMost(16)) {
            val value = runCatching {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                    .readText().trim().toInt()
            }.getOrNull() ?: continue
            if (value > maxKhz) maxKhz = value
        }
        if (maxKhz > 0) return maxKhz / 1000
        // Some kernels only expose the scaling maximum.
        for (i in 0 until cores.coerceAtMost(16)) {
            val value = runCatching {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_max_freq")
                    .readText().trim().toInt()
            }.getOrNull() ?: continue
            if (value > maxKhz) maxKhz = value
        }
        if (maxKhz > 0) return maxKhz / 1000
        // Last resort: x86 emulators expose "cpu MHz" in /proc/cpuinfo.
        if (Build.SUPPORTED_ABIS.any { it.contains("x86") }) {
            val mhz = runCatching {
                File("/proc/cpuinfo").useLines { lines ->
                    lines.mapNotNull { line ->
                        val idx = line.indexOf("cpu MHz")
                        if (idx < 0) null else line.substringAfter(':').trim().toDoubleOrNull()?.toInt()
                    }.maxOrNull()
                }
            }.getOrNull() ?: 0
            return mhz
        }
        return 0
    }
}
