package com.monthbird.app.perf

import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.monthbird.app.BuildConfig
import com.monthbird.app.PerfTrace
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.ui.MonthbirdViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ceil

/**
 * Scripted, on-device performance baseline.
 *
 * Every scenario drives the real ViewModel (the same calls the wall makes on
 * a swipe or a LAN edit), then reports two numbers per step:
 *
 *  - load  — gesture/request → the merged occurrence list emitted
 *  - draw  — gesture/request → the renderer's first frame with that data
 *
 * Debug-only: [enabled] is false in release builds, all hooks return after a
 * single field read, and the trigger lives behind [BuildConfig.DEBUG].
 *
 * Usage from a script:
 *   adb shell am broadcast -a com.monthbird.app.PERF_START --es scenario all
 *   adb logcat -s MBBase
 *
 * Results are one line per step plus one summary per scenario so a shell
 * script can parse them without an instrumentation APK.
 */
object PerfBaseline {
    private const val TAG = "MBBase"

    /** Scenarios are additive so `--es scenario month` runs only that group. */
    enum class Group { MONTH, WEEK, CRUD, SETTINGS, FRAMES, BOARD }

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    private var step: StepWait? = null

    private class StepWait(
        val wantData: Boolean,
        /** Renderer marks are exact; frame ticks are the fallback for steps
         *  whose change may not repaint the grid (CRUD edit, settings). */
        val useRenderer: Boolean,
        /** Month flips must not credit the frame that still shows the old
         *  month's data. Week flips inside one month legitimately emit no new
         *  list (same cached instance), so they must not wait for one. */
        val gateFrameOnData: Boolean,
    ) {
        val dataAt: CompletableDeferred<Long>? = if (wantData) CompletableDeferred() else null
        val frameAt = CompletableDeferred<Long>()
        @Volatile var dataSeen = false
    }

    data class Step(val loadMs: Long?, val drawMs: Long?)

    // ---- hooks called from the app (cheap no-ops when disabled) -------------

    /** The merged occurrence list (ICS + local) was published to the UI. */
    fun onDataReady() {
        if (!BuildConfig.DEBUG || !enabled) return
        val s = step ?: return
        if (s.dataSeen) return
        s.dataSeen = true
        s.dataAt?.complete(SystemClock.uptimeMillis())
    }

    /** A renderer finished its first draw for a fresh snapshot. */
    fun onFrameDrawn() {
        if (!BuildConfig.DEBUG || !enabled) return
        val s = step ?: return
        // A frame before the new data is the old month redrawing its label;
        // counting it would credit the flip with the previous frame's work.
        if (s.gateFrameOnData && s.wantData && !s.dataSeen) return
        s.frameAt.complete(SystemClock.uptimeMillis())
    }

    // ---- interaction marks (real taps / driver-scripted taps) ---------------

    @Volatile
    private var pendingInteraction: String? = null

    /** Set when an interaction should end on the next frame's completion. */
    @Volatile
    private var pendingFrameEnd: String? = null

    /**
     * Starts an interaction timer at the same point a real click handler
     * runs. The target surface calls [interactionEnd] on its first draw.
     * Script-driven taps use this too, so the numbers come from the tap the
     * user would actually make, not from a synthetic state assignment.
     */
    fun interactionStart(name: String) {
        if (!BuildConfig.DEBUG || !enabled) return
        pendingInteraction = name
        PerfTrace.start("ui:$name")
    }

    /**
     * Ends the pending interaction when the frame that draws the target
     * surface has actually completed, not when its draw command was issued.
     * This is the honest "press → rendered" number.
     */
    fun interactionEndOnNextFrame(name: String) {
        if (!BuildConfig.DEBUG || !enabled) return
        if (pendingInteraction == name) pendingFrameEnd = name
    }

    /** Ends the pending interaction; [name] filters when several are in flight. */
    fun interactionEnd(name: String? = null) {
        if (!BuildConfig.DEBUG || !enabled) return
        val pending = pendingInteraction ?: return
        if (name != null && name != pending) return
        pendingInteraction = null
        val ms = PerfTrace.lap("ui:$pending") ?: return
        Log.d(TAG, "ui,name=$pending,ms=$ms")
    }

    // ---- frame metrics -------------------------------------------------------

    private val frames = ArrayList<Long>()
    private val framesLock = Any()

