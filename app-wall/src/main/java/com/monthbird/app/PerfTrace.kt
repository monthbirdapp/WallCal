package com.monthbird.app

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Debug-only latency marks. Release builds compile the checks in but never log
 * or allocate: this exists to measure the performance floor on real hardware,
 * not to be a production analytics channel.
 */
object PerfTrace {
    private val starts = ConcurrentHashMap<String, Long>()

    private fun enabled(): Boolean = BuildConfig.DEBUG

    fun start(name: String) {
        if (enabled()) starts[name] = SystemClock.uptimeMillis()
    }

    fun mark(name: String) {
        if (enabled()) Log.d("MBPerf", "$name @${SystemClock.uptimeMillis()}")
    }

    fun end(name: String, extra: String = "") {
        if (!enabled()) return
        val begin = starts.remove(name) ?: return
        Log.d("MBPerf", "$name ${SystemClock.uptimeMillis() - begin}ms $extra")
    }

    /** Ends a mark and returns its elapsed ms, for callers that report it. */
    fun lap(name: String): Long? {
        if (!enabled()) return null
        val begin = starts.remove(name) ?: return null
        return SystemClock.uptimeMillis() - begin
    }
}
