package com.monthbird.app.hub.lan

import com.monthbird.app.pairing.ControllerRole
import org.json.JSONObject

/**
 * The route table, with the authorisation requirement stated next to each
 * entry. This is the whole API surface in one place: a reader can see every
 * endpoint and the minimum role it needs without opening seven files.
 *
 * It returns [LanResponse], so no transport type appears here. The Android app
 * wraps this in NanoHTTPD; a headless host wraps it in whatever it uses.
 */
class LanRouter(private val ctx: LanContext, private val port: Int) {

    private val pairing = PairingRoutes(ctx, port)
    private val calendars = CalendarRoutes(ctx)
    private val events = EventRoutes(ctx)
    private val occurrences = OccurrenceRoutes(ctx)
    private val controllers = ControllerRoutes(ctx)
    private val settings = SettingsRoutes(ctx)
    private val status = StatusRoutes(ctx)
    private val hub = HubRoutes(ctx)

    /**
     * Dispatches one request.
     *
     * @param params query parameters with repeated keys already collapsed
     * @param body the unsealed request body, empty for GET
     */
    fun route(
        method: String,
        pathRaw: String,
        params: Map<String, String>,
        body: String,
    ): LanResponse {
        val path = pathRaw.trimEnd('/')
        val json = when {
            body.isBlank() -> JSONObject()
            else -> runCatching { JSONObject(body) }.getOrElse {
                return LanResponse(
                    LanResponse.BAD_REQUEST,
                    JSONObject().put("error", "malformed body").toString(),
                )
            }
        }

        return when {
            method == "POST" && path == "/pair" -> pairing.pair(json)
            method == "GET" && path == "/status" -> status.status()
            method == "GET" && path == "/sync" -> hub.sync(params)
            method == "GET" && path == "/live" -> hub.live(params)
            method == "GET" && path == "/occurrences" -> occurrences.page(params)
            method == "GET" && path == "/controllers" -> controllers.list()
            method == "POST" && path == "/controllers/role" ->
                denied(ControllerRole.ADMIN) ?: controllers.setRole(json)
            method == "POST" && path == "/controllers/remove" ->
                denied(ControllerRole.ADMIN) ?: controllers.remove(json)
            method == "POST" && path == "/profile" -> controllers.updateProfile(json)
            method == "POST" && path == "/device/name" ->
                denied(ControllerRole.ADMIN) ?: controllers.renameDevice(json)
            method == "GET" && path == "/calendars" -> calendars.list()
            method == "POST" && path == "/calendars/bind" -> calendars.bind(json)
            method == "POST" && path == "/calendars/unbind" -> calendars.unbind(json)
            method == "POST" && path == "/calendars/share" -> calendars.share(json)
            method == "POST" && path == "/calendars/revoke" -> calendars.revoke(json)
            method == "POST" && path == "/calendars/visibility" -> calendars.visibility(json)
            method == "POST" && path == "/settings" ->
                denied(ControllerRole.ADMIN) ?: settings.apply(json)
            method == "POST" && path == "/feeds" ->
                denied(ControllerRole.ADMIN) ?: settings.feeds(json)
            method == "GET" && path == "/events" -> events.list()
            method == "POST" && path == "/events" ->
                denied(ControllerRole.EDITOR) ?: events.apply(json)
            method == "POST" && path == "/photo" ->
                denied(ControllerRole.ADMIN) ?: hub.photo()
            method == "POST" && path == "/message" ->
                denied(ControllerRole.EDITOR) ?: hub.message(json)
            method == "POST" && path == "/refresh" ->
                denied(ControllerRole.ADMIN) ?: hub.refresh()
            else -> LanResponse(
                LanResponse.NOT_FOUND,
                JSONObject().put("error", "unknown route").toString(),
            )
        }
    }

    /** Routes that never require authentication. */
    fun isOpen(path: String): Boolean = path.trimEnd('/').startsWith("/pair")

    /** Does this request need a signed caller? */
    fun requiresAuth(path: String, pairedCount: Int): Boolean =
        !isOpen(path) && pairedCount > 0

    private fun denied(min: ControllerRole): LanResponse? {
        val role = ctx.caller?.role ?: ControllerRole.OWNER
        return if (role.atLeast(min)) null
        else LanResponse(
            LanResponse.FORBIDDEN,
            JSONObject().put("error", "requires ${min.name.lowercase()} role").toString(),
        )
    }
}
