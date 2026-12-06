package com.monthbird.app.control

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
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
import dcc.v0.HubApi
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
    /**
     * A public URL that reaches the same hub, when one is configured.
     *
     * Kept beside the LAN address rather than replacing it: the LAN path is
     * still the fastest and is tried first, and a household that loses its
     * tunnel must not also lose the wall in the next room. Null means "LAN
     * only", which is the shape every existing entry already has.
     */
    val tunnelUrl: String? = null,
) {
    /** The LAN address. Always plain HTTP. */
    val lanAddress: com.monthbird.app.net.HubAddress
        get() = com.monthbird.app.net.HubAddress.lan(host, port)

    /**
     * The address a request is built from, preferring the tunnel when there is
     * one.
     *
     * A URL rather than `host:port` because a tunnel is `https://…` and may
     * carry a path prefix; `HubAddress` turns that into a request URL while
     * leaving the *route* path — the one that gets signed — unchanged.
     */
    val address: com.monthbird.app.net.HubAddress
        get() = tunnelUrl?.let { com.monthbird.app.net.HubAddress.parse(it) } ?: lanAddress

    val baseUrl: String get() = address.url("/").trimEnd('/')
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
    /**
     * Settings added after the first controller shipped.
     *
     * Folded into one member rather than twenty more top-level fields: this
     * bundle is "everything the settings page can change", and the page renders
     * it from a list, so a new switch is a row rather than a field here and a
     * field there.
     */
    val extras: WallExtras = WallExtras(),
    /** Every screen the hub drives, including its own. Empty on older hubs. */
    val screens: List<WallScreen> = emptyList(),
) {
    /** The hub's own panel: the one this controller is talking to. */
    val localScreen: WallScreen? get() = screens.firstOrNull { it.local }
}

/**
 * The wall settings that are not in [WallDisplay].
 *
 * All primitives, all reported, all settable — which is exactly the shape
 * [com.monthbird.app.hub.settings.SettingsCatalog] describes, so the settings
 * page can render these from the catalog instead of one hand-written control per
 * field.
 */
data class WallExtras(
    val skin: String = "clay",
    val motion: String = "",
    val rotation: String = "auto",
    val sleepEnabled: Boolean = false,
    val sleepAfterMin: Int = 30,
    val sleepBrightness: Int = 0,
    val tapSound: Boolean = false,
    val tapVolume: Int = 60,
    val tapHaptic: Boolean = false,
    val autoTimezone: Boolean = false,
    val autoLocation: Boolean = false,
    val screensaverVideo: Boolean = false,
    val videoTranscodeFrom: String = "",
    val hasSpeaker: Boolean = true,
    val hasVibrator: Boolean = true,
    val hasVideoDecoder: Boolean = false,
    val voiceBriefing: Boolean = false,
    val voiceHour: Int = 7,
    val voiceIncludeTasks: Boolean = true,
    val voiceProvider: String = "device",
    val voiceRemoteEndpoint: String = "",
    val voiceWake: Boolean = false,
    val voiceWakePhrases: String = "",
    val assistantEndpoint: String = "",
    val assistantModel: String = "",
    val assistantSkill: String = "",
    val alarmFullscreen: Boolean = true,
    val alarmRepeatMin: Int = 5,
    val alarmSnoozeMin: Int = 10,
    val homeLayout: String = "",
    val mirrorHub: String = "",
    val mirrorTier: String = "data",
    val renderNode: String = "",
)

/**
 * One screen the hub drives.
 *
 * [overrides] is what makes a per-panel settings page honest: it shows *this*
 * screen's own values, and an id absent from the map is shown as "same as the
 * hub", not as a default. Presenting the hub's value as if it were the screen's
 * would invite a person to "change" a setting that was already that value.
 */
data class WallScreen(
    val id: String,
    val name: String,
    val tier: String = "data",
    val local: Boolean = false,
    val online: Boolean = false,
    val lastSeen: Long = 0,
    val overrides: Map<String, String> = emptyMap(),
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
    /**
     * Frame occlusion, left/top/right/bottom in dp. Empty when the wall has
     * none stored — the wall is then drawing with its own default, which this
     * controller must not guess at.
     */
    val edgeInsets: List<Int> = emptyList(),
)

class ControlViewModel(app: android.app.Application) : androidx.lifecycle.AndroidViewModel(app) {

    companion object {
        /**
         * Mirrors `HubProtocol.DEFAULT_EDGE_INSETS`. A reset has to send
         * concrete values because the wire has no "unset" for four ints, so
         * this must track the wall's default rather than being free-floating.
         */
        private val DEFAULT_EDGE_INSETS = listOf(0, 0, 0, 0)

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
    private val protoType = "application/x-protobuf".toMediaType()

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

    /** The wall's frame at the last preview, or null when there is none yet. */
    private val _preview = MutableStateFlow<android.graphics.Bitmap?>(null)
    val preview: StateFlow<android.graphics.Bitmap?> = _preview.asStateFlow()

    /** Frame size of the last preview; a tap is scaled to it. */
    private var previewSize: Pair<Int, Int>? = null
    private val _previewBusy = MutableStateFlow(false)
    val previewBusy: StateFlow<Boolean> = _previewBusy.asStateFlow()

    /** Path that currently reaches the wall (LAN or tunnel); null before a probe wins. */
    private val _endpoint = MutableStateFlow<WallEndpoint?>(null)
    val endpoint: StateFlow<WallEndpoint?> = _endpoint.asStateFlow()
    private var liveJob: kotlinx.coroutines.Job? = null
    private var liveDevice: WallDevice? = null
    private var liveAddress: com.monthbird.app.net.HubAddress? = null

    /** Durable content writes made while the wall was unreachable. */
    private val pendingOps by lazy { PendingOps(getApplication()) }
    private val flushing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Non-2xx reply; the wall's error text is already unsealed. */
    /**
     * A non-2xx answer. The body is kept as bytes because it is a HubError
     * message, not a string: the caller decides what to show from the schema.
     */
    private class HttpFailure(
        val code: Int,
        val body: ByteArray,
    ) : Exception("HTTP $code")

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
    // Set backed by a map rather than ConcurrentHashMap.newKeySet(): the
    // KeySetView form is API 24, and the wall floor is 23. The semantics this
    // needs (add returns false when present, remove, clear) are API 1.
    private val pageInFlight: MutableSet<String> = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )

    /**
     * The wall's checklists, as the controller sees them.
     *
     * Not part of `/status`: a checklist is content, not a setting, and a wall
     * with eight lists would push the status snapshot past what the controller
     * polls for. Pulled on demand here instead.
     */
    private val _checklists = MutableStateFlow<List<HubApi.ChecklistView>>(emptyList())
    val checklists: StateFlow<List<HubApi.ChecklistView>> = _checklists.asStateFlow()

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
                    tunnelUrl = o.optString("tunnel_url").takeIf { it.isNotBlank() },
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
                    .put("wall_seal", d.wallSealKey ?: "")
                    .put("tunnel_url", d.tunnelUrl ?: ""))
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
                tunnelUrl = known?.tunnelUrl,
            )
        )
    }

    /**
     * First contact from a scanned QR: proves the one-time secret to the wall,
     * stores the wall's public identity, then binds it as usual.
     */
    /**
     * Joins with approval first (SERVICE_MODEL 4.1): the QR proves the code,
     * the wall's admin decides entry. A wall running an older build answers
     * 404 on /join and the legacy one-shot /pair is used, unchanged.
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
            fun joinBody() = HubApi.JoinRequest.newBuilder()
                .setUnitId(request.unitId)
                .setName(request.name)
                .setSignKey(request.phoneSignKey)
                .setSealKey(request.phoneSealKey)
                .setTimestamp(request.timestamp)
                .setProof(request.proof)
                .build()
                .toByteArray()
            fun pairBody() = HubApi.PairRequest.newBuilder()
                .setUnitId(request.unitId)
                .setName(request.name)
                .setSignKey(request.phoneSignKey)
                .setSealKey(request.phoneSealKey)
                .setTimestamp(request.timestamp)
                .setProof(request.proof)
                .build()
                .toByteArray()

            suspend fun post(path: String, body: ByteArray): ByteArray? =
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching {
                        val http = Request.Builder()
                            .url("http://${payload.host}:${payload.port}$path")
                            // The server answers JSON by default (old
                            // controllers keep working); only an explicit
                            // Accept yields the protobuf parsed below.
                            .header("Accept", OccurrencePage.PROTOBUF)
                            .post(body.toRequestBody(protoType))
                            .build()
                        client.newCall(http).execute().use { resp ->
                            if (!resp.isSuccessful) null else resp.body?.bytes()
                        }
                    }.getOrNull()
                }

            // --- try the approval flow -------------------------------------
            val joinResp = post("/join", joinBody())
            if (joinResp == null) {
                // Older wall, or unreachable. Distinguish by trying /pair:
                // a 404 means old build; any other failure would fail /pair
                // identically, so a single attempt keeps this simple.
                val legacy = post("/pair", pairBody())
                if (legacy == null) {
                    _message.value = app.getString(com.monthbird.app.R.string.pairing_failed)
                    return@launch
                }
                withContext(Dispatchers.Main) { bind(payload) }
                return@launch
            }
            val join = runCatching {
                HubApi.JoinResponse.parseFrom(joinResp)
            }.getOrNull()
            if (join == null || !join.ok) {
                _message.value = app.getString(com.monthbird.app.R.string.pairing_failed)
                return@launch
            }
            if (join.pendingId.isEmpty()) {
                // Admitted straight away: auto policy, or the wall's first device.
                withContext(Dispatchers.Main) { bind(payload) }
                return@launch
            }
            // --- wait for the admin ----------------------------------------
            _message.value = app.getString(com.monthbird.app.R.string.join_waiting, join.shortFp)
            val deadline = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(3_000)
                val statusBytes = post(
                    "/join/status",
                    HubApi.JoinStatusRequest.newBuilder()
                        .setPendingId(join.pendingId)
                        .build().toByteArray(),
                ) ?: continue
                val status = runCatching {
                    HubApi.JoinStatusResponse.parseFrom(statusBytes)
                }.getOrNull() ?: continue
                when (status.state) {
                    "approved" -> {
                        _message.value = ""
                        withContext(Dispatchers.Main) { bind(payload) }
                        return@launch
                    }
                    "rejected" -> {
                        _message.value = app.getString(com.monthbird.app.R.string.join_rejected)
                        return@launch
                    }
                }
            }
            _message.value = app.getString(com.monthbird.app.R.string.join_timeout)
        }
    }

    private suspend fun bind(payload: com.monthbird.app.pairing.PairingPayload) {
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
        post(device, "/profile", { context ->
            HubApi.ProfileWrite.newBuilder()
                .setContext(context)
                .setDisplayName(displayName.trim())
                .setAvatar(avatar.trim())
                .setFamilyRole(familyRole.trim())
                .setColorIndex(colorIndex)
                .build()
        }) { refreshStatus() }
    }

    fun renameWall(name: String) {
        val device = _selected.value ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        post(device, "/device/name", { context ->
            HubApi.DeviceRenameRequest.newBuilder().setContext(context).setName(trimmed).build()
        }) { refreshStatus() }
    }

    /**
     * Sets the public URL that reaches this wall, or clears it.
     *
     * A URL the household owns — its own frps/cloudflared/nginx — rather than
     * anything this app starts: the tunnel is the wire, and which wire is the
     * household's business. Stored per device because two walls can be behind
     * different tunnels, and a mistyped one must not take the LAN path with it:
     * the LAN address is tried first and stays the fallback either way.
     *
     * An address that cannot be parsed is refused here rather than saved: a URL
     * that fails at connect looks exactly like a hub that is off, and the person
     * would go looking at the wall instead of at what they typed.
     */
    fun setTunnelUrl(raw: String): Boolean {
        val device = _selected.value ?: return false
        val trimmed = raw.trim()
        val parsed = if (trimmed.isEmpty()) null
        else com.monthbird.app.net.HubAddress.parse(trimmed) ?: return false
        val updated = device.copy(tunnelUrl = parsed?.toString()?.takeIf { trimmed.isNotEmpty() })
        _selected.value = updated
        val list = _boundDevices.value.map {
            if (it.host == device.host && it.port == device.port) updated else it
        }
        _boundDevices.value = list
        saveBoundDevices(list)
        // Re-resolve now so a newly typed tunnel works without waiting for the
        // next refresh, and a removed one falls back to LAN immediately.
        _endpoint.value = null
        refreshStatus()
        return true
    }

    /** The tunnel URL configured for the selected wall, if any. */
    fun tunnelUrl(): String? = _selected.value?.tunnelUrl

    /** Detaches a child calendar; the family root is refused by the wall. */
    fun unbindCalendar(id: String) {
        val device = _selected.value ?: return
        post(device, "/calendars/unbind", { context ->
            HubApi.CalendarIdRequest.newBuilder().setContext(context).setId(id).build()
        }) { refreshStatus() }
    }

    /**
     * Moves a calendar between the shared wall and "just me". Binding is
     * sharing: once on the wall, every member of this wall sees it.
     */
    fun setCalendarVisibility(id: String, onWall: Boolean) {
        val device = _selected.value ?: return
        post(device, "/calendars/visibility", { context ->
            HubApi.CalendarVisibilityWrite.newBuilder()
                .setContext(context)
                .setId(id)
                .setOnWall(onWall)
                .build()
        }) { refreshStatus() }
    }

    fun shareCalendar(id: String, granteeFingerprint: String, access: String) {
        val device = _selected.value ?: return
        post(device, "/calendars/share", { context ->
            HubApi.CalendarGrantRequest.newBuilder()
                .setContext(context)
                .setId(id)
                .setGranteeFp(granteeFingerprint)
                .setAccess(
                    if (access.equals("edit", ignoreCase = true)) {
                        HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT
                    } else {
                        HubApi.CalendarAccess.CALENDAR_ACCESS_READ
                    }
                )
                .build()
        }) { refreshStatus() }
    }

    fun revokeCalendar(id: String, granteeFingerprint: String) {
        val device = _selected.value ?: return
        post(device, "/calendars/revoke", { context ->
            HubApi.CalendarGrantRequest.newBuilder()
                .setContext(context)
                .setId(id)
                .setGranteeFp(granteeFingerprint)
                .build()
        }) { refreshStatus() }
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
        _checklists.value = emptyList()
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
                        client, device, endpoint.address, "GET", path,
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
                            client, device, endpoint.address, "GET",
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
                        decodeStatus(
                            execute(client, device, endpoint.address, "GET", "/status")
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

    private data class ProbeHit(
        val endpoint: WallEndpoint,
        val body: HubApi.StatusSnapshot,
    )

    /**
     * LAN first, then a local forward, then the public tunnel, each remote
     * candidate after a short head start. The first `/status` that answers wins,
     * so a reachable LAN address always beats the tunnel and a wall next door is
     * never routed across the internet.
     *
     * Two sources of a remote address, in priority order: a URL the household
     * typed for this device ([WallDevice.tunnelUrl]), which needs no embedded
     * client and is therefore in the open build; then a local endpoint a Pro
     * fabric client published (a loopback `host:port`). With neither, only the
     * LAN is tried.
     */
    private suspend fun resolve(device: WallDevice): ProbeHit? = coroutineScope {
        val lan = WallEndpoint.lan(device.host, device.port)
        val configured = device.tunnelUrl?.let { EndpointPolicy.tunnelEndpoint(it) }
        val fabric = if (configured == null) {
            EndpointPolicy.tunnelEndpoint(
                runCatching {
                    ProModules.tunnel?.endpointFor(device.unitId ?: device.host)
                }.getOrNull()
            )
        } else null
        val winner = CompletableDeferred<ProbeHit?>()
        val probes = EndpointPolicy.candidates(lan, configured, fabric).map { endpoint ->
            launch {
                if (EndpointPolicy.needsHeadStart(endpoint)) {
                    delay(EndpointPolicy.LAN_HEAD_START_MS)
                    if (winner.isCompleted) return@launch
                }
                val body = runCatching {
                    decodeStatus(
                        execute(probeClient, device, endpoint.address, "GET", "/status")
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

    private fun applyStatus(device: WallDevice, snapshot: HubApi.StatusSnapshot) {
        _message.value = null
        val reported = snapshot.reported
        val unitId = snapshot.unitId.takeIf { it.isNotBlank() }
        val previousRevision = _status.value?.revision
        val reportedEvents = reported.localEventsList.map(::toLocalEvent)
        _status.value = DeviceStatus(
            revision = snapshot.revision,
            unitId = unitId,
            role = wireRole(snapshot.role),
            deviceName = snapshot.deviceName.takeIf { it.isNotBlank() },
            members = snapshot.membersList.map(::toWallMember),
            me = if (snapshot.hasMe()) toWallMember(snapshot.me) else null,
            // Carried over rather than reset: the screen list has its own
            // request, and blanking it on every status poll would make the
            // screen picker flicker between populated and empty.
            screens = _status.value?.screens ?: emptyList(),
            subscriptions = snapshot.subscriptionsList.mapNotNull { sub ->
                // A subscription with no URL is one this caller may not read;
                // the UI groups by owner instead of by feed.
                val url = sub.url
                if (url.isBlank()) return@mapNotNull null
                WallSubscription(
                    id = sub.id.ifBlank { url },
                    url = url,
                    name = sub.name,
                    ownerFingerprint = sub.ownerFp.takeIf { it.isNotBlank() },
                    ownerName = sub.ownerName,
                    colorIndex = sub.colorIndex.mod(MemberProfile.COLOR_COUNT),
                )
            },
            calendars = snapshot.calendarsList.mapNotNull { node ->
                val id = node.id
                if (id.isBlank()) return@mapNotNull null
                WallCalendar(
                    id = id,
                    name = node.name.ifBlank { "Calendar" },
                    kind = wireName(node.kind, "local"),
                    state = wireName(node.state, "main"),
                    parentId = node.parentId.takeIf { it.isNotBlank() },
                    ownerFingerprint = node.ownerFp.takeIf { it.isNotBlank() },
                    colorIndex = node.colorIndex.mod(MemberProfile.COLOR_COUNT),
                    access = wireName(node.access, "read"),
                    onWall = node.onWall,
                )
            },
            keepScreenOn = reported.keepScreenOn,
            brightness = reported.brightness,
            viewMode = wireName(reported.viewMode, "month"),
            remindersEnabled = reported.remindersEnabled,
            feeds = reported.feedsList,
            lastSync = reported.lastSync,
            screensaver = reported.screensaver,
            screensaverIdleMin = reported.screensaverIdleMin,
            screensaverIntervalS = reported.screensaverIntervalS,
            screensaverMode = wireName(reported.screensaverMode, "sequence"),
            screensaverPhotos = reported.screensaverPhotos,
            localEvents = mergePending(reportedEvents, device),
            display = if (reported.hasDisplay()) {
                with(reported.display) {
                    WallDisplay(
                        fontScale = fontScale.ifBlank { "1.0" },
                        uiScale = uiScale.ifBlank { "1.0" },
                        panelW = panelW,
                        panelH = panelH,
                        language = language,
                        timezone = timezone,
                        clock24 = clock24,
                        weekStart = weekStart,
                        tempUnit = tempUnit.ifBlank { "C" },
                        // All zero means "never configured"; the wall reports
                        // zeros rather than omitting the fields.
                        edgeInsets = listOf(edgeLeft, edgeTop, edgeRight, edgeBottom)
                            .takeIf { list -> list.any { it > 0 } }
                            ?: emptyList(),
                    )
                }
            } else null,
            extras = WallExtras(
                skin = reported.skin.ifBlank { "classic" },
                motion = reported.display.motion,
                rotation = reported.rotation.ifBlank { "auto" },
                sleepEnabled = reported.sleepEnabled,
                sleepAfterMin = reported.sleepAfterMin,
                sleepBrightness = reported.sleepBrightness,
                tapSound = reported.tapSound,
                tapVolume = reported.tapVolume,
                tapHaptic = reported.tapHaptic,
                autoTimezone = reported.autoTimezone,
                autoLocation = reported.autoLocation,
                screensaverVideo = reported.screensaverVideo,
                videoTranscodeFrom = reported.videoTranscodeFrom,
                hasSpeaker = reported.hasSpeaker,
                hasVibrator = reported.hasVibrator,
                hasVideoDecoder = reported.hasVideoDecoder,
                voiceBriefing = reported.voiceBriefing,
                voiceHour = reported.voiceHour,
                voiceIncludeTasks = reported.voiceIncludeTasks,
                voiceProvider = reported.voiceProvider.ifBlank { "device" },
                voiceRemoteEndpoint = reported.voiceRemoteEndpoint,
                voiceWake = reported.voiceWake,
                voiceWakePhrases = reported.voiceWakePhrases,
                assistantEndpoint = reported.assistantEndpoint,
                assistantModel = reported.assistantModel,
                assistantSkill = reported.assistantSkill,
                alarmFullscreen = reported.alarmFullscreen,
                alarmRepeatMin = reported.alarmRepeatMin,
                alarmSnoozeMin = reported.alarmSnoozeMin,
                homeLayout = reported.homeLayout,
                mirrorHub = reported.mirrorHub,
                mirrorTier = reported.mirrorTier.ifBlank { "data" },
                renderNode = reported.renderNode,
            ),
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
        // Lists travel separately from the status snapshot, so a revision bump
        // is also the signal to re-read them: a phone that just closed a task
        // sees its own change land, and so does one that was watching.
        if (previousRevision != _status.value?.revision) refreshChecklists()
        // A new panel connecting does not bump the revision (it is presence, not
        // content), so the list is re-read on the same cadence as the status
        // rather than only when something changed.
        refreshScreens()
        // Learn the wall identity once and persist it: it is what the tunnel
        // provider uses to hand back a local endpoint. A friendly wall name
        // learned later also replaces the mDNS/unit-id label.
        val friendlyName = snapshot.deviceName.takeIf { it.isNotBlank() }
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
            val write = runCatching {
                HubApi.EventWrite.parseFrom(op.body)
            }.getOrNull() ?: continue
            if (write.hasAdd()) {
                fromInput(write.add).let { event ->
                    out = out.filterNot { it.id == event.id } + event
                }
            }
            if (write.remove.isNotBlank()) {
                out = out.filterNot { it.id == write.remove }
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
                            client, device, endpoint.address, "POST", op.path,
                            op.body,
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
            liveAddress == endpoint.address
        ) return
        liveJob?.cancel()
        liveDevice = device
        liveAddress = endpoint.address
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (_selected.value?.host != device.host || _selected.value?.port != device.port) break
                val rev = _status.value?.revision ?: break
                val reply = runCatching {
                    execute(
                        client, device, endpoint.address, "GET", "/live?since=$rev&wait=8",
                    )
                }.getOrNull()
                if (reply == null) {
                    delay(2_500)
                    continue
                }
                // A long poll that cannot be parsed is treated as "nothing
                // changed": the next tick retries, and a stuck parser must not
                // turn into a refresh storm.
                val changed = runCatching {
                    HubApi.LiveResponse.parseFrom(reply).changed
                }.getOrDefault(false)
                if (changed) refreshStatus() else delay(250)
            }
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setKeepScreenOn(enabled)) {
            refreshStatus()
        }
    }

    fun setBrightness(percent: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setBrightness(percent)) {
            refreshStatus()
        }
    }

    fun setViewMode(mode: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setViewMode(wireViewMode(mode))) {
            refreshStatus()
        }
    }

    fun setReminders(enabled: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setRemindersEnabled(enabled)) {
            refreshStatus()
        }
    }

    // ---- settings added after the first controller --------------------------
    //
    // One entry per control the settings page offers. Written as small functions
    // rather than a generic "set(id, value)" because the proto is typed: the
    // compiler should catch a switch wired to the wrong field, and a string-keyed
    // generic would move that failure to runtime on a device in someone's hall.

    fun setSkin(name: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setSkin(name)) { refreshStatus() }
    }

    fun setMotion(mode: String) {
        val device = _selected.value ?: return
        postSettings(
            device,
            HubApi.DesiredSettings.newBuilder().setDisplay(
                HubApi.DesiredDisplay.newBuilder().setMotion(mode)
            ),
        ) { refreshStatus() }
    }

    fun setRotation(rotation: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setRotation(rotation)) {
            refreshStatus()
        }
    }

    fun setSleepEnabled(enabled: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setSleepEnabled(enabled)) {
            refreshStatus()
        }
    }

    fun setSleepAfterMin(minutes: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setSleepAfterMin(minutes)) {
            refreshStatus()
        }
    }

    fun setSleepBrightness(level: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setSleepBrightness(level)) {
            refreshStatus()
        }
    }

    fun setTapSound(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setTapSound(on)) { refreshStatus() }
    }

    fun setTapVolume(percent: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setTapVolume(percent)) {
            refreshStatus()
        }
    }

    fun setTapHaptic(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setTapHaptic(on)) {
            refreshStatus()
        }
    }

    fun setAutoTimezone(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAutoTimezone(on)) {
            refreshStatus()
        }
    }

    fun setAutoLocation(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAutoLocation(on)) {
            refreshStatus()
        }
    }

    fun setScreensaverVideo(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setScreensaverVideo(on)) {
            refreshStatus()
        }
    }

    fun setVideoTranscodeFrom(host: String) {
        val device = _selected.value ?: return
        postSettings(
            device, HubApi.DesiredSettings.newBuilder().setVideoTranscodeFrom(host.trim()),
        ) { refreshStatus() }
    }

    fun setVoiceBriefing(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceBriefing(on)) {
            refreshStatus()
        }
    }

    fun setVoiceHour(hour: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceHour(hour)) {
            refreshStatus()
        }
    }

    fun setVoiceIncludeTasks(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceIncludeTasks(on)) {
            refreshStatus()
        }
    }

    fun setVoiceProvider(provider: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceProvider(provider)) {
            refreshStatus()
        }
    }

    fun setVoiceRemoteEndpoint(url: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceRemoteEndpoint(url.trim())) {
            refreshStatus()
        }
    }

    /**
     * A credential.
     *
     * Never echoed back and never written to `_status`: the field is cleared the
     * moment this returns, so a key cannot travel back over `/status` or sit in a
     * saved instance state.
     */
    fun setVoiceRemoteKey(key: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceRemoteKey(key)) {
            refreshStatus()
        }
    }

    fun setAssistantEndpoint(url: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAssistantEndpoint(url.trim())) {
            refreshStatus()
        }
    }

    fun setAssistantModel(model: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAssistantModel(model.trim())) {
            refreshStatus()
        }
    }

    fun setAssistantSkill(skill: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAssistantSkill(skill)) {
            refreshStatus()
        }
    }

    /** Write-only by the same rule as the speech key. */
    fun setAssistantKey(key: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAssistantKey(key)) {
            refreshStatus()
        }
    }

    fun setVoiceWake(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceWake(on)) {
            refreshStatus()
        }
    }

    fun setVoiceWakePhrases(phrases: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setVoiceWakePhrases(phrases.trim())) {
            refreshStatus()
        }
    }

    fun setAlarmFullscreen(on: Boolean) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAlarmFullscreen(on)) {
            refreshStatus()
        }
    }

    fun setAlarmRepeatMin(minutes: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAlarmRepeatMin(minutes)) {
            refreshStatus()
        }
    }

    fun setAlarmSnoozeMin(minutes: Int) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setAlarmSnoozeMin(minutes)) {
            refreshStatus()
        }
    }

    fun setHomeLayout(layout: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setHomeLayout(layout)) {
            refreshStatus()
        }
    }

    fun setMirrorHub(address: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setMirrorHub(address.trim())) {
            refreshStatus()
        }
    }

    fun setMirrorTier(tier: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setMirrorTier(tier)) {
            refreshStatus()
        }
    }

    /** Where frames are drawn. A node, not a feature of the hub. */
    fun setRenderNode(address: String) {
        val device = _selected.value ?: return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setRenderNode(address.trim())) {
            refreshStatus()
        }
    }

    // ---- screens ------------------------------------------------------------

    /**
     * Reads the hub's screen list.
     *
     * Silent on failure: a hub from before `/screens` simply has no list, and the
     * settings page shows the device it is talking to. An error banner over a
     * working settings page would be worse than the missing feature.
     */
    fun refreshScreens() {
        val device = _selected.value ?: return
        val endpoint = _endpoint.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val parsed = runCatching {
                HubApi.ScreenListResponse.parseFrom(
                    execute(client, device, endpoint.address, "GET", "/screens")
                )
            }.getOrNull() ?: return@launch
            val screens = parsed.screensList.map { s ->
                WallScreen(
                    id = s.id,
                    name = s.name.ifBlank { s.id.take(8) },
                    tier = s.tier.ifBlank { "data" },
                    local = s.local,
                    online = s.online,
                    lastSeen = s.lastSeen,
                    overrides = s.overridesList.associate { it.id to it.value },
                )
            }
            _status.value = _status.value?.copy(screens = screens)
        }
    }

    /**
     * Writes one screen's own setting, or clears it back to the hub's value.
     *
     * Empty [value] means "follow the hub again" rather than "store an empty
     * string": every screen control offers "same as the hub" as an option, and
     * that has to mean removal, not a blank override that shadows the household's
     * choice with nothing.
     */
    fun setScreenSetting(screenId: String, id: String, value: String) {
        if (value.isEmpty()) {
            setScreenSettings(screenId, HubApi.DesiredSettings.newBuilder(), clear = listOf(id))
            return
        }
        val settings = HubApi.DesiredSettings.newBuilder()
        val display = HubApi.DesiredDisplay.newBuilder()
        when (id) {
            "font_scale" -> display.setFontScale(value)
            "ui_scale" -> display.setUiScale(value)
            "skin" -> settings.setSkin(value)
            "view_mode" -> settings.setViewMode(wireViewMode(value))
            "motion" -> display.setMotion(value)
            "rotation" -> settings.setRotation(value)
            "brightness" -> settings.setBrightness(value.toIntOrNull() ?: 100)
            "sleep_enabled" -> settings.setSleepEnabled(value.toBoolean())
            "clock_24" -> display.setClock24(value.toBoolean())
            "week_start" -> display.setWeekStart(value)
            "temp_unit" -> display.setTempUnit(value)
            else -> return
        }
        setScreenSettings(screenId, settings.setDisplay(display))
    }

    /**
     * Writes one screen's own settings.
     *
     * [clear] names ids to return to "follow the hub". A settings screen needs
     * both: without clear, a panel could never undo its own override, and the
     * only way back to the household's value would be a reset.
     *
     * A refusal is surfaced rather than swallowed: sending a hub-level id here is
     * a programming error the developer should see, and the hub's message names
     * the id and the route that owns it.
     */
    fun setScreenSettings(
        screenId: String,
        desired: HubApi.DesiredSettings.Builder,
        clear: List<String> = emptyList(),
    ) {
        val device = _selected.value ?: return
        post(device, "/screens/settings", { context ->
            HubApi.ScreenSettingsWrite.newBuilder()
                .setContext(context)
                .setScreenId(screenId)
                .setDesired(desired)
                .addAllClear(clear)
                .build()
        }, onDone = { refreshScreens() })
    }

    /** A controller naming a panel is a normal act, not a re-pairing. */
    fun renameScreen(screenId: String, name: String) {
        val device = _selected.value ?: return
        val screen = _status.value?.screens?.firstOrNull { it.id == screenId } ?: return
        post(device, "/screens", { context ->
            HubApi.ScreenRegister.newBuilder()
                .setContext(context)
                .setId(screenId)
                .setName(name.trim())
                .setTier(screen.tier)
                .build()
        }, onDone = { refreshScreens() })
    }

    fun removeScreen(screenId: String) {
        val device = _selected.value ?: return
        post(device, "/screens/remove", { context ->
            HubApi.ScreenIdRequest.newBuilder()
                .setContext(context)
                .setId(screenId)
                .build()
        }, onDone = { refreshScreens() })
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
        post(device, "/events", { context ->
            HubApi.EventWrite.newBuilder()
                .setContext(context)
                .setAdd(
                    HubApi.LocalEventInput.newBuilder()
                        .setId(saved.id)
                        .setTitle(saved.title)
                        .setKind(saved.kind.name.lowercase())
                        .setDate(wireDate(saved.date))
                        .setAllDay(saved.allDay)
                        .setStartMinute(saved.startMinute)
                        .setDurationMinutes(saved.durationMinutes)
                        .setYearly(saved.yearly)
                        .setColorIndex(saved.colorIndex)
                        .setNote(saved.note)
                        .setCalendarId(saved.calendarId)
                )
                .build()
        }, queueOffline = true) { refreshStatus() }
    }

    fun removeLocalEvent(id: String) {
        val device = _selected.value ?: return
        _status.value = _status.value?.let { s ->
            s.copy(localEvents = s.localEvents.filterNot { it.id == id })
        }
        post(device, "/events", { context ->
            HubApi.EventWrite.newBuilder().setContext(context).setRemove(id).build()
        }, queueOffline = true) {
            refreshStatus()
        }
    }

    // ---- checklists ---------------------------------------------------------

    /**
     * Fetches the wall's lists.
     *
     * Best-effort and silent on failure: a wall that is offline or too old to
     * have the route simply shows no tasks rather than an error banner over the
     * settings that do work.
     */
    fun refreshChecklists() {
        val device = _selected.value ?: return
        val endpoint = _endpoint.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val lists = runCatching {
                HubApi.ChecklistListResponse.parseFrom(
                    execute(client, device, endpoint.address, "GET", "/checklists")
                ).listsList
            }.getOrNull() ?: return@launch
            // A reply for a wall the user already left must not paint over the
            // newly selected one — the same rule refreshStatus follows.
            if (_selected.value != device) return@launch
            _checklists.value = lists
        }
    }

    /** Ticks one line. Optimistic locally, then confirmed by a re-fetch. */
    fun toggleChecklistItem(listId: String, itemId: String, done: Boolean) {
        val device = _selected.value ?: return
        _checklists.value = _checklists.value.map { list ->
            if (list.id != listId) list else list.toBuilder()
                .clearItems()
                .addAllItems(list.itemsList.map { item ->
                    if (item.id != itemId) item else item.toBuilder().setDone(done).build()
                })
                .build()
        }
        post(device, "/checklists/item", { context ->
            HubApi.ChecklistItemWrite.newBuilder()
                .setContext(context)
                .setListId(listId)
                .setItemId(itemId)
                .setDone(done)
                .build()
        }, queueOffline = true) { refreshChecklists() }
    }

    /** Appends a line; the wall mints the id, so the reply is just its arrival. */
    fun addChecklistItem(listId: String, text: String) {
        val device = _selected.value ?: return
        if (text.isBlank()) return
        post(device, "/checklists/item", { context ->
            HubApi.ChecklistItemWrite.newBuilder()
                .setContext(context)
                .setListId(listId)
                .setText(text.trim())
                .build()
        }, queueOffline = true) { refreshChecklists() }
    }

    fun removeChecklistItem(listId: String, itemId: String) {
        val device = _selected.value ?: return
        post(device, "/checklists/item", { context ->
            HubApi.ChecklistItemWrite.newBuilder()
                .setContext(context)
                .setListId(listId)
                .setItemId(itemId)
                .setRemove(true)
                .build()
        }, queueOffline = true) { refreshChecklists() }
    }

    /**
     * Closes a task, choosing what happens to the lines never ticked.
     *
     * The leftover choice has no default here for the same reason it has none
     * on the wall: the three answers are different products, and the controller
     * asks the user before calling this.
     */
    fun closeChecklist(listId: String, leftover: HubApi.ChecklistClose.Leftover) {
        val device = _selected.value ?: return
        post(device, "/checklists/close", { context ->
            HubApi.ChecklistClose.newBuilder()
                .setContext(context)
                .setListId(listId)
                .setLeftover(leftover)
                .build()
        }, queueOffline = true) { refreshChecklists() }
    }

    fun addFeed(
        url: String,
        ownerFingerprint: String? = null,
        name: String = "",
    ) {
        val device = _selected.value ?: return
        if (url.isBlank()) return
        post(device, "/feeds", { context ->
            val builder = HubApi.FeedWrite.newBuilder()
                .setContext(context)
                .setUrl(url.trim())
                .setName(name.trim())
            if (!ownerFingerprint.isNullOrBlank()) builder.setOwnerFp(ownerFingerprint)
            builder.build()
        }) { refreshStatus() }
    }

    /** Remove by stable id, or by URL for entries created by older builds. */
    fun removeFeed(idOrUrl: String) {
        val device = _selected.value ?: return
        post(device, "/feeds", { context ->
            HubApi.FeedWrite.newBuilder().setContext(context).setRemove(idOrUrl).build()
        }) { refreshStatus() }
    }

    /** Message board: leaves a note on the wall unit (home strip + screensaver). */
    fun sendMessage(text: String) {
        val device = _selected.value ?: return
        if (text.isBlank()) return
        post(device, "/message", { context ->
            HubApi.MessageWrite.newBuilder().setContext(context).setText(text.trim()).build()
        }) {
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
            val address = (_endpoint.value ?: WallEndpoint.lan(device.host, device.port)).address
            runCatching {
                execute(client, device, address, "POST", "/photo", bytes, mime.toMediaType())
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
        postSettings(device, HubApi.DesiredSettings.newBuilder().setScreensaver(on)) {
            refreshStatus()
        }
    }

    /**
     * Fetches the wall's own frame, at the phone's pixel size.
     *
     * The point of routing this through `/render` rather than drawing a month
     * from `/status` is that the picture is not a reconstruction. It is the wall
     * running its own `onDraw` offscreen, so the preview cannot show a calendar
     * that differs from the one on the device — which is the failure mode of
     * every "preview" that re-implements the view.
     *
     * The size is the phone's own screen, so what is sent back by a tap is in
     * the same coordinate space the wall just rendered. A fixed 1280×800 would
     * work too, but then the tap coordinates would be in a space nobody can see.
     */
    fun loadPreview() {
        val device = _selected.value ?: return
        val app = getApplication<android.app.Application>()
        val metrics = app.resources.displayMetrics
        // Half resolution keeps the transfer sane over a phone link while
        // staying recognisable; the frame is a month, not a photo.
        val w = (metrics.widthPixels / 2).coerceIn(320, 1600)
        val h = (metrics.heightPixels / 2).coerceIn(240, 1600)
        if (_previewBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _previewBusy.value = true
            try {
                val address = (_endpoint.value ?: WallEndpoint.lan(device.host, device.port)).address
                val png = execute(
                    client, device, address, "GET",
                    "/render?w=$w&h=$h&format=png",
                    accept = "image/png",
                    // A PNG cannot arrive inside a JSON envelope and still be a
                    // PNG. Signing stays on; only the sealing is skipped.
                    sealedReply = false,
                    onResponse = { resp -> previewScene = resp.header("X-MB-Scene") },
                )
                val bitmap = android.graphics.BitmapFactory
                    .decodeByteArray(png, 0, png.size)
                if (bitmap != null) {
                    previewSize = bitmap.width to bitmap.height
                    _online.value = true
                    withContext(Dispatchers.Main) {
                        _preview.value?.recycle()
                        _preview.value = bitmap
                    }
                } else {
                    _message.value = app.getString(com.monthbird.app.R.string.preview_failed)
                }
            } catch (e: Exception) {
                _message.value = app.getString(com.monthbird.app.R.string.preview_failed)
            } finally {
                _previewBusy.value = false
            }
        }
    }

    /** Releases the last preview; the screen is going away. */
    fun clearPreview() {
        _preview.value?.recycle()
        _preview.value = null
        previewSize = null
    }

    /**
     * Replays a tap on the preview at the wall.
     *
     * The coordinate is in the *frame's* pixels, which is what the wall rendered
     * and what `/tap` expects; the caller converts from the on-screen box before
     * getting here. The scene identity comes from the last frame's header, so a
     * tap made against a preview the wall has since left is refused rather than
     * applied to whatever now occupies that pixel.
     */
    fun tapPreview(x: Int, y: Int) {
        val device = _selected.value ?: return
        val scene = previewScene ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val address = (_endpoint.value ?: WallEndpoint.lan(device.host, device.port)).address
                val request = HubApi.TapRequest.newBuilder()
                    .setSceneGen(scene)
                    .setX(x)
                    .setY(y)
                    .build()
                val reply = execute(
                    client, device, address, "POST", "/tap",
                    request.toByteArray(),
                )
                val response = HubApi.TapResponse.parseFrom(reply)
                if (!response.ok) {
                    // Stale picture: re-fetch rather than reporting a failure.
                    // The tap is not wrong, it is late.
                    withContext(Dispatchers.Main) { loadPreview() }
                    return@launch
                }
                if (response.changed) {
                    withContext(Dispatchers.Main) { loadPreview() }
                }
            } catch (e: Exception) {
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.preview_failed)
            }
        }
    }

    /** Scene identity of the last frame fetched, needed by `/tap`. */
    @Volatile
    private var previewScene: String? = null

    fun setScreensaverIdle(minutes: Int) {
        val device = _selected.value ?: return
        postSettings(
            device, HubApi.DesiredSettings.newBuilder().setScreensaverIdleMin(minutes),
        ) {
            refreshStatus()
        }
    }

    fun setScreensaverInterval(seconds: Int) {
        val device = _selected.value ?: return
        postSettings(
            device, HubApi.DesiredSettings.newBuilder().setScreensaverIntervalS(seconds),
        ) {
            refreshStatus()
        }
    }

    fun setScreensaverMode(mode: String) {
        val device = _selected.value ?: return
        postSettings(
            device, HubApi.DesiredSettings.newBuilder().setScreensaverMode(wireScreensaverMode(mode)),
        ) {
            refreshStatus()
        }
    }

    /**
     * Pushes display/localization settings to the wall unit.
     *
     * Keyed by the schema's own field names, so a caller reads like the
     * contract and an unknown key is a compile error in [applyDisplayField]
     * rather than a silently ignored string.
     */
    fun setDisplay(vararg pairs: Pair<String, Any?>) {
        val device = _selected.value ?: return
        val display = HubApi.DesiredDisplay.newBuilder()
        var any = false
        pairs.forEach { (k, v) ->
            if (v == null) return@forEach
            if (applyDisplayField(display, k, v)) any = true
        }
        if (!any) return
        postSettings(device, HubApi.DesiredSettings.newBuilder().setDisplay(display)) {
            refreshStatus()
        }
    }

    /**
     * Writes the four frame insets together.
     *
     * The generic [setDisplay] sends one field at a time, which is right for a
     * stepper tap but cannot express a reset — "clear the stored value" is not
     * one of the four edge fields. Sending all four as the default is the
     * protocol's way of saying the same thing, and it is one request so the
     * wall never lays out an intermediate combination.
     */
    fun setEdgeInsets(insets: List<Int>) {
        val device = _selected.value ?: return
        val values = if (insets.size == 4) insets else DEFAULT_EDGE_INSETS
        val display = HubApi.DesiredDisplay.newBuilder()
            .setEdgeLeft(values[0])
            .setEdgeTop(values[1])
            .setEdgeRight(values[2])
            .setEdgeBottom(values[3])
        postSettings(device, HubApi.DesiredSettings.newBuilder().setDisplay(display)) {
            refreshStatus()
        }
    }

    private fun applyDisplayField(
        builder: HubApi.DesiredDisplay.Builder,
        key: String,
        value: Any,
    ): Boolean {
        when (key) {
            "font_scale" -> builder.setFontScale(value.toString())
            "ui_scale" -> builder.setUiScale(value.toString())
            "language" -> builder.setLanguage(value.toString())
            "timezone" -> builder.setTimezone(value.toString())
            "week_start" -> builder.setWeekStart(value.toString())
            "temp_unit" -> builder.setTempUnit(value.toString())
            "motion" -> builder.setMotion(value.toString())
            "clock_24" -> builder.setClock24(value as Boolean)
            // Sent one edge at a time: the route overlays the present edges on
            // the stored set, so moving the left edge cannot reset the rest.
            "edge_left" -> builder.setEdgeLeft(value as Int)
            "edge_top" -> builder.setEdgeTop(value as Int)
            "edge_right" -> builder.setEdgeRight(value as Int)
            "edge_bottom" -> builder.setEdgeBottom(value as Int)
            else -> return false
        }
        return true
    }

    /** Back to the role picker (single app, two roles). */
    fun clearRole() {
        viewModelScope.launch {
            com.monthbird.app.data.SettingsStore.get(getApplication()).setRole("")
        }
    }

    fun triggerRefresh() {
        val device = _selected.value ?: return
        post(device, "/refresh", { HubApi.RefreshRequest.getDefaultInstance() }) {
            refreshStatus()
        }
    }

    private fun post(
        device: WallDevice,
        path: String,
        build: (HubApi.WriteContext) -> com.google.protobuf.Message,
        queueOffline: Boolean = false,
        onDone: () -> Unit,
    ) {
        // Every mutation carries an op id; a replay after a lost reply (or a
        // queued offline write) must not apply the change twice.
        //
        // Management changes state the caller already saw: if the wall moved on
        // in the meantime (another phone changed the same resource), a 409 is
        // better than silently overwriting. Data-plane writes stay
        // last-write-wins: two phones typing different events never conflict.
        val context = HubApi.WriteContext.newBuilder()
            .setOpId(java.util.UUID.randomUUID().toString())
            .setBaseRev(if (path in GUARDED_PATHS) _status.value?.revision ?: 0L else 0L)
            .build()
        val message = build(context)
        val wireBody = message.toByteArray()
        // Disconnected wall unit: fail fast with a clear prompt instead of
        // attempting a doomed request and showing a network error. Durable
        // content (events) is queued instead of thrown away.
        if (_online.value != true) {
            if (queueOffline) {
                queue(device, path, wireBody, context.opId)
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.offline_queued)
            } else {
                _message.value = getApplication<android.app.Application>()
                    .getString(com.monthbird.app.R.string.not_connected)
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val address = (_endpoint.value ?: WallEndpoint.lan(device.host, device.port)).address
            runCatching {
                execute(
                    client,
                    device,
                    address,
                    "POST",
                    path,
                    wireBody,
                    contentType = protoType,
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
                        queue(device, path, wireBody, context.opId)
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

    private fun queue(device: WallDevice, path: String, body: ByteArray, opId: String) {
        pendingOps.add(
            PendingOps.Op(
                id = opId,
                host = device.host,
                port = device.port,
                path = path,
                body = body,
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    // ---- wire helpers ------------------------------------------------------

    /**
     * Asks the hub for protobuf and decodes it.
     *
     * Every product request names the encoding explicitly. The hub answers JSON
     * to anyone who does not ask, which is what keeps curl usable; the app
     * always asks, so what it parses is what the schema defines.
     */
    private suspend fun decodeStatus(bytes: ByteArray): HubApi.StatusSnapshot =
        HubApi.StatusSnapshot.parseFrom(bytes)

    private fun wireDate(date: LocalDate): dcc.v0.DeviceCalendarCore.CalendarDate =
        dcc.v0.DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(date.year)
            .setMonth(date.monthValue)
            .setDay(date.dayOfMonth)
            .build()

    private fun toLocalEvent(event: HubApi.LocalEvent): LocalEvent = LocalEvent(
        id = event.id,
        title = event.title,
        kind = com.monthbird.app.hub.model.LocalEventKind.from(event.kind),
        date = LocalDate.of(event.date.year, event.date.month, event.date.day),
        allDay = event.allDay,
        startMinute = event.startMinute,
        durationMinutes = event.durationMinutes,
        yearly = event.yearly,
        colorIndex = event.colorIndex,
        note = event.note,
        calendarId = event.calendarId,
        actorFp = event.actorFp.takeIf { it.isNotBlank() },
        createdAt = event.createdAt,
    )

    /** A queued write, read back as the event the phone is holding. */
    private fun fromInput(input: HubApi.LocalEventInput): LocalEvent = LocalEvent(
        id = input.id,
        title = input.title,
        kind = com.monthbird.app.hub.model.LocalEventKind.from(input.kind),
        date = if (input.hasDate()) {
            LocalDate.of(input.date.year, input.date.month, input.date.day)
        } else LocalDate.now(),
        allDay = input.allDay,
        startMinute = input.startMinute,
        durationMinutes = input.durationMinutes,
        yearly = input.yearly,
        colorIndex = input.colorIndex,
        note = input.note,
        calendarId = input.calendarId,
        actorFp = null,
        createdAt = 0L,
    )

    private fun wireScreensaverMode(mode: String): HubApi.ScreensaverMode =
        if (mode.equals("shuffle", ignoreCase = true)) {
            HubApi.ScreensaverMode.SCREENSAVER_MODE_SHUFFLE
        } else {
            HubApi.ScreensaverMode.SCREENSAVER_MODE_SEQUENCE
        }

    private fun toWallMember(member: HubApi.MemberView): WallMember = WallMember(
        fingerprint = member.fingerprint,
        displayName = member.displayName.ifBlank { "Member" },
        avatar = member.avatar,
        familyRole = member.familyRole,
        colorIndex = member.colorIndex.mod(MemberProfile.COLOR_COUNT),
        role = wireName(member.role, "viewer"),
    )

    /**
     * The wire spelling of an enum value.
     *
     * The hub prints `CALENDAR_KIND_LOCAL` as `local`; this reverses that
     * for the UI, which stores and compares the lowercase names.
     */
    private fun wireName(
        value: com.google.protobuf.ProtocolMessageEnum,
        fallback: String,
    ): String {
        // ProtocolMessageEnum is an interface without a `name` property; the
        // descriptor carries both the value name and its enum type.
        val number = value.number
        val type = value.descriptorForType
        val entry = type.findValueByNumber(number) ?: return fallback
        val name = entry.name
        if (name.endsWith("_UNSPECIFIED")) return fallback
        val typePrefix = type.name
            .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
            .uppercase() + "_"
        return (if (name.startsWith(typePrefix)) name.removePrefix(typePrefix) else name)
            .lowercase()
    }

    private fun wireName(value: HubApi.ControllerRole, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireName(value: HubApi.CalendarKind, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireName(value: HubApi.CalendarState, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireName(value: HubApi.CalendarAccess, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireName(value: HubApi.ViewMode, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireName(value: HubApi.ScreensaverMode, fallback: String): String =
        wireName(value as com.google.protobuf.ProtocolMessageEnum, fallback)

    private fun wireRole(value: HubApi.ControllerRole): String? =
        wireName(value, "").takeIf { it.isNotBlank() }

    private fun wireViewMode(mode: String): HubApi.ViewMode = when (mode.lowercase()) {
        "week" -> HubApi.ViewMode.VIEW_MODE_WEEK
        "timeline" -> HubApi.ViewMode.VIEW_MODE_TIMELINE
        "year" -> HubApi.ViewMode.VIEW_MODE_YEAR
        else -> HubApi.ViewMode.VIEW_MODE_MONTH
    }

    /** One settings write: every caller supplies only the fields it changes. */
    private fun postSettings(
        device: WallDevice,
        desired: HubApi.DesiredSettings.Builder,
        onDone: () -> Unit,
    ) {
        post(device, "/settings", { context ->
            HubApi.SettingsWrite.newBuilder()
                .setContext(context)
                .setDesired(desired)
                .build()
        }, onDone = onDone)
    }

    /** Wall error text from the sealer's plaintext JSON, or a generic prompt. */
    private fun httpMessage(error: HttpFailure): String {
        // The failure carries the unsealed body, which is a HubError message.
        val detail = runCatching {
            HubApi.HubError.parseFrom(error.body).message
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
        address: com.monthbird.app.net.HubAddress,
        method: String,
        path: String,
        body: ByteArray = ByteArray(0),
        contentType: MediaType = protoType,
        accept: String = OccurrencePage.PROTOBUF,
        /**
         * Ask the wall to seal its reply.
         *
         * False for `/render`: the reply there is a PNG, and a sealed envelope is
         * a JSON wrapper around ciphertext. Requesting one would hand this method
         * a document where it expected pixels, and the image would decode to
         * nothing. Signing still happens, so the frame stays authenticated; only
         * the envelope is skipped.
         */
        sealedReply: Boolean = true,
        /**
         * Runs before the body is consumed, so a caller can read response
         * headers that only exist on media responses — `/render` puts the scene
         * identity in `X-MB-Scene`, and that value is the only thing `/tap`
         * accepts.
         */
        onResponse: ((okhttp3.Response) -> Unit)? = null,
    ): ByteArray {
        // The *route* path is what gets signed; the public URL (scheme, port,
        // and a reverse proxy's prefix) is address arithmetic. Folding a prefix
        // into the signed path would break every request behind a tunnel.
        val builder = Request.Builder().url(address.url(path))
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
        if (sealable && sealedReply && method == "POST" && path != "/photo") {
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
            if (sealable && sealedReply) {
                builder.addHeader(com.monthbird.app.pairing.SealedEnvelope.HEADER, "1")
            }
        }
        builder.header("Accept", accept)
        if (method == "GET") {
            builder.get()
        } else {
            builder.method(method, wireBody.toRequestBody(contentType))
        }
        http.newCall(builder.build()).execute().use { resp ->
            onResponse?.invoke(resp)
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
            if (!resp.isSuccessful) throw HttpFailure(resp.code, plain)
            return plain
        }
    }

    /** Text response for the many endpoints that are still JSON documents. */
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
