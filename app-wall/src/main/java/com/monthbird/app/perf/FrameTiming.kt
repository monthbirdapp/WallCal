package com.monthbird.app.perf

import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window

/**
 * Frame-timing hook for the debug performance suite.
 *
 * This is the only class that names [FrameMetrics] or
 * [Window.OnFrameMetricsAvailableListener]. Both arrived in API 24, and an ART
 * class verifier resolves the types a class references when it loads that class
 * — a `SDK_INT >= 24` check in the method body cannot prevent that, because the
 * check runs after verification. So not only the calls but the *types* stay out
 * of `MainActivity`: the listener is held here, keyed by window, and the API
 * below is [Unit]-only.
 */
internal object FrameTiming {

    private val listeners = HashMap<Window, Window.OnFrameMetricsAvailableListener>()

    fun isSupported(): Boolean = android.os.Build.VERSION.SDK_INT >= 24

    /** Attaches the listener to [window]; a no-op below API 24. */
    fun attach(window: Window) {
        if (!isSupported() || listeners.containsKey(window)) return
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            PerfBaseline.onFrameMetric(metrics.getMetric(FrameMetrics.TOTAL_DURATION))
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        listeners[window] = listener
    }

    fun detach(window: Window) {
        if (!isSupported()) return
        val listener = listeners.remove(window) ?: return
        window.removeOnFrameMetricsAvailableListener(listener)
    }
}
