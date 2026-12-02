package com.monthbird.app.control

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.monthbird.app.data.LocalEvent
import com.monthbird.app.pro.ProModules
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class WallDevice(
    val name: String,
    val host: String,
    val port: Int,
    /** Stable wall identity reported by `/status`; null until first contact. */
    val unitId: String? = null,
) {
    val baseUrl: String get() = "http://$host:$port"
}

data class DeviceStatus(
    val revision: Long,
    /** Stable wall identity; null on older wall builds. */
    val unitId: String? = null,
    val keepScreenOn: Boolean,
    val brightness: Int,
    val viewMode: String,
    val remindersEnabled: Boolean,
    val feeds: List<String>,
    val lastSync: Long,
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
                    .put("unit_id", d.unitId ?: ""))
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
        val device = WallDevice(if (name == host) h else name, h, p, known?.unitId)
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
        _selected.value = null
        _status.value = null
        _endpoint.value = null
    }

    fun refreshStatus() {
        val device = _selected.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            // Reuse the working path; only re-run the LAN/tunnel race when
            // there is none or the previous one stopped answering.
            val active = _endpoint.value
            val hit = active?.let { endpoint ->
                runCatching { ProbeHit(endpoint, getWith(client, "${endpoint.baseUrl}/status")) }.getOrNull()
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
                val body = runCatching { getWith(probeClient, "${endpoint.baseUrl}/status") }.getOrNull()
                if (body != null) winner.complete(ProbeHit(endpoint, body))
            }
        }
        launch {
            probes.forEach { it.join() }
            if (!winner.isCompleted) winner.complete(null)
        }
        winner.await()
    }

    private fun applyStatus(device: WallDevice, body: JSONObject) {
        _online.value = true
        _message.value = null
        val reported = body.getJSONObject("reported")
        val unitId = body.optString("unit_id").takeIf { it.isNotBlank() }
        _status.value = DeviceStatus(
            revision = body.getLong("revision"),
            unitId = unitId,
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
            localEvents = reported.optJSONArray("local_events")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let(LocalEvent::fromJson)
                }
            } ?: emptyList(),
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
        // Learn the wall identity once and persist it: it is what the tunnel
        // provider uses to hand back a local endpoint.
        if (unitId != null && unitId != device.unitId) {
            val updated = device.copy(unitId = unitId)
            if (_selected.value == device) _selected.value = updated
            val list = _boundDevices.value.map {
                if (it.host == device.host && it.port == device.port) updated else it
            }
            _boundDevices.value = list
            saveBoundDevices(list)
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
        post(device, "/events", JSONObject().put("add", event.toJson())) { refreshStatus() }
    }

    fun removeLocalEvent(id: String) {
        val device = _selected.value ?: return
        post(device, "/events", JSONObject().put("remove", id)) { refreshStatus() }
    }

    fun addFeed(url: String) {
        val device = _selected.value ?: return
        if (url.isBlank()) return
        post(device, "/feeds", JSONObject().put("add", url.trim())) { refreshStatus() }
    }

    fun removeFeed(url: String) {
        val device = _selected.value ?: return
        post(device, "/feeds", JSONObject().put("remove", url)) { refreshStatus() }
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
                val request = Request.Builder()
                    .url("$baseUrl/photo")
                    .post(bytes.toRequestBody(mime.toMediaType()))
                    .build()
                client.newCall(request).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    resp.body?.string() ?: "{}"
                }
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

    private fun post(device: WallDevice, path: String, body: JSONObject, onDone: () -> Unit) {
        // Disconnected wall unit: fail fast with a clear prompt instead of
        // attempting a doomed request and showing a network error.
        if (_online.value != true) {
            _message.value = getApplication<android.app.Application>()
                .getString(com.monthbird.app.R.string.not_connected)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val baseUrl = (_endpoint.value
                ?: WallEndpoint(device.host, device.port, EndpointKind.LAN)).baseUrl
            runCatching {
                val request = Request.Builder()
                    .url("$baseUrl$path")
                    .post(body.toString().toRequestBody(jsonType))
                    .build()
                client.newCall(request).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    resp.body?.string() ?: "{}"
                }
            }.onSuccess {
                _online.value = true
                _message.value = null
                withContext(Dispatchers.Main) { onDone() }
            }.onFailure {
                if (_selected.value != device) return@onFailure
                _online.value = false
                _endpoint.value = null
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.not_connected)
            }
        }
    }

    private fun getWith(http: OkHttpClient, url: String): JSONObject {
        val request = Request.Builder().url(url).build()
        http.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            return JSONObject(resp.body?.string() ?: "{}")
        }
    }

    override fun onCleared() {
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
