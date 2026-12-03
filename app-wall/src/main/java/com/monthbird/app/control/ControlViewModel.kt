package com.monthbird.app.control

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ics.OccurrenceExpander
import com.monthbird.app.pro.ProModules
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class WallDevice(
    val name: String,
    val host: String,
    val port: Int,
    /** Stable wall identity reported by `/status`; null until first contact. */
    val unitId: String? = null,
    /** Pinned wall public identity; null for a legacy, unpaired wall. */
    val wallSignKey: String? = null,
    val wallSealKey: String? = null,
) {
    val baseUrl: String get() = "http://$host:$port"
    val paired: Boolean get() = !wallSignKey.isNullOrBlank() && !wallSealKey.isNullOrBlank()
}

data class WallMember(
    val fingerprint: String,
    val displayName: String,
    val avatar: String = "",
    val familyRole: String = "",
    val colorIndex: Int = 0,
    val role: String = "viewer",
)

data class WallSubscription(
    val id: String,
    val url: String,
    val name: String = "",
    val ownerFingerprint: String? = null,
    val ownerName: String = "",
    val colorIndex: Int = 0,
)

data class WallCalendar(
    val id: String,
    val name: String,
    val kind: String,
    val state: String,
    val parentId: String? = null,
    val ownerFingerprint: String? = null,
    val colorIndex: Int = 0,
    /** owner/admin/edit/read for this controller. */
    val access: String = "read",
    /** True when the shared wall renders this calendar. */
    val onWall: Boolean = true,
) {
    val isRoot: Boolean
        get() = id == com.monthbird.app.hub.model.CalendarNode.ROOT_ID &&
            parentId == null && state == "main"
    val canManage: Boolean get() = access == "owner" || access == "admin"
    val canToggleVisibility: Boolean get() = !isRoot && state == "main"
}

data class DeviceStatus(
    val revision: Long,
    /** Stable wall identity; null on older wall builds. */
    val unitId: String? = null,
    /** This controller's role on the wall; null on older wall builds. */
    val role: String? = null,
    /** Friendly wall name set on the device; null on older wall builds. */
    val deviceName: String? = null,
    val keepScreenOn: Boolean,
    val brightness: Int,
    val viewMode: String,
    val remindersEnabled: Boolean,
    val feeds: List<String>,
    val lastSync: Long,
    /** Everyone paired to this wall, with per-wall appearance. */
    val members: List<WallMember> = emptyList(),
    /** This controller's own member profile on this wall. */
    val me: WallMember? = null,
    /** Structured ICS subscriptions, grouped by owner in the UI. */
    val subscriptions: List<WallSubscription> = emptyList(),
    /** Calendar tree as seen by this controller, with effective access. */
    val calendars: List<WallCalendar> = emptyList(),
    /** Wall-side localization/display settings; null when the wall runs an older build. */
    val display: WallDisplay? = null,
    val screensaver: Boolean = false,
    val screensaverIdleMin: Int = 5,
    val screensaverIntervalS: Int = 300,
    val screensaverMode: String = "sequence",
    val screensaverPhotos: Int = 0,
    /** Locally-created events on the wall (empty on older wall builds). */
    val localEvents: List<LocalEvent> = emptyList(),
)

data class WallDisplay(
    val fontScale: String,
    /** Density multiplier from the wall's display-size picker (1.0 = native). */
    val uiScale: String,
    /** Native logical panel size (dp); 0 when the wall is an older build. */
    val panelW: Int = 0,
    val panelH: Int = 0,
    val language: String,
    val timezone: String,
    val clock24: Boolean,
    val weekStart: String,
    val tempUnit: String,
)

class ControlViewModel(app: android.app.Application) : androidx.lifecycle.AndroidViewModel(app) {

    companion object {
        private const val SERVICE_TYPE = "_monthbird._tcp."
        const val DEFAULT_PORT = 8734
        private const val BOUND_PREFS = "bound_devices"
        private const val BOUND_KEY = "devices"
        private const val PROFILE_PREFS = "controller_profile"
        private const val PROFILE_NAME = "display_name"
        private const val PROFILE_AVATAR = "avatar"

        /** Mutations that must be based on the revision the caller saw. */
        private val GUARDED_PATHS = setOf(
            "/calendars/unbind",
            "/calendars/share",
            "/calendars/revoke",
            "/controllers/role",
            "/controllers/remove",
            "/device/name",
        )
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /**
     * Endpoint probes need to fail fast: the tunnel candidate only starts
     * after the LAN head start, so a five-second connect timeout on a stale
     * LAN address would dominate the whole connect.
     */
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val _devices = MutableStateFlow<List<WallDevice>>(emptyList())
    val devices: StateFlow<List<WallDevice>> = _devices.asStateFlow()

    private val _selected = MutableStateFlow<WallDevice?>(null)
    val selected: StateFlow<WallDevice?> = _selected.asStateFlow()

    private val _status = MutableStateFlow<DeviceStatus?>(null)
    val status: StateFlow<DeviceStatus?> = _status.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Transient success line (e.g. "Sent to the wall"), auto-cleared. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Reachability of the selected wall unit (true after a successful call). */
    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    /** Path that currently reaches the wall (LAN or tunnel); null before a probe wins. */
    private val _endpoint = MutableStateFlow<WallEndpoint?>(null)
    val endpoint: StateFlow<WallEndpoint?> = _endpoint.asStateFlow()
    private var liveJob: kotlinx.coroutines.Job? = null
    private var liveDevice: WallDevice? = null
    private var liveBaseUrl: String? = null

    /** Durable content writes made while the wall was unreachable. */
    private val pendingOps by lazy { PendingOps(getApplication()) }
    private val flushing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Non-2xx reply; the wall's error text is already unsealed. */
    private class HttpFailure(val code: Int, message: String) : Exception(message)

    /**
     * Pre-expanded month pages. The controller paints whatever is cached for
     * the selected month immediately, then fetches the wall page; neighbours
     * are prefetched so a swipe usually hits the cache.
     */
    private val pageCache = OccurrencePageCache(6)
    private val _occurrences = MutableStateFlow<List<Occurrence>>(emptyList())
    val occurrences: StateFlow<List<Occurrence>> = _occurrences.asStateFlow()
    private val _occurrencesLoading = MutableStateFlow(false)
    val occurrencesLoading: StateFlow<Boolean> = _occurrencesLoading.asStateFlow()
    private var pageMonth: YearMonth? = null
    private var pageJob: Job? = null
    private val pageInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private var nsdManager: NsdManager? = null
    private val discovered = LinkedHashMap<String, WallDevice>()

    /** Devices previously bound (QR scan / manual connect), kept across launches. */
    private val _boundDevices = MutableStateFlow(loadBoundDevices())
    val boundDevices: StateFlow<List<WallDevice>> = _boundDevices.asStateFlow()

    private fun loadBoundDevices(): List<WallDevice> =
        runCatching {
            val prefs = getApplication<android.app.Application>()
                .getSharedPreferences(BOUND_PREFS, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(BOUND_KEY, "[]") ?: "[]")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                WallDevice(
                    name = o.getString("name"),
                    host = o.getString("host"),
                    port = o.getInt("port"),
                    unitId = o.optString("unit_id").takeIf { it.isNotBlank() },
                    wallSignKey = o.optString("wall_sign").takeIf { it.isNotBlank() },
                    wallSealKey = o.optString("wall_seal").takeIf { it.isNotBlank() },
                )
            }
        }.getOrDefault(emptyList())

