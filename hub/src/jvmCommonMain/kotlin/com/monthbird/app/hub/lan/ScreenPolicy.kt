package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.HubScreen
import com.monthbird.app.hub.settings.SettingsCatalog

/**
 * The rules for writing one screen's settings, without a store or a request.
 *
 * Extracted because the interesting part of `/screens/settings` is not the I/O:
 * it is "may this id be given a per-panel value at all, and why not". Getting
 * that wrong is invisible until two panels disagree, so it is a pure function
 * with its own tests rather than a handful of `if` statements inside a route.
 *
 * Two failure shapes, deliberately worded differently: a client developer
 * reading a 400 needs to know whether the id was misspelled, is read-only, or is
 * a household fact they should be sending to `/settings`.
 */
object ScreenPolicy {

    /** Why a per-screen write is refused; null when it is fine. */
    sealed interface Verdict {
        data object Ok : Verdict
        data class Unknown(val id: String) : Verdict
        data class NotWritable(val id: String) : Verdict
        data class Household(val id: String) : Verdict
        data class Invalid(val id: String, val reason: String) : Verdict
    }

    /**
     * Checks one id/value pair.
     *
     * Order matters: "unknown" before "read-only" so a typo is reported as a
     * typo, and "household" before "invalid" so sending a hub fact per screen
     * says where to send it instead of complaining about the value.
     */
    fun check(id: String, value: String): Verdict {
        val def = SettingsCatalog.get(id) ?: return Verdict.Unknown(id)
        if (!def.writable) return Verdict.NotWritable(id)
        if (!SettingsCatalog.isScreenScoped(id)) return Verdict.Household(id)
        if (!def.accepts(value)) return Verdict.Invalid(id, def.explain(value))
        return Verdict.Ok
    }

    /** The message a controller sees for a refused write. */
    fun explain(verdict: Verdict): String = when (verdict) {
        Verdict.Ok -> ""
        is Verdict.Unknown ->
            "unknown setting '${verdict.id}'"
        is Verdict.NotWritable ->
            "${verdict.id} is not writable"
        is Verdict.Household ->
            "${verdict.id} is a hub setting, not a screen setting; change it with /settings"
        is Verdict.Invalid ->
            verdict.reason
    }

    /**
     * Whether [screenId] may be written at all.
     *
     * The hub's own panel is refused: its settings *are* the hub's settings, so
     * a second write path would mean two writers for one value and an obvious
     * way for them to diverge.
     */
    fun writable(screenId: String): Boolean = screenId.isNotBlank() && screenId != HubScreen.LOCAL_ID
}
