package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * One screen showing this hub's calendar.
 *
 * A family calendar belongs to exactly one hub, and a hub drives *many* screens.
 * Each of those screens is a real object rather than "the hub, duplicated":
 *
 *  - the **calendar and its members** are the hub's — one truth, every screen
 *    draws it;
 *  - the **display settings** are the screen's own — a small panel in a hallway
 *    wants a bigger font and a dimmer backlight than the one in the kitchen, and
 *    neither of those opinions is the other's business.
 *
 * That split is why this type exists at all instead of a second settings blob on
 * the hub. The hub already has a settings map for the panel it *is*; a screen
 * object is what lets a controller say "the hallway panel" and mean a particular
 * set of overrides, a particular tier, and a particular liveness signal.
 *
 * [overrides] holds catalog ids only, and only ids that
 * [com.monthbird.app.hub.settings.SettingsCatalog.isScreenScoped] accepts. A
 * value that is not in here is not "unset"; it is inherited from the hub, which
 * is what makes an unedited screen follow the household's choice.
 */
data class HubScreen(
    /** Stable identity: the panel's own device fingerprint. */
    val id: String,
    /** What the household calls this panel ("Kitchen", "Hallway"). */
    val name: String = "",
    /** DATA draws from occurrence pages, FRAME from `/render` pixels. */
    val tier: String = "data",
    /**
     * True when this panel owns its calendar (it *is* the hub's own screen).
     *
     * The first tier in the product: hub and screen on one device. It appears in
     * this list so a controller can name every screen from one place, but its
     * settings are the hub's own settings and it has no overrides of its own —
     * writing overrides to it would create a second copy of values the hub is
     * already the source of.
     */
    val local: Boolean = false,
    /** Catalog id → value. Absent means "inherit from the hub". */
    val overrides: Map<String, String> = emptyMap(),
    /** Last time this panel fetched or reported anything, epoch seconds. */
    val lastSeen: Long = 0L,
    /** True when a pair of requests completed from this panel. */
    val online: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("tier", tier)
        .put("local", local)
        .put("overrides", JSONObject().also { o -> overrides.forEach { o.put(it.key, it.value) } })
        .put("last_seen", lastSeen)
        .put("online", online)

    companion object {
        const val MAX_NAME = 32
        /** A screen that has not spoken in this long is shown as offline. */
        const val ONLINE_WINDOW_S = 90L
        const val LOCAL_ID = "local"

        fun fromJson(o: JSONObject): HubScreen? = runCatching {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val raw = o.optJSONObject("overrides") ?: JSONObject()
            val overrides = buildMap {
                val keys = raw.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    raw.optString(k).takeIf { it.isNotEmpty() }?.let { put(k, it) }
                }
            }
            HubScreen(
                id = id,
                name = o.optString("name").trim().take(MAX_NAME),
                tier = o.optString("tier", "data").lowercase(),
                local = o.optBoolean("local", false),
                overrides = overrides,
                lastSeen = o.optLong("last_seen", 0L),
                online = o.optBoolean("online", false),
            )
        }.getOrNull()

        fun listToJson(screens: List<HubScreen>): String =
            JSONArray().apply { screens.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<HubScreen> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }

        /**
         * The hub's own screen, which always exists.
         *
         * A hub with no separate panels is still a hub with one screen, and a
         * controller that lists screens should see the device in front of the
         * family rather than an empty list that looks like a fault.
         */
        fun local(name: String = ""): HubScreen = HubScreen(
            id = LOCAL_ID,
            name = name.ifBlank { "This screen" },
            tier = "data",
            local = true,
            online = true,
        )

        /** Fills in liveness from a timestamp rather than trusting a stored flag. */
        fun withLiveness(screen: HubScreen, nowS: Long): HubScreen = screen.copy(
            online = screen.local || (screen.lastSeen > 0 && nowS - screen.lastSeen <= ONLINE_WINDOW_S),
        )
    }
}