    private fun saveBoundDevices(devices: List<WallDevice>) {
        runCatching {
            val arr = JSONArray()
            devices.forEach { d ->
                arr.put(JSONObject()
                    .put("name", d.name)
                    .put("host", d.host)
                    .put("port", d.port)
                    .put("unit_id", d.unitId ?: "")
                    .put("wall_sign", d.wallSignKey ?: "")
                    .put("wall_seal", d.wallSealKey ?: ""))
            }
            getApplication<android.app.Application>()
                .getSharedPreferences(BOUND_PREFS, Context.MODE_PRIVATE)
                .edit().putString(BOUND_KEY, arr.toString()).apply()
        }
    }

    /** Connects and remembers the device in the bound list (QR scan / manual entry). */
    fun bind(host: String, port: Int, name: String = host) {
        val (h, p) = parseHostPort(host, port, DEFAULT_PORT)
        if (h.isEmpty()) return
        // Rebinding the same address keeps the wall identity learned earlier.
        val known = _boundDevices.value.firstOrNull { it.host == h && it.port == p }
        bindDevice(
            WallDevice(
                name = if (name == host) h else name,
                host = h,
                port = p,
                unitId = known?.unitId,
                wallSignKey = known?.wallSignKey,
                wallSealKey = known?.wallSealKey,
            )
        )
    }

