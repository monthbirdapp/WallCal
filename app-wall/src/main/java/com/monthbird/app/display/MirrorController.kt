package com.monthbird.app.display

import android.content.Context
import com.monthbird.app.control.OccurrencePage
import com.monthbird.app.control.WallDevice
import com.monthbird.app.display.MirrorPolicy.TapVerdict
import com.monthbird.app.display.MirrorTier.Tier
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.lan.HubClient
import dcc.v0.HubApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

/**
 * A panel that shows another device's calendar.
 *
 * This is the "mirror" role: the wall app with no calendar of its own, paired to
 * a hub and showing that hub's data. It holds no ICS and expands no recurrence —
 * it caches pre-expanded pages and draws them — so the two devices cannot
 * disagree about what is on Thursday.
 *
 * Two tiers, chosen by what the panel can do (see `MirrorTier`):
 *
 *  - **DATA** — the normal case. Fetch `/occurrences` pages, cache them by
 *    revision, draw locally with the same view code the wall uses. A month is a
 *    few kilobytes and a flip is instant once the page is cached.
 *  - **FRAME** — for a panel with no renderer. One PNG per revision from
 *    `/render`. A megabyte instead of a few kilobytes, which is why it is the
 *    fallback and not the default.
 *
 * Both tiers send taps identically: with the scene identity of the picture the
 * person was looking at, so the hub can refuse a tap measured against a frame it
 * has already replaced.
 *
 * What a mirror deliberately does *not* do: own a calendar, decide a setting, or
 * draw optimistically. Every setting it shows came from the hub, and a refused
 * tap means "fetch again", never "guess".
 */
