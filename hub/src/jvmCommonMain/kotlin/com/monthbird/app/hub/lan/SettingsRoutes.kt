package com.monthbird.app.hub.lan

import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.settings.SettingsCatalog
import com.monthbird.app.hub.settings.SettingsWire
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Wall settings and subscriptions: `POST /settings` and `POST /feeds`.
 *
 * Split from the calendar tree because it is a different kind of state: these
 * values are wall-local display attributes, not shared content, and they never
 * carry `base_rev` — an out-of-date settings write is simply overwritten, which
 * is what a person dragging a slider expects.
 */
class SettingsRoutes(ctx: LanContext) : Routes(ctx) {

    fun apply(request: HubApi.SettingsWrite): LanResponse {
        if (!request.hasDesired()) return badRequest("missing desired")
        val desired = request.desired
        return withGate(request.context) { opId ->
            val display = if (desired.hasDisplay()) desired.display else null
            val writes = SettingsWire.fromDesired(desired, display)

            // Validate and store every present field. One loop instead of two
            // dozen `if (hasX())` blocks: the accepted set, the bounds and the
            // defaults are all in SettingsCatalog, so a rule cannot be applied
            // in the route and forgotten in the other backend.
            for ((id, value) in writes) {
                if (id == SettingsWire.EDGE_OVERRIDES) continue
                val def = SettingsCatalog.get(id)
                    // A field the catalog does not know about is a controller
                    // built against a newer contract than this wall. Refusing is
                    // honest; silently dropping it would leave the phone showing
                    // a setting it thinks it changed.
                    ?: return@withGate badRequest("unknown setting '$id'")
                if (!def.writable) return@withGate badRequest("$id is not writable")
                if (!def.accepts(value)) return@withGate badRequest(def.explain(value))
            }

            // A reminder change re-arms alarms, so it is observed rather than
            // inferred later from a flow.
            val remindersChanged = writes.containsKey("reminders")

            for ((id, value) in writes) {
                if (id == SettingsWire.EDGE_OVERRIDES) continue
                runBlocking { ctx.store.setSetting(id, value) }
            }

            // Edge insets arrive as up to four optional fields and are stored as
            // one record, so they merge against the current value rather than
            // replacing it: a controller moving one edge must not reset the other
            // three.
            writes[SettingsWire.EDGE_OVERRIDES]?.let { raw ->
                val overrides = SettingsWire.edgeOverrides(raw)
                if (overrides.isNotEmpty()) {
                    val next = EdgeInsetCodec.overlay(
                        runBlocking { ctx.store.edgeInsetsFlow.first() },
                        overrides,
                    )
                    if (next.any { it < 0 || it > SettingsCatalog.MAX_EDGE_DP }) {
                        return@withGate badRequest(
                            "edge insets must be 0..${SettingsCatalog.MAX_EDGE_DP} dp"
                        )
                    }
                    runBlocking { ctx.store.setEdgeInsets(next) }
                }
            }

            if (remindersChanged) ctx.appScope.launch { ctx.onRemindersChanged?.invoke() }

            ctx.bump(type = "settings", action = "update", opId = opId)
            ack()
        }
    }

    fun feeds(request: HubApi.FeedWrite): LanResponse {
        val add = request.url.trim()
        val owner = request.ownerFp.trim().takeIf { it.isNotEmpty() }
        val name = request.name.trim()
        val remove = request.remove.trim()
        if (add.isEmpty() && remove.isEmpty()) return badRequest("nothing to do")

        return withGate(request.context) { opId ->
            if (owner != null) {
                val known = runBlocking { ctx.store.pairedControllers() }
                    .any { it.fingerprint == owner }
                if (!known) return@withGate badRequest("unknown subscription owner")
            }
            runBlocking {
                if (add.isNotEmpty()) ctx.feeds.addFeed(add, owner, name)
                if (remove.isNotEmpty()) ctx.feeds.removeFeed(remove)
                ctx.feeds.refreshAll(force = true)
            }
            ctx.bump(
                type = "subscription",
                entityId = if (add.isNotEmpty()) FeedSubscription.idFor(add) else remove,
                action = if (add.isNotEmpty()) "upsert" else "delete",
                opId = opId,
            )
            ack()
        }
    }
}