    /**
     * First contact from a scanned QR: proves the one-time secret to the wall,
     * stores the wall's public identity, then binds it as usual.
     */
    fun pairAndBind(
        payload: com.monthbird.app.pairing.PairingPayload,
        name: String = "",
    ) {
        val app = getApplication<android.app.Application>()
        val effectiveName = name.ifBlank { globalProfileName() }
        viewModelScope.launch(Dispatchers.IO) {
            val request = try {
                val identity = com.monthbird.app.data.SettingsStore.get(app).identity()
                com.monthbird.app.pairing.Pairing.request(payload, identity, effectiveName)
            } catch (e: Exception) {
                _message.value = app.getString(com.monthbird.app.R.string.pairing_failed)
                return@launch
            }
            val body = JSONObject()
                .put("unit_id", request.unitId)
                .put("name", request.name)
                .put("sign_key", request.phoneSignKey)
                .put("seal_key", request.phoneSealKey)
                .put("timestamp", request.timestamp)
                .put("proof", request.proof)
            val ok = runCatching {
                val http = Request.Builder()
                    .url("http://${payload.host}:${payload.port}/pair")
                    .post(body.toString().toRequestBody(jsonType))
                    .build()
                client.newCall(http).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    true
                }
            }.getOrDefault(false)
            if (!ok) {
                _message.value = app.getString(com.monthbird.app.R.string.pairing_failed)
                return@launch
            }
            withContext(Dispatchers.Main) {
                bindDevice(
                    WallDevice(
                        name = payload.unitId.take(8),
                        host = payload.host,
                        port = payload.port,
                        unitId = payload.unitId,
                        wallSignKey = payload.wallSignKey,
                        wallSealKey = payload.wallSealKey,
                    )
                )
            }
        }
    }

    /** Manual fallback for cameras that cannot scan: paste the QR text. */
    fun pairWithCode(raw: String) {
        val payload = com.monthbird.app.pairing.PairingPayload.parse(raw.trim())
        if (payload == null) {
            _message.value = getApplication<android.app.Application>()
                .getString(com.monthbird.app.R.string.pairing_failed)
            return
        }
        pairAndBind(payload)
    }

    // ---------------------------------------------------------------- profile

    /** Controller-wide default identity; used for new pairings. */
    fun globalProfileName(): String {
        val prefs = getApplication<android.app.Application>()
            .getSharedPreferences(PROFILE_PREFS, android.content.Context.MODE_PRIVATE)
        return prefs.getString(PROFILE_NAME, "").orEmpty().ifBlank {
            android.os.Build.MODEL ?: "Phone"
        }
    }

    fun globalProfileAvatar(): String {
        val prefs = getApplication<android.app.Application>()
            .getSharedPreferences(PROFILE_PREFS, android.content.Context.MODE_PRIVATE)
        return prefs.getString(PROFILE_AVATAR, "").orEmpty()
    }

    fun setGlobalProfile(name: String, avatar: String) {
        getApplication<android.app.Application>()
            .getSharedPreferences(PROFILE_PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString(PROFILE_NAME, name.trim().take(32))
            .putString(PROFILE_AVATAR, avatar.trim().take(8))
            .apply()
    }

    /**
     * Updates how this controller looks on the currently selected wall. Name,
     * avatar, family role and colour are per wall; the local profile above is
     * only the default for the next pairing.
     */
    fun updateMyProfile(
        displayName: String,
        avatar: String,
        familyRole: String,
        colorIndex: Int,
    ) {
        val device = _selected.value ?: return
        val body = JSONObject()
            .put("display_name", displayName.trim())
            .put("avatar", avatar.trim())
            .put("family_role", familyRole.trim())
            .put("color_index", colorIndex)
        post(device, "/profile", body) { refreshStatus() }
    }

    fun renameWall(name: String) {
        val device = _selected.value ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        post(device, "/device/name", JSONObject().put("name", trimmed)) { refreshStatus() }
    }

    /** Detaches a child calendar; the family root is refused by the wall. */
    fun unbindCalendar(id: String) {
        val device = _selected.value ?: return
        post(device, "/calendars/unbind", JSONObject().put("id", id)) { refreshStatus() }
    }

    /**
     * Moves a calendar between the shared wall and "just me". Binding is
     * sharing: once on the wall, every member of this wall sees it.
     */
    fun setCalendarVisibility(id: String, onWall: Boolean) {
        val device = _selected.value ?: return
        post(
            device,
            "/calendars/visibility",
            JSONObject().put("id", id).put("on_wall", onWall),
        ) { refreshStatus() }
    }

    fun shareCalendar(id: String, granteeFingerprint: String, access: String) {
        val device = _selected.value ?: return
        post(
            device,
            "/calendars/share",
            JSONObject()
                .put("id", id)
                .put("grantee_fp", granteeFingerprint)
                .put("access", access),
        ) { refreshStatus() }
    }

    fun revokeCalendar(id: String, granteeFingerprint: String) {
        val device = _selected.value ?: return
        post(
            device,
            "/calendars/revoke",
            JSONObject().put("id", id).put("grantee_fp", granteeFingerprint),
        ) { refreshStatus() }
    }

    private fun bindDevice(device: WallDevice) {
        liveJob?.cancel()
        liveJob = null
        resetPageCache()
        val updated = listOf(device) + _boundDevices.value.filter {
            it.host != device.host || it.port != device.port
        }
        _boundDevices.value = updated
        saveBoundDevices(updated)
        _selected.value = device
        // A newly bound device must never inherit the previous one's status.
        _status.value = null
        _online.value = false
        _endpoint.value = null
        refreshStatus()
    }

    fun unbind(device: WallDevice) {
        pendingOps.removeFor(device.host, device.port)
        val updated = _boundDevices.value.filter { it.host != device.host || it.port != device.port }
        _boundDevices.value = updated
        saveBoundDevices(updated)
        if (_selected.value == device) clearSelection()
    }

    /** Starts (or restarts) mDNS discovery. Call from the UI with a context. */
    fun startDiscovery(context: Context) {
        val manager = nsdManager ?: (context.applicationContext
            .getSystemService(Context.NSD_SERVICE) as NsdManager).also { nsdManager = it }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(regType: String) {}
            override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.discovery_failed, errorCode)
            }
            override fun onStopDiscoveryFailed(regType: String, errorCode: Int) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress ?: return
                        val device = WallDevice(info.serviceName, host, info.port)
                        synchronized(discovered) { discovered[device.name] = device }
                        _devices.value = synchronized(discovered) { discovered.values.toList() }
                    }
                })
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                synchronized(discovered) { discovered.remove(serviceInfo.serviceName) }
                _devices.value = synchronized(discovered) { discovered.values.toList() }
            }
        }
        runCatching { manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.discovery_unavailable)
            }
    }

    /** Fallback when mDNS is unavailable on the device: connect by host:port directly. */
    fun connectTo(host: String, port: Int) {
        val (h, p) = parseHostPort(host, port, DEFAULT_PORT)
        if (h.isEmpty()) return
        bind(h, p)
    }

    fun select(device: WallDevice) {
        liveJob?.cancel()
        liveJob = null
        resetPageCache()
        // Repair entries saved by older builds that stored "host:port" as host.
        val (h, p) = parseHostPort(device.host, device.port, DEFAULT_PORT)
        _selected.value = if (h == device.host && p == device.port) device
        else device.copy(host = h, port = p)
        // Never show another device's stale status under this device's name.
        _status.value = null
        _online.value = false
        _endpoint.value = null
        refreshStatus()
    }

    fun clearSelection() {
        liveJob?.cancel()
        liveJob = null
        resetPageCache()
        _selected.value = null
        _status.value = null
        _endpoint.value = null
    }

    /**
     * Show a month from the pre-expanded page cache. A hit paints immediately
     * (the wall is not asked again); a miss fetches the range and prefetches
     * the two neighbouring months in the background.
     */
    fun showMonth(month: YearMonth) {
        pageMonth = month
        requestMonth(month, prefetch = true)
    }

    fun refreshMonth() {
        pageMonth?.let { requestMonth(it, prefetch = false) }
    }

    private fun zoneForPages(): String =
        _status.value?.display?.timezone?.takeIf { it.isNotBlank() }
            ?: ZoneId.systemDefault().id

    private fun monthWindow(month: YearMonth): Pair<LocalDate, LocalDate> =
        month.atDay(1).minusDays(10) to month.plusMonths(1).atDay(1).plusDays(10)

    private fun requestMonth(month: YearMonth, prefetch: Boolean) {
        val device = _selected.value ?: return
        val endpoint = _endpoint.value ?: return
        val revision = _status.value?.revision ?: return
        val zone = zoneForPages()
        val wallKey = device.unitId ?: "${device.host}:${device.port}"
        val (from, to) = monthWindow(month)
        val key = OccurrencePageKey(
            wallKey, revision, OccurrenceExpander.VERSION, zone, from, to,
        )

        val cached = pageCache.get(key)
        if (cached != null) {
            if (pageMonth == month) _occurrences.value = cached
            if (prefetch) prefetchNeighbours(month, device, endpoint, wallKey, zone, revision)
            return
        }
        // Stale-but-same-range page: paint it so the swipe is immediate, then
        // replace it when the fresh revision arrives.
        pageCache.getAny(wallKey, zone, from, to)?.let {
            if (pageMonth == month) _occurrences.value = it
        }

        pageJob?.cancel()
        pageJob = viewModelScope.launch(Dispatchers.IO) {
            _occurrencesLoading.value = true
            try {
                val path = occurrencesPath(from, to, zone)
                val bytes = runCatching {
                    execute(
                        client, device, endpoint.baseUrl, "GET", path,
                        accept = OccurrencePage.PROTOBUF,
                    )
                }.getOrNull() ?: return@launch
                val page = OccurrencePage.parse(bytes) ?: return@launch
                pageCache.put(
                    OccurrencePageKey(
                        wallKey, page.revision, page.algo, page.zone, page.from, page.to,
                    ),
                    page.occurrences,
                )
                if (pageMonth == month) _occurrences.value = page.occurrences
                if (prefetch) {
                    prefetchNeighbours(month, device, endpoint, wallKey, zone, page.revision)
                }
            } finally {
                _occurrencesLoading.value = false
            }
        }
    }

    private fun prefetchNeighbours(
        month: YearMonth,
        device: WallDevice,
        endpoint: WallEndpoint,
        wallKey: String,
        zone: String,
        revision: Long,
    ) {
        for (delta in longArrayOf(-1, 1)) {
            val target = month.plusMonths(delta)
            val (from, to) = monthWindow(target)
            val key = OccurrencePageKey(
                wallKey, revision, OccurrenceExpander.VERSION, zone, from, to,
            )
            if (pageCache.get(key) != null) continue
            val flight = "$wallKey|$revision|$zone|$from|$to"
            if (!pageInFlight.add(flight)) continue
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val bytes = runCatching {
                        execute(
                            client, device, endpoint.baseUrl, "GET",
                            occurrencesPath(from, to, zone),
                            accept = OccurrencePage.PROTOBUF,
                        )
                    }.getOrNull() ?: return@launch
                    val page = OccurrencePage.parse(bytes) ?: return@launch
                    pageCache.put(
                        OccurrencePageKey(
                            wallKey, page.revision, page.algo, page.zone, page.from, page.to,
                        ),
                        page.occurrences,
                    )
                } finally {
                    pageInFlight.remove(flight)
                }
            }
        }
    }

    private fun occurrencesPath(from: LocalDate, to: LocalDate, zone: String): String =
        "/occurrences?from=$from&to=$to&zone=${URLEncoder.encode(zone, "UTF-8")}"

    private fun resetPageCache() {
        pageJob?.cancel()
        pageJob = null
        pageMonth = null
        _occurrences.value = emptyList()
        pageCache.clear()
        pageInFlight.clear()
    }

    fun refreshStatus() {
        val device = _selected.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            // Reuse the working path; only re-run the LAN/tunnel race when
            // there is none or the previous one stopped answering.
            val active = _endpoint.value
            val hit = active?.let { endpoint ->
                runCatching {
                    ProbeHit(
                        endpoint,
                        JSONObject(
                            executeText(client, device, endpoint.baseUrl, "GET", "/status")
                        ),
                    )
                }.getOrNull()
            } ?: resolve(device)
            if (hit == null) {
                if (_selected.value == device) {
                    _online.value = false
                    _endpoint.value = null
                }
                return@launch
            }
            // A slow reply for a device the user already left must not paint
            // itself over the newly selected one.
            if (_selected.value != device) return@launch
            _endpoint.value = hit.endpoint
            applyStatus(device, hit.body)
        }
    }

    private data class ProbeHit(val endpoint: WallEndpoint, val body: JSONObject)

    /**
     * LAN first with a short head start; the tunnel candidate only starts if
     * LAN has not answered by then. First successful `/status` wins, so a
     * reachable LAN address always beats the tunnel.
     */
    private suspend fun resolve(device: WallDevice): ProbeHit? = coroutineScope {
        val lan = WallEndpoint(device.host, device.port, EndpointKind.LAN)
        val tunnel = EndpointPolicy.tunnelEndpoint(
            runCatching { ProModules.tunnel?.endpointFor(device.unitId ?: device.host) }.getOrNull()
        )
        val winner = CompletableDeferred<ProbeHit?>()
        val probes = EndpointPolicy.candidates(lan, tunnel).map { endpoint ->
            launch {
                if (endpoint.kind == EndpointKind.TUNNEL) {
                    delay(EndpointPolicy.LAN_HEAD_START_MS)
                    if (winner.isCompleted) return@launch
                }
                val body = runCatching {
                    JSONObject(
                        executeText(probeClient, device, endpoint.baseUrl, "GET", "/status")
                    )
                }.getOrNull()
                if (body != null) winner.complete(ProbeHit(endpoint, body))
            }
        }
        launch {
            probes.forEach { it.join() }
            if (!winner.isCompleted) winner.complete(null)
        }
        winner.await()
    }

    private fun parseMember(o: JSONObject): WallMember = WallMember(
        fingerprint = o.optString("fingerprint"),
        displayName = o.optString("display_name").ifBlank { "Member" },
        avatar = o.optString("avatar"),
        familyRole = o.optString("family_role"),
        colorIndex = o.optInt("color_index", 0)
            .mod(com.monthbird.app.hub.model.MemberProfile.COLOR_COUNT),
        role = o.optString("role", "viewer"),
    )

    private fun applyStatus(device: WallDevice, body: JSONObject) {
        _message.value = null
        val reported = body.getJSONObject("reported")
        val unitId = body.optString("unit_id").takeIf { it.isNotBlank() }
        val previousRevision = _status.value?.revision
        val reportedEvents = reported.optJSONArray("local_events")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(LocalEvent::fromJson)
            }
        } ?: emptyList()
        _status.value = DeviceStatus(
            revision = body.getLong("revision"),
            unitId = unitId,
            role = body.optString("role").takeIf { it.isNotBlank() },
            deviceName = body.optString("device_name").takeIf { it.isNotBlank() },
            members = body.optJSONArray("members")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let(::parseMember)
                }
            } ?: emptyList(),
            me = body.optJSONObject("me")?.let(::parseMember),
            subscriptions = body.optJSONArray("subscriptions")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val url = o.optString("url")
                    if (url.isBlank()) return@mapNotNull null
                    WallSubscription(
                        id = o.optString("id").ifBlank { url },
                        url = url,
                        name = o.optString("name"),
                        ownerFingerprint = o.optString("owner_fp").takeIf { it.isNotBlank() },
                        ownerName = o.optString("owner_name"),
                        colorIndex = o.optInt("color_index", 0)
                            .mod(com.monthbird.app.hub.model.MemberProfile.COLOR_COUNT),
                    )
                }
            } ?: emptyList(),
            calendars = body.optJSONArray("calendars")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val id = o.optString("id")
                    if (id.isBlank()) return@mapNotNull null
                    WallCalendar(
                        id = id,
                        name = o.optString("name").ifBlank { "Calendar" },
                        kind = o.optString("kind", "local"),
                        state = o.optString("state", "main"),
                        parentId = o.optString("parent_id").takeIf { it.isNotBlank() },
                        ownerFingerprint = o.optString("owner_fp").takeIf { it.isNotBlank() },
                        colorIndex = o.optInt("color_index", 0)
                            .mod(com.monthbird.app.hub.model.MemberProfile.COLOR_COUNT),
                        access = o.optString("access", "read"),
                        onWall = o.optBoolean("on_wall", true),
                    )
                }
            } ?: emptyList(),
            keepScreenOn = reported.getBoolean("keep_screen_on"),
            brightness = reported.optInt("brightness", 100),
            viewMode = reported.optString("view_mode", "month"),
            remindersEnabled = reported.optBoolean("reminders_enabled", true),
            feeds = reported.getJSONArray("feeds").let { arr ->
                (0 until arr.length()).map { arr.getString(it) }
            },
            lastSync = reported.getLong("last_sync"),
            screensaver = reported.optBoolean("screensaver", false),
            screensaverIdleMin = reported.optInt("screensaver_idle_min", 5),
            screensaverIntervalS = reported.optInt("screensaver_interval_s", 300),
            screensaverMode = reported.optString("screensaver_mode", "sequence"),
            screensaverPhotos = reported.optInt("screensaver_photos", 0),
            localEvents = mergePending(reportedEvents, device),
            display = reported.optJSONObject("display")?.let { d ->
                WallDisplay(
                    fontScale = d.optString("font_scale", "1.0"),
                    uiScale = d.optString("ui_scale", "1.0"),
                    panelW = d.optInt("panel_w", 0),
                    panelH = d.optInt("panel_h", 0),
                    language = d.optString("language", ""),
                    timezone = d.optString("timezone", ""),
                    clock24 = d.optBoolean("clock_24", true),
                    weekStart = d.optString("week_start", ""),
                    tempUnit = d.optString("temp_unit", "C"),
                )
            },
        )
        // Publish the parsed snapshot before flipping the online flag: readers
        // that wait for "online" must always see a non-null status.
        _online.value = true
        // A live revision change (another controller edited an event) refreshes
        // the visible page without the user tapping anything.
        val visibleMonth = pageMonth
        if (visibleMonth != null &&
            (previousRevision != _status.value?.revision || _occurrences.value.isEmpty())
        ) {
            requestMonth(visibleMonth, prefetch = false)
        }
        // Learn the wall identity once and persist it: it is what the tunnel
        // provider uses to hand back a local endpoint. A friendly wall name
        // learned later also replaces the mDNS/unit-id label.
        val friendlyName = body.optString("device_name").takeIf { it.isNotBlank() }
        if (unitId != null &&
            (unitId != device.unitId || (friendlyName != null && friendlyName != device.name))
        ) {
            val updated = device.copy(
                unitId = unitId,
                name = friendlyName ?: device.name,
            )
            if (_selected.value == device) _selected.value = updated
            val list = _boundDevices.value.map {
                if (it.host == device.host && it.port == device.port) updated else it
            }
            _boundDevices.value = list
            saveBoundDevices(list)
        }
        startLiveSync(device)
        flushPending(device)
    }

    /**
     * Overlay queued event writes on the wall snapshot. Without this, a status
     * refresh between "queued" and "replayed" would make the user's event
     * disappear even though it is still in the queue.
     */
    private fun mergePending(events: List<LocalEvent>, device: WallDevice): List<LocalEvent> {
        var out = events
        for (op in pendingOps.forDevice(device.host, device.port)) {
            if (op.path != "/events") continue
            val body = runCatching { JSONObject(op.body) }.getOrNull() ?: continue
            body.optJSONObject("add")?.let { add ->
                LocalEvent.fromJson(add)?.let { event ->
                    out = out.filterNot { it.id == event.id } + event
                }
            }
            body.optString("remove").takeIf { it.isNotBlank() }?.let { id ->
                out = out.filterNot { it.id == id }
            }
        }
        return out
    }

    /**
     * Replays queued writes for [device] in order. Repeated op ids are safe:
     * the wall returns the revision it already produced instead of applying the
     * mutation twice. A 4xx answer means the op can never succeed now (access
     * revoked, calendar unbound), so it is dropped and the refreshed status is
     * treated as the truth; a network error keeps the rest for the next
     * reconnect.
     */
    private fun flushPending(device: WallDevice) {
        if (pendingOps.forDevice(device.host, device.port).isEmpty()) return
        if (!flushing.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            var applied = false
            try {
                val endpoint = _endpoint.value ?: return@launch
                for (op in pendingOps.forDevice(device.host, device.port)) {
                    val result = runCatching {
                        execute(
                            client, device, endpoint.baseUrl, "POST", op.path,
                            op.body.toByteArray(Charsets.UTF_8),
                        )
                    }
                    when (val failure = result.exceptionOrNull()) {
                        null -> {
                            pendingOps.remove(op.id)
                            applied = true
                        }
                        is HttpFailure -> {
                            // Permanent refusal: drop the op, keep the queue moving.
                            pendingOps.remove(op.id)
                            applied = true
                        }
                        else -> break
                    }
                }
            } finally {
                flushing.set(false)
            }
            if (applied) withContext(Dispatchers.Main) {
                if (_selected.value?.host == device.host &&
                    _selected.value?.port == device.port
                ) {
                    refreshStatus()
                }
            }
        }
    }

    /**
     * Long-polls `/live` while this wall is selected. A revision change pulls a
     * fresh `/status`; this is what makes a second controller see edits without
     * tapping refresh. Reconnects back off and retries instead of giving up.
     */
    private fun startLiveSync(device: WallDevice) {
        val endpoint = _endpoint.value ?: return
        if (liveJob?.isActive == true &&
            liveDevice?.host == device.host &&
            liveDevice?.port == device.port &&
            liveBaseUrl == endpoint.baseUrl
        ) return
        liveJob?.cancel()
        liveDevice = device
        liveBaseUrl = endpoint.baseUrl
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (_selected.value?.host != device.host || _selected.value?.port != device.port) break
                val rev = _status.value?.revision ?: break
                val text = runCatching {
                    executeText(
                        client, device, endpoint.baseUrl, "GET", "/live?since=$rev&wait=8",
                    )
                }.getOrNull()
                if (text == null) {
                    delay(2_500)
                    continue
                }
                val changed = runCatching { JSONObject(text).optBoolean("changed") }
                    .getOrDefault(false)
                if (changed) refreshStatus() else delay(250)
            }
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        val device = _selected.value ?: return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("keep_screen_on", enabled))) {
            refreshStatus()
        }
    }

    fun setBrightness(percent: Int) {
        val device = _selected.value ?: return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("brightness", percent))) {
            refreshStatus()
        }
    }

    fun setViewMode(mode: String) {
        val device = _selected.value ?: return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("view_mode", mode))) {
            refreshStatus()
        }
    }

    fun setReminders(enabled: Boolean) {
        val device = _selected.value ?: return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("reminders_enabled", enabled))) {
            refreshStatus()
        }
    }

    fun addLocalEvent(event: LocalEvent) {
        val device = _selected.value ?: return
        // The wall is authoritative, but the controller paints first: assign
        // the id here, show the row immediately, then let /status confirm it.
        val isUpdate = event.id.isNotBlank()
        val saved = if (isUpdate) event else
            event.copy(id = java.util.UUID.randomUUID().toString())
        _status.value = _status.value?.let { s ->
            s.copy(localEvents = s.localEvents.filterNot { it.id == saved.id } + saved)
        }
        val body = JSONObject().put(if (isUpdate) "update" else "add", saved.toJson())
        post(device, "/events", body, queueOffline = true) { refreshStatus() }
    }

    fun removeLocalEvent(id: String) {
        val device = _selected.value ?: return
        _status.value = _status.value?.let { s ->
            s.copy(localEvents = s.localEvents.filterNot { it.id == id })
        }
        post(device, "/events", JSONObject().put("remove", id), queueOffline = true) {
            refreshStatus()
        }
    }

    fun addFeed(
        url: String,
        ownerFingerprint: String? = null,
        name: String = "",
    ) {
        val device = _selected.value ?: return
        if (url.isBlank()) return
        val body = JSONObject().put("url", url.trim()).put("name", name.trim())
        if (!ownerFingerprint.isNullOrBlank()) body.put("owner_fp", ownerFingerprint)
        post(device, "/feeds", body) { refreshStatus() }
    }

    /** Remove by stable id, or by URL for entries created by older builds. */
    fun removeFeed(idOrUrl: String) {
        val device = _selected.value ?: return
        post(device, "/feeds", JSONObject().put("remove", idOrUrl)) { refreshStatus() }
    }

    /** Message board: leaves a note on the wall unit (home strip + screensaver). */
    fun sendMessage(text: String) {
        val device = _selected.value ?: return
        if (text.isBlank()) return
        post(device, "/message", JSONObject().put("text", text.trim())) {
            _notice.value = getApplication<android.app.Application>()
                .getString(com.monthbird.app.R.string.note_sent)
            viewModelScope.launch {
                kotlinx.coroutines.delay(2_500)
                _notice.value = null
            }
        }
    }

    /** Pushes one image to the wall's screensaver directory (raw body). */
    fun uploadPhoto(uri: android.net.Uri) {
        val device = _selected.value ?: return
        val app = getApplication<android.app.Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes == null) {
                _notice.value = app.getString(com.monthbird.app.R.string.photo_failed)
                return@launch
            }
            if (bytes.size > 12 * 1024 * 1024) {
                _notice.value = app.getString(com.monthbird.app.R.string.photo_too_large)
                return@launch
            }
            val mime = app.contentResolver.getType(uri) ?: "image/jpeg"
            val baseUrl = (_endpoint.value
                ?: WallEndpoint(device.host, device.port, EndpointKind.LAN)).baseUrl
            runCatching {
                execute(client, device, baseUrl, "POST", "/photo", bytes, mime.toMediaType())
            }.onSuccess {
                _online.value = true
                _notice.value = app.getString(com.monthbird.app.R.string.photo_sent)
                withContext(Dispatchers.Main) { refreshStatus() }
                kotlinx.coroutines.delay(2_500)
                _notice.value = null
            }.onFailure {
                _notice.value = app.getString(com.monthbird.app.R.string.photo_failed)
            }
        }
    }

    fun setScreensaver(on: Boolean) {
        val device = _selected.value ?: return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("screensaver", on))) {
            refreshStatus()
        }
    }

    fun setScreensaverIdle(minutes: Int) {
        val device = _selected.value ?: return
        post(device, "/settings",
            JSONObject().put("desired", JSONObject().put("screensaver_idle_min", minutes))) {
            refreshStatus()
        }
    }

    fun setScreensaverInterval(seconds: Int) {
        val device = _selected.value ?: return
        post(device, "/settings",
            JSONObject().put("desired", JSONObject().put("screensaver_interval_s", seconds))) {
            refreshStatus()
        }
    }

    fun setScreensaverMode(mode: String) {
        val device = _selected.value ?: return
        post(device, "/settings",
            JSONObject().put("desired", JSONObject().put("screensaver_mode", mode))) {
            refreshStatus()
        }
    }

    /** Pushes display/localization settings to the wall unit. */
    fun setDisplay(vararg pairs: Pair<String, Any?>) {
        val device = _selected.value ?: return
        val d = JSONObject()
        pairs.forEach { (k, v) -> if (v != null) d.put(k, v) }
        if (d.length() == 0) return
        post(device, "/settings", JSONObject().put("desired", JSONObject().put("display", d))) {
            refreshStatus()
        }
    }

    /** Back to the role picker (single app, two roles). */
    fun clearRole() {
        viewModelScope.launch {
            com.monthbird.app.data.SettingsStore.get(getApplication()).setRole("")
        }
    }

    fun triggerRefresh() {
        val device = _selected.value ?: return
        post(device, "/refresh", JSONObject()) { refreshStatus() }
    }

    private fun post(
        device: WallDevice,
        path: String,
        body: JSONObject,
        queueOffline: Boolean = false,
        onDone: () -> Unit,
    ) {
        // Every mutation carries an op id; a replay after a lost reply (or a
        // queued offline write) must not apply the change twice.
        if (body.optString("op_id").isBlank()) {
            body.put("op_id", java.util.UUID.randomUUID().toString())
        }
        // Management changes state the caller already saw: if the wall moved on
        // in the meantime (another phone changed the same resource), a 409 is
        // better than silently overwriting. Data-plane writes stay
        // last-write-wins: two phones typing different events never conflict.
        if (path in GUARDED_PATHS && !body.has("base_rev")) {
            body.put("base_rev", _status.value?.revision ?: 0L)
        }
        // Disconnected wall unit: fail fast with a clear prompt instead of
        // attempting a doomed request and showing a network error. Durable
        // content (events) is queued instead of thrown away.
        if (_online.value != true) {
            if (queueOffline) {
                queue(device, path, body)
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.offline_queued)
            } else {
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.not_connected)
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val baseUrl = (_endpoint.value
                ?: WallEndpoint(device.host, device.port, EndpointKind.LAN)).baseUrl
            runCatching {
                execute(
                    client,
                    device,
                    baseUrl,
                    "POST",
                    path,
                    body.toString().toByteArray(Charsets.UTF_8),
                )
            }.onSuccess {
                _online.value = true
                _message.value = null
                withContext(Dispatchers.Main) { onDone() }
            }.onFailure { error ->
                if (_selected.value != device) return@onFailure
                when {
                    // The wall changed first: keep the connection, show its
                    // revision, and let the refresh paint the new truth.
                    error is HttpFailure && error.code == 409 -> {
                        _message.value = getApplication<android.app.Application>()
                            .getString(com.monthbird.app.R.string.sync_conflict)
                        withContext(Dispatchers.Main) { refreshStatus() }
                    }
                    error is HttpFailure -> {
                        _message.value = httpMessage(error)
                        withContext(Dispatchers.Main) { refreshStatus() }
                    }
                    queueOffline -> {
                        _online.value = false
                        _endpoint.value = null
                        queue(device, path, body)
                        _message.value = getApplication<android.app.Application>()
                            .getString(com.monthbird.app.R.string.offline_queued)
                    }
                    else -> {
                        _online.value = false
                        _endpoint.value = null
                        _message.value = getApplication<android.app.Application>()
                            .getString(com.monthbird.app.R.string.not_connected)
                    }
                }
            }
        }
    }

    private fun queue(device: WallDevice, path: String, body: JSONObject) {
        pendingOps.add(
            PendingOps.Op(
                id = body.optString("op_id"),
                host = device.host,
                port = device.port,
                path = path,
                body = body.toString(),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** Wall error text from the sealer's plaintext JSON, or a generic prompt. */
    private fun httpMessage(error: HttpFailure): String {
        val detail = runCatching {
            JSONObject(error.message.orEmpty()).optString("error")
        }.getOrNull()
        return detail?.takeIf { it.isNotBlank() }
            ?: getApplication<android.app.Application>()
                .getString(com.monthbird.app.R.string.not_connected)
    }

    /**
     * One signed request/response round trip. When the wall is paired the
     * request carries the controller signature and the wall's response
     * signature must verify against the pinned identity.
     */
    private suspend fun execute(
        http: OkHttpClient,
        device: WallDevice,
        baseUrl: String,
        method: String,
        path: String,
        body: ByteArray = ByteArray(0),
        contentType: MediaType = jsonType,
        accept: String = "application/json",
    ): ByteArray {
        val builder = Request.Builder().url("$baseUrl$path")
        // Query params (since/wait) are pagination hints; sign/seal the path.
        val signedPath = path.substringBefore('?')
        val identity = if (device.paired) {
            com.monthbird.app.data.SettingsStore.get(getApplication()).identity()
        } else null
        val fingerprint = identity?.publicIdentity()?.fingerprint()
        val sealable = identity != null &&
            !device.wallSealKey.isNullOrBlank() &&
            path != "/pair"

        // Request bodies travel sealed (except /pair bootstrap and /photo,
        // whose payload is a binary image by design). Signatures cover the
        // bytes on the wire; the wall unseals before routing.
        var wireBody = body
        if (sealable && method == "POST" && path != "/photo") {
            val recipient = com.monthbird.app.crypto.PublicIdentity(
                device.wallSignKey.orEmpty(), device.wallSealKey.orEmpty(),
            )
            val cipher = identity!!.seal(
                recipient, body,
                com.monthbird.app.pairing.SealedEnvelope
                    .requestContext(method, signedPath, fingerprint!!),
            )
            wireBody = com.monthbird.app.pairing.SealedEnvelope
                .wrap(cipher).toByteArray(Charsets.UTF_8)
        }

        var nonce: String? = null
        if (identity != null && fingerprint != null) {
            val signed = com.monthbird.app.pairing.RequestAuth.sign(
                identity, method, signedPath, wireBody,
            )
            nonce = signed.nonce
            builder.addHeader("X-MB-FP", signed.fingerprint)
            builder.addHeader("X-MB-TS", signed.timestamp.toString())
            builder.addHeader("X-MB-NONCE", signed.nonce)
            builder.addHeader("X-MB-SIG", signed.signature)
            if (sealable) builder.addHeader(com.monthbird.app.pairing.SealedEnvelope.HEADER, "1")
        }
        builder.header("Accept", accept)
        if (method == "GET") {
            builder.get()
        } else {
            builder.method(method, wireBody.toRequestBody(contentType))
        }
        http.newCall(builder.build()).execute().use { resp ->
            // Read bytes, not text: a page may be protobuf, and decoding a
            // binary body to a String corrupts it irreversibly.
            val raw = resp.body?.bytes() ?: ByteArray(0)
            // Error bodies are sealed and signed too, so open and verify them
            // before deciding: a 409 carries the revision the caller must see.
            val plain = if (
                identity != null && fingerprint != null &&
                resp.header(com.monthbird.app.pairing.SealedEnvelope.HEADER) == "1"
            ) {
                val cipher = com.monthbird.app.pairing.SealedEnvelope
                    .ciphertext(String(raw, Charsets.UTF_8))
                    ?: error("sealed response malformed")
                identity.open(
                    cipher,
                    com.monthbird.app.pairing.SealedEnvelope
                        .responseContext(method, signedPath, fingerprint),
                ) ?: error("cannot open sealed response")
            } else raw
            if (device.paired && !verifyWallSignature(device, resp, plain, nonce.orEmpty())) {
                error("wall signature invalid")
            }
            if (!resp.isSuccessful) {
                throw HttpFailure(resp.code, String(plain, Charsets.UTF_8))
            }
            return plain
        }
    }

    /** Text response for the many endpoints that are still JSON documents. */
    private suspend fun executeText(
        http: OkHttpClient,
        device: WallDevice,
        baseUrl: String,
        method: String,
        path: String,
        body: ByteArray = ByteArray(0),
        contentType: MediaType = jsonType,
        accept: String = "application/json",
    ): String = String(
        execute(http, device, baseUrl, method, path, body, contentType, accept),
        Charsets.UTF_8,
    )

    private fun verifyWallSignature(
        device: WallDevice,
        response: okhttp3.Response,
        body: ByteArray,
        requestNonce: String,
    ): Boolean {
        val signKey = device.wallSignKey ?: return true
        val sealKey = device.wallSealKey ?: return true
        val timestamp = response.header("X-MB-WALL-TS")?.toLongOrNull() ?: return false
        val signature = response.header("X-MB-WALL-SIG") ?: return false
        val now = System.currentTimeMillis() / 1000
        if (!com.monthbird.app.pairing.RequestAuth.isFresh(timestamp, now)) return false
        val digest = com.monthbird.app.pairing.RequestAuth.bodyHash(body)
        val payload = "$timestamp\n$requestNonce\n$digest".toByteArray(Charsets.UTF_8)
        val bytes = runCatching { java.util.Base64.getUrlDecoder().decode(signature) }.getOrNull()
            ?: return false
        return com.monthbird.app.crypto.DeviceIdentity.verifyWith(
            com.monthbird.app.crypto.PublicIdentity(signKey, sealKey),
            payload,
            bytes,
        )
    }

    override fun onCleared() {
        liveJob?.cancel()
        liveJob = null
        nsdManager?.let { runCatching { it.stopServiceDiscovery(placeholderListener()) } }
        super.onCleared()
    }

    private fun placeholderListener(): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(regType: String) {}
            override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(regType: String, errorCode: Int) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }
}