class MirrorController(
    private val context: Context,
    private val scope: CoroutineScope,
) {

    /**
     * What the mirror has to say about itself.
     *
     * Separate states rather than one "connected" boolean, because the fixes
     * differ: a hub that moved needs re-pairing, a hub that is off needs waiting,
     * and a rejected pairing will never recover on its own.
     */
    enum class State {
        IDLE,
        /** First fetch in flight; nothing to show yet. */
        CONNECTING,
        /** Data (or a frame) on screen and the hub is answering. */
        LIVE,
        /** Had a hub, lost it; what is cached is still up but may be old. */
        OFFLINE,
        /** Paired once, but the hub refuses us — re-pair. */
        REJECTED,
    }

    data class View(
        val state: State = State.IDLE,
        val hubName: String = "",
        val tier: Tier = Tier.DATA,
        /** DATA tier: the occurrences for [month], ready to draw. */
        val month: YearMonth? = null,
        val occurrences: List<Occurrence> = emptyList(),
        /** FRAME tier: the last rendered picture. */
        val frame: android.graphics.Bitmap? = null,
        /** The scene identity a tap must quote back. */
        val sceneGen: String? = null,
        val revision: Long = 0L,
        val error: String? = null,
        /**
         * This panel's own settings, as the hub holds them.
         *
         * Only the values this screen overrode; everything else is the hub's and
         * arrives with the calendar data. Kept here rather than merged into the
         * wall's settings so a mirror cannot accidentally write one panel's font
         * scale over every other panel's.
         */
        val overrides: Map<String, String> = emptyMap(),
    )

    private val _view = MutableStateFlow(View())
    val view: StateFlow<View> = _view.asStateFlow()

    private var device: WallDevice? = null
    private var loopJob: Job? = null
    private var panelWidthPx: Int = 800
    private var panelHeightPx: Int = 480

    /** What the hub's revision was at the last successful poll or fetch. */
    @Volatile
    private var hubRevision: Long = 0L

    /** Set when a tap was refused as stale, so the loop fetches immediately. */
    @Volatile
    private var refetchRequested: Boolean = false

    /** Expander version the cached pages were built with; part of their identity. */
    @Volatile
    private var algo: Int = 0

    /**
     * Points the mirror at a hub and starts the loop. Safe to call again.
     *
     * [canRender] is the panel's own answer to "could I draw the month grid if you
     * gave me the data". The wall app always can; a browser harness passes false.
     */
    fun attach(
        target: WallDevice,
        panelWidthPx: Int,
        panelHeightPx: Int,
        canRender: Boolean = true,
        month: YearMonth = YearMonth.now(),
    ) {
        detach()
        device = target
        this.panelWidthPx = panelWidthPx
        this.panelHeightPx = panelHeightPx
        val tier = MirrorTier.choose(canRender)
        _view.value = View(
            state = State.CONNECTING,
            hubName = target.name,
            tier = tier,
            month = if (tier == Tier.DATA) month else null,
        )
        loopJob = scope.launch { run(tier) }
    }

    /** Stops the loop. The last data or frame stays available until cleared. */
    fun detach() {
        loopJob?.cancel()
        loopJob = null
        device = null
        if (_view.value.state != State.IDLE) {
            _view.value = _view.value.copy(state = State.IDLE)
        }
    }

    /** Tells the loop the month on screen changed, so it can fetch that page. */
    fun showMonth(month: YearMonth) {
        val current = _view.value
        if (current.month == month) return
        _view.value = current.copy(month = month)
        refetchRequested = true
    }

    /** Forces a fetch on the next pass; used after a local settings write. */
    fun nudge() {
        refetchRequested = true
    }

    /**
     * One loop for both tiers.
     *
     * The two tiers differ in what they fetch, not in when: both wait for the
     * hub's revision to move, and both back off on failure. Sharing the loop is
     * what keeps the retry and staleness behaviour from becoming two sets of
     * rules that drift.
     */
    private suspend fun run(tier: Tier) {
        var failures = 0
        while (scope.isActive) {
            val target = device ?: return
            val wantFetch = _view.value.state == State.CONNECTING ||
                refetchRequested ||
                MirrorPolicy.needsFrame(_view.value.revision, hubRevision)
            if (wantFetch) {
                refetchRequested = false
                try {
                    when (tier) {
                        Tier.DATA -> fetchData(target)
                        Tier.FRAME -> fetchFrame(target)
                    }
                    failures = 0
                } catch (e: Exception) {
                    failures++
                    val rejected = (e as? HubClient.Failure)?.code.let { it == 401 || it == 403 }
                    _view.value = _view.value.copy(
                        state = if (rejected) State.REJECTED else State.OFFLINE,
                        error = e.message,
                    )
                    // A rejected pairing never recovers on its own; retrying is a
                    // hot loop with a fixed outcome.
                    if (rejected) return
                }
            }
            delay(
                if (failures == 0) IDLE_WAIT_MS else MirrorPolicy.backoffMs(failures),
            )
        }
    }

    // ---- registration ------------------------------------------------------

    /**
     * Tells the hub this panel exists, and reads back its own settings.
     *
     * Registering is what makes a mirror a *screen object* on the hub rather than
     * an anonymous reader: a controller can then name this panel and change its
     * font scale without changing the kitchen's. Sent on every data fetch because
     * the hub's list is a picture of what is attached, and a panel that
     * reconnects after the hub restarted must reappear.
     *
     * Deliberately non-fatal. A hub that predates `/screens` answers 404; the
     * mirror then draws exactly as before, with the hub's settings. Refusing to
     * show a calendar because a *convenience* endpoint is missing would be a
     * regression in a working household.
     */
    private suspend fun registerSelf(target: WallDevice) {
        val id = panelId()
        try {
            val body = HubApi.ScreenRegister.newBuilder()
                .setId(id)
                .setName(panelName())
                .setTier(_view.value.tier.name.lowercase())
                .build()
                .toByteArray()
            withContext(Dispatchers.IO) { HubClient(context, target).post("/screens", body) }
        } catch (_: Exception) {
            // See above: a missing or refusing hub is not why a screen is blank.
        }
        try {
            val bytes = withContext(Dispatchers.IO) {
                HubClient(context, target).get("/screens", accept = OccurrencePage.PROTOBUF)
            }
            val list = HubApi.ScreenListResponse.parseFrom(bytes)
            val mine = list.screensList.firstOrNull { it.id == id } ?: return
            val overrides = mine.overridesList.associate { it.id to it.value }
            if (overrides != _view.value.overrides) {
                _view.value = _view.value.copy(overrides = overrides)
            }
        } catch (_: Exception) {
            // Same rule: the calendar is the product, the settings ride along.
        }
    }

    /**
     * This panel's identity on the hub: its own device fingerprint.
     *
     * Read from the same store the request signer uses, so the id the hub files
     * the screen under is the id the hub already authenticated. Anything else
     * would let two devices claim one screen.
     */
    private suspend fun panelId(): String =
        com.monthbird.app.data.SettingsStore.get(context)
            .identity().publicIdentity().fingerprint()

    private fun panelName(): String =
        (android.os.Build.MODEL ?: "").trim().ifEmpty { "Screen" }

    // ---- DATA tier ---------------------------------------------------------

    /**
     * Fetches the visible month (plus a page either side) and caches it.
     *
     * The prefetch is what makes a month flip instant: the page for the next
     * month is already in the cache before the finger arrives. Fetching only the
     * visible month means every flip flickers while the page travels.
     */
    private suspend fun fetchData(target: WallDevice) {
        registerSelf(target)
        val month = _view.value.month ?: YearMonth.now()
        val from = month.minusMonths(MirrorTier.PREFETCH_MONTHS.toLong()).atDay(1)
        val to = month.plusMonths(MirrorTier.PREFETCH_MONTHS.toLong())
            .atEndOfMonth()
        val zone = java.time.ZoneId.systemDefault().id
        val path = "/occurrences?from=$from&to=$to&zone=${java.net.URLEncoder.encode(zone, "UTF-8")}"
        val bytes = withContext(Dispatchers.IO) {
            HubClient(context, target).get(path, accept = OccurrencePage.PROTOBUF)
        }
        val page = OccurrencePage.parse(bytes) ?: error("unreadable occurrence page")
        hubRevision = page.revision
        algo = page.algo
        // The page covers three months; the visible one is what gets drawn, and
        // the neighbours are what the next flip will use. Keeping them all is the
        // whole point of asking for them.
        val visible = page.occurrences.filter {
            it.day.month == month.month && it.day.year == month.year
        }
        _view.value = _view.value.copy(
            state = State.LIVE,
            month = month,
            occurrences = visible,
            revision = page.revision,
            error = null,
        )
        // Case side: nothing to do. The cache is the page itself; a flip goes
        // through [showMonth], which refetches if the range moved outside what is
        // cached.
    }

    // ---- FRAME tier --------------------------------------------------------

    private suspend fun fetchFrame(target: WallDevice) {
        registerSelf(target)
        val (w, h) = MirrorPolicy.frameSize(panelWidthPx, panelHeightPx)
        var scene: String? = null
        // The scene identity lives in a header, readable only while the response
        // is open, so it is captured here rather than derived from the body.
        val bytes = HubClient(context, target).get(
            "/render?w=$w&h=$h&format=png",
            accept = "image/png",
            sealedReply = false,
            onResponse = { scene = it.header(HubClient.SCENE_HEADER) },
        )
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: error("render returned no image")
        _view.value = _view.value.copy(
            state = State.LIVE,
            frame = bitmap,
            sceneGen = scene,
            // A rendered frame's revision is the hub's; the header is the scene
            // identity, not a number, so the loop uses the last known one.
            revision = hubRevision,
            error = null,
        )
    }

    // ---- taps --------------------------------------------------------------

    /**
     * One tap, in frame coordinates.
     *
     * Returns the verdict so the caller can show "that picture was out of date"
     * rather than silently swallowing the touch. The coordinate is scaled by the
     * caller, which is the only place that knows the drawn size.
     */
    suspend fun tap(x: Int, y: Int): TapVerdict {
        val target = device ?: return TapVerdict.REFUSED
        val scene = _view.value.sceneGen
        if (!MirrorPolicy.shouldSendTap(scene)) {
            // No scene identity: the frame was never successfully fetched, so a
            // tap has no meaning. Refetching is the only useful response.
            refetchRequested = true
            return TapVerdict.REFETCH
        }
        return try {
            val body = HubApi.TapRequest.newBuilder()
                .setX(x)
                .setY(y)
                .setSceneGen(scene)
                .build()
                .toByteArray()
            val reply = withContext(Dispatchers.IO) {
                HubClient(context, target).post("/tap", body)
            }
            val tap = HubApi.TapResponse.parseFrom(reply)
            val verdict = MirrorPolicy.tapVerdict(tap.ok, tap.changed)
            // A refused tap means the picture moved; fetch before the person taps
            // the same spot again.
            if (verdict == TapVerdict.REFETCH) refetchRequested = true
            verdict
        } catch (e: HubClient.Failure) {
            // 400 is a stale scene, 401/403 is a pairing problem. Only the first
            // is recoverable by refetching.
            if (e.code == 401 || e.code == 403) TapVerdict.REFUSED
            else {
                refetchRequested = true
                TapVerdict.REFETCH
            }
        } catch (e: Exception) {
            refetchRequested = true
            TapVerdict.REFETCH
        }
    }

    /** The page a flip would need, already in hand when the prefetch worked. */
    fun cachedRange(): Pair<LocalDate, LocalDate>? {
        val month = _view.value.month ?: return null
        return month.minusMonths(MirrorTier.PREFETCH_MONTHS.toLong()).atDay(1) to
            month.plusMonths(MirrorTier.PREFETCH_MONTHS.toLong()).atEndOfMonth()
    }

    companion object {
        /**
         * How often the loop wakes to check whether the hub moved.
         *
         * Short enough that a revision pushed by the hub is drawn within a frame
         * or two, long enough that an idle mirror costs nothing. The actual
         * fetching is gated by the revision, so this is a poll of a number, not a
         * request.
         */
        private const val IDLE_WAIT_MS = 500L
    }
}