    fun onFrameMetric(durationNanos: Long) {
        if (!BuildConfig.DEBUG || !enabled || Build.VERSION.SDK_INT < 24) return
        pendingFrameEnd?.let { name ->
            pendingFrameEnd = null
            if (pendingInteraction == name) {
                pendingInteraction = null
                PerfTrace.lap("ui:$name")?.let { ms ->
                    Log.d(TAG, "ui,name=$name,ms=$ms,until=frame")
                }
            }
        }
        synchronized(framesLock) {
            if (frames.size < 50_000) frames.add(durationNanos / 1_000_000L)
        }
        val s = step ?: return
        if (s.useRenderer) return
        if (s.wantData && !s.dataSeen) return
        s.frameAt.complete(SystemClock.uptimeMillis())
    }

    fun drainFrames(): LongArray = synchronized(framesLock) {
        val copy = frames.toLongArray()
        frames.clear()
        copy
    }

    // ---- control -------------------------------------------------------------

    fun setEnabled(on: Boolean) {
        enabled = on && BuildConfig.DEBUG
        step = null
        if (!enabled) synchronized(framesLock) { frames.clear() }
    }

    /** Prints the frame-timing summary collected since the last drain. */
    fun reportFrames(label: String = "swipe") {
        val f = drainFrames()
        if (f.isEmpty()) {
            Log.d(TAG, "summary,scenario=$label,frames=0")
            return
        }
        val sorted = f.sorted()
        Log.d(
            TAG,
            "summary,scenario=$label,frames=${f.size}" +
                ",p50=${pct(sorted, 50)},p90=${pct(sorted, 90)},p99=${pct(sorted, 99)}" +
                ",max=${sorted.last()},over16=${f.count { it > 16 }}," +
                "over33=${f.count { it > 33 }}"
        )
    }

    // ---- runner --------------------------------------------------------------

    suspend fun run(vm: MonthbirdViewModel, scenario: String) {
        if (!BuildConfig.DEBUG) return
        val groups = when (scenario.lowercase(Locale.ROOT)) {
            "all" -> Group.entries.toSet()
            "month" -> setOf(Group.MONTH)
            "week" -> setOf(Group.WEEK)
            "crud" -> setOf(Group.CRUD)
            "settings" -> setOf(Group.SETTINGS)
            "board" -> setOf(Group.BOARD)
            "frames" -> setOf(Group.FRAMES)
            else -> {
                Log.w(TAG, "unknown scenario $scenario")
                return
            }
        }
        setEnabled(true)
        Log.d(TAG, "start,scenario=$scenario")
        val started = SystemClock.uptimeMillis()
        val cpuStarted = android.os.Process.getElapsedCpuTime()
        val pssStarted = pssKb()
        try {
            if (Group.MONTH in groups) runMonthSuite(vm)
            if (Group.WEEK in groups) runWeekSuite(vm)
            if (Group.CRUD in groups) runCrudSuite(vm)
            if (Group.SETTINGS in groups) runSettingsSuite(vm)
            if (Group.BOARD in groups) runBoardSuite(vm)
        } finally {
            val elapsed = SystemClock.uptimeMillis() - started
            val cpuMs = android.os.Process.getElapsedCpuTime() - cpuStarted
            val pssEnd = pssKb()
            Log.d(
                TAG,
                "done,scenario=$scenario,total_ms=$elapsed,cpu_ms=$cpuMs" +
                    ",cpu_pct=${if (elapsed > 0) cpuMs * 100 / elapsed else 0}" +
                    ",pss_start_kb=$pssStarted,pss_end_kb=$pssEnd" +
                    ",pss_delta_kb=${if (pssEnd >= 0 && pssStarted >= 0) pssEnd - pssStarted else -1}",
            )
            setEnabled(false)
        }
    }

    /** Process PSS in KB; -1 when the platform refuses (never fatal). */
    private fun pssKb(): Long = runCatching {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        info.totalPss.toLong()
    }.getOrDefault(-1L)

    private suspend fun runMonthSuite(vm: MonthbirdViewModel) {
        vm.setViewMode(ViewMode.MONTH)
        settle()
        paced("month_next", 10) { vm.nextMonth() }
        paced("month_prev", 10) { vm.prevMonth() }
        // Human pace: long enough for the debounced neighbour prefetch to
        // finish, which is the wall's real usage (flip, look, flip).
        paced("month_next_slow", 10, gapMs = 1_400) { vm.nextMonth() }
        paced("month_prev_slow", 10, gapMs = 1_400) { vm.prevMonth() }
        burst("month_fast_next", 10, 120) { vm.nextMonth() }
        burst("month_fast_prev", 10, 120) { vm.prevMonth() }
    }

