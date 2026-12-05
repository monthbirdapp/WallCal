package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.HubScreen
import com.monthbird.app.hub.settings.SettingsCatalog
import com.monthbird.app.hub.settings.SettingsWire
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * The screens this hub drives: `GET /screens`, `POST /screens`, `/screens/settings`
 * and `/screens/remove`.
 *
 * The product's shape is one family calendar per hub and many screens per
 * calendar. This is the endpoint that admits the second and third screen is a
 * *thing* rather than the hub duplicated: a controller can list them, name them,
 * and change one panel's font scale without touching the other's.
 *
 * Two rules carry the whole design:
 *
 *  - **The calendar is the hub's; display settings are the screen's.** A
 *    screen-scoped id may be overridden per panel. Anything else — the assistant
 *    endpoint, a subscription, the household's language — is refused with the id
 *    named, because storing a per-panel copy is how two panels start disagreeing
 *    about something the family set once, with no way to tell which is right.
 *  - **Absent is not empty.** An id missing from a screen's overrides means
 *    "inherit the hub's value", not "unset". That is what makes an untouched
 *    panel follow the household automatically, and it is why clearing is its own
 *    field rather than an empty value.
 */
class ScreenRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): LanResponse {
        val now = System.currentTimeMillis() / 1000
        val stored = runBlocking { ctx.store.screensFlow.first() }
        val response = HubApi.ScreenListResponse.newBuilder()
            .setOk(true)
            .setRevision(currentRevision())
        stored.forEach { screen ->
            // Liveness comes from traffic we have actually seen, not from the
            // stored flag: a panel that was unplugged ten minutes ago must not
            // still read as online because it wrote "online: true" once.
            //
            // The hub's own panel is the exception: nothing dials in to report
            // it, so presence would always be empty and the one screen that is
            // definitionally working would show as offline.
            val live = if (screen.local) true else ctx.screens.seen(screen.id, now)
            response.addScreens(view(screen.copy(online = live)))
        }
        return respond(response.build())
    }

    /**
     * A panel announcing itself.
     *
     * Idempotent by fingerprint. A mirror re-sends this on every connect, and a
     * second entry for one physical screen is a list the household cannot act
     * on — there is no way to tell which "Kitchen" is the real one.
     *
     * A panel may not claim the hub's own id: `local` is the hub's display and
     * naming a mirror that is how one panel's settings would start editing the
     * hub's.
     */
    fun register(request: HubApi.ScreenRegister): LanResponse {
        val id = request.id.trim()
        if (id.isEmpty()) return badRequest("id required")
        if (id == HubScreen.LOCAL_ID) return badRequest("'${HubScreen.LOCAL_ID}' is the hub's own screen")
        val tier = request.tier.trim().lowercase().ifEmpty { "data" }
        if (tier != "data" && tier != "frame") return badRequest("tier must be data or frame")

        return withGate(request.context) { opId ->
            val screen = HubScreen(
                id = id,
                name = request.name.trim().take(HubScreen.MAX_NAME).ifEmpty { "Screen" },
                tier = tier,
                lastSeen = System.currentTimeMillis() / 1000,
                online = true,
            )
            runBlocking { ctx.store.upsertScreen(screen) }
            ctx.screens.touch(id)
            ctx.bump(type = "screen", entityId = id, action = "upsert", opId = opId)
            val stored = runBlocking { ctx.store.screensFlow.first() }
                .firstOrNull { it.id == id } ?: screen
            respond(
                HubApi.ScreenResponse.newBuilder()
                    .setOk(true)
                    .setRevision(currentRevision())
                    .setScreen(view(stored.copy(online = true)))
                    .build(),
            )
        }
    }

    /**
     * Writes settings for one screen.
     *
     * Validation is the same catalog the wall uses, plus one extra rule: the id
     * must be screen-scoped. The refusal names the id and says where to change
     * it instead — a generic "not allowed" leaves a client developer guessing.
     */
    fun settings(request: HubApi.ScreenSettingsWrite): LanResponse {
        val id = request.screenId.trim()
        if (id.isEmpty()) return badRequest("screen_id required")
        val screens = runBlocking { ctx.store.screensFlow.first() }
        if (screens.none { it.id == id }) return notFound("unknown screen")
        if (!ScreenPolicy.writable(id)) {
            // The hub's own panel *is* the hub: its settings are the hub's, and
            // /settings already writes them. Accepting a second path here would
            // create two writers for one value.
            return badRequest("'${HubScreen.LOCAL_ID}' is the hub's own screen; use /settings")
        }

        val display = if (request.hasDesired() && request.desired.hasDisplay()) {
            request.desired.display
        } else null
        val writes = SettingsWire.fromDesired(request.desired, display)

        for ((settingId, value) in writes) {
            if (settingId == SettingsWire.EDGE_OVERRIDES) continue
            val verdict = ScreenPolicy.check(settingId, value)
            if (verdict != ScreenPolicy.Verdict.Ok) {
                return badRequest(ScreenPolicy.explain(verdict))
            }
        }

        val clear = request.clearList.filter { it.isNotBlank() }
        for (settingId in clear) {
            // Clearing takes the same rule as writing: a hub-level id has no
            // per-screen copy to remove, so "clear" on one is a client bug that
            // would otherwise pass silently.
            val verdict = ScreenPolicy.check(settingId, SettingsCatalog.default(settingId))
            if (verdict is ScreenPolicy.Verdict.Unknown ||
                verdict is ScreenPolicy.Verdict.NotWritable ||
                verdict is ScreenPolicy.Verdict.Household
            ) {
                return badRequest(ScreenPolicy.explain(verdict))
            }
        }

        return withGate(request.context) { opId ->
            writes[SettingsWire.EDGE_OVERRIDES]?.let { raw ->
                val overrides = SettingsWire.edgeOverrides(raw)
                if (overrides.isNotEmpty()) {
                    val current = EdgeInsetCodec.decode(
                        runBlocking { ctx.store.screensFlow.first() }
                            .first { it.id == id }.overrides["edge_insets"].orEmpty()
                    )
                    val next = EdgeInsetCodec.overlay(current, overrides)
                    if (next.any { it < 0 || it > SettingsCatalog.MAX_EDGE_DP }) {
                        return@withGate badRequest(
                            "edge insets must be 0..${SettingsCatalog.MAX_EDGE_DP} dp"
                        )
                    }
                    runBlocking {
                        ctx.store.setScreenOverride(id, "edge_insets", EdgeInsetCodec.encode(next))
                    }
                }
            }
            for ((settingId, value) in writes) {
                if (settingId == SettingsWire.EDGE_OVERRIDES) continue
                runBlocking { ctx.store.setScreenOverride(id, settingId, value) }
            }
            for (settingId in clear) {
                runBlocking { ctx.store.setScreenOverride(id, settingId, null) }
            }

            ctx.bump(type = "screen", entityId = id, action = "settings", opId = opId)
            val updated = runBlocking { ctx.store.screensFlow.first() }.first { it.id == id }
            respond(
                HubApi.ScreenResponse.newBuilder()
                    .setOk(true)
                    .setRevision(currentRevision())
                    .setScreen(view(updated))
                    .build(),
            )
        }
    }

    fun remove(request: HubApi.ScreenIdRequest): LanResponse {
        val id = request.id.trim()
        if (id.isEmpty()) return badRequest("id required")
        if (id == HubScreen.LOCAL_ID) {
            return badRequest(
                "'${HubScreen.LOCAL_ID}' is the hub's own screen and cannot be removed"
            )
        }
        return withGate(request.context) { opId ->
            val removed = runBlocking { ctx.store.removeScreen(id) }
            if (!removed) return@withGate notFound("unknown screen")
            ctx.screens.forget(id)
            ctx.bump(type = "screen", entityId = id, action = "remove", opId = opId)
            ack()
        }
    }

    private fun view(screen: HubScreen): HubApi.ScreenView = HubApi.ScreenView.newBuilder()
        .setId(screen.id)
        .setName(screen.name)
        .setTier(screen.tier)
        .setLocal(screen.local)
        .setLastSeen(screen.lastSeen)
        .setOnline(screen.online)
        .also { builder ->
            screen.overrides
                .filterKeys { SettingsCatalog.isScreenScoped(it) }
                .toSortedMap()
                .forEach { (k, v) ->
                    builder.addOverrides(
                        HubApi.ScreenSetting.newBuilder().setId(k).setValue(v).build()
                    )
                }
        }
        .build()
}