    private suspend fun runWeekSuite(vm: MonthbirdViewModel) {
        vm.setViewMode(ViewMode.WEEK)
        settle()
        paced("week_next", 20, gateFrameOnData = false) { vm.nextWeek() }
        paced("week_prev", 20, gateFrameOnData = false) { vm.prevWeek() }
        burst("week_fast_next", 20, 100, gateFrameOnData = false) { vm.nextWeek() }
        burst("week_fast_prev", 20, 100, gateFrameOnData = false) { vm.prevWeek() }
        vm.setViewMode(ViewMode.MONTH)
    }

    private suspend fun runCrudSuite(vm: MonthbirdViewModel) {
        vm.setViewMode(ViewMode.MONTH)
        settle()
        val today = LocalDate.now()
        val id = "perf-${SystemClock.uptimeMillis()}"
        val base = LocalEvent(
            id = id,
            title = "Perf baseline event",
            kind = LocalEventKind.EVENT,
            date = today,
            allDay = false,
            startMinute = 9 * 60,
            durationMinutes = 30,
        )
        // Space the steps: users do not add/edit/delete in the same frame, and
        // back-to-back steps measure the previous frame's contention.
        report("crud_add") { vm.addLocalEvent(base) }
        delay(400)
        report("crud_update") {
            vm.addLocalEvent(base.copy(title = "Perf baseline event (edited)"))
        }
        delay(400)
        report("crud_delete") { vm.removeLocalEvent(id) }
        delay(400)
    }

    private suspend fun runSettingsSuite(vm: MonthbirdViewModel) {
        vm.setViewMode(ViewMode.MONTH)
        settle()
        val font0 = vm.fontScale.value
        val skin0 = vm.skin.value
        val lang0 = vm.language.value
        val ui0 = vm.uiScale.value
        try {
            for (scale in listOf("0.85", "1.15", "1.30", "1.00")) {
                frameOnly("settings_font_$scale") { vm.setFontScale(scale) }
            }
            for (skin in listOf("mono", "classic")) {
                frameOnly("settings_skin_$skin") { vm.setSkin(skin) }
            }
            for (tag in listOf("en", "zh")) {
                frameOnly("settings_language_$tag") { vm.setLanguage(tag) }
            }
            for (scale in listOf("0.90", "1.10", "1.00")) {
                frameOnly("settings_uiscale_$scale") { vm.setUiScale(scale) }
            }
        } finally {
            vm.setFontScale(font0)
            vm.setSkin(skin0)
            vm.setLanguage(lang0)
            vm.setUiScale(ui0)
        }
    }

    /**
     * The widget board: entering fullscreen, leaving it, and paging.
     *
     * These three are the interactions the board adds to the wall's hot path, and
     * each has its own budget in `PERF_TABLE.md`. They are measured through the
     * ViewModel rather than by injecting touches, because the ViewModel calls are
     * exactly what a tap ends up invoking — the gesture layer only decides *when*
     * to call them.
     *
     * The fullscreen round trip restores the original widget set, so the suite
     * leaves the stored layout as it found it even if a step throws.
     */
    private suspend fun runBoardSuite(vm: MonthbirdViewModel) {
        val board0 = vm.homeBoard.value
        val kind = board0.currentWidgets.first().kind
        try {
            frameOnly("board_fullscreen_enter") { vm.toggleFullscreen(kind) }
            frameOnly("board_fullscreen_leave") { vm.toggleFullscreen(kind) }
            if (board0.pageCount() == 1) vm.addPage()
            frameOnly("board_page_next") { vm.goToPage(1) }
            frameOnly("board_page_back") { vm.goToPage(0) }
        } finally {
            vm.toggleFullscreen(null)
            vm.setHomeBoard(board0)
        }
    }

    // ---- measurement primitives ---------------------------------------------

    /** One flip at a time; the next starts only after the previous frame. */
    private suspend fun paced(
        name: String,
        count: Int,
        gapMs: Long = 120,
        gateFrameOnData: Boolean = true,
        trigger: () -> Unit,
    ) {
        val samples = ArrayList<Step>(count)
        for (i in 1..count) {
            val s = measure(
                wantData = true,
                useRenderer = true,
                gateFrameOnData = gateFrameOnData,
                trigger = trigger,
            )
            samples.add(s)
            Log.d(TAG, "step,scenario=$name,i=$i,load=${s.loadMs ?: -1},draw=${s.drawMs ?: -1}")
            delay(gapMs)
        }
        summary(name, samples)
    }

    /**
     * Consecutive flips without waiting, the "fling through months" case.
     * Individual flips cancel each other in the view model, so per-step load
     * is not meaningful; the report is the burst length plus the settle time
     * of the final page ("stopped swiping → data → frame").
     */
    private suspend fun burst(
        name: String,
        count: Int,
        gapMs: Long,
        gateFrameOnData: Boolean = true,
        trigger: () -> Unit,
    ) {
        val t0 = SystemClock.uptimeMillis()
        var stopped = 0L
        lateinit var wait: StepWait
        for (i in 1..count) {
            // Arm on the final flip, *before* triggering it: the page the
            // user stops on. Arming afterwards raced with a page that had
            // already loaded and never drew again (draw=-1, 6 s timeout).
            if (i == count) {
                wait = StepWait(wantData = true, useRenderer = true, gateFrameOnData = gateFrameOnData)
                step = wait
            }
            trigger()
            if (i < count) {
                delay(gapMs)
            } else {
                stopped = SystemClock.uptimeMillis()
            }
        }
        val dataAt = withTimeoutOrNull(TIMEOUT_MS) { wait.dataAt!!.await() }
        val frameAt = withTimeoutOrNull(TIMEOUT_MS) { wait.frameAt.await() }
        step = null
        val settleMs = SystemClock.uptimeMillis() - stopped
        Log.d(
            TAG,
            "step,scenario=$name,i=$count,burst_ms=${stopped - t0}" +
                ",stop_to_data=${dataAt?.minus(stopped) ?: -1}" +
                ",stop_to_draw=${frameAt?.minus(stopped) ?: -1}," +
                "settle_ms=$settleMs"
        )
    }

    private suspend fun report(name: String, trigger: () -> Unit) {        val s = measure(wantData = true, useRenderer = false, trigger = trigger)
        Log.d(TAG, "step,scenario=$name,i=1,load=${s.loadMs ?: -1},draw=${s.drawMs ?: -1}")
    }

    private suspend fun frameOnly(name: String, trigger: () -> Unit) {
        val s = measure(wantData = false, useRenderer = false, trigger = trigger)
        Log.d(TAG, "step,scenario=$name,i=1,draw=${s.drawMs ?: -1}")
    }

    private suspend fun measure(
        wantData: Boolean,
        useRenderer: Boolean = true,
        gateFrameOnData: Boolean = useRenderer,
        trigger: () -> Unit,
    ): Step {
        val wait = StepWait(wantData, useRenderer, gateFrameOnData)
        step = wait
        val t0 = SystemClock.uptimeMillis()
        trigger()
        val dataAt = wait.dataAt?.let { withTimeoutOrNull(TIMEOUT_MS) { it.await() } }
        val frameAt = withTimeoutOrNull(TIMEOUT_MS) { wait.frameAt.await() }
        step = null
        return Step(dataAt?.minus(t0), frameAt?.minus(t0))
    }

    /** Lets the current page settle before a scenario starts counting. */
    private suspend fun settle() {
        // A static wall draws no frames, so waiting for one here would just
        // burn the timeout; the mode change only needs a beat to propagate.
        delay(400)
    }

    private fun summary(name: String, samples: List<Step>) {
        val load = samples.mapNotNull { it.loadMs }.sorted()
        val draw = samples.mapNotNull { it.drawMs }.sorted()
        Log.d(
            TAG,
            "summary,scenario=$name,n=${samples.size}" +
                ",load_p50=${pct(load, 50)},load_p90=${pct(load, 90)}" +
                ",draw_p50=${pct(draw, 50)},draw_p90=${pct(draw, 90)}," +
                "load_max=${load.lastOrNull() ?: -1},draw_max=${draw.lastOrNull() ?: -1}"
        )
    }

    private fun pct(sorted: List<Long>, p: Int): Long {
        if (sorted.isEmpty()) return -1
        val index = (ceil(sorted.size * p / 100.0).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private const val TIMEOUT_MS = 6_000L
}
