package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import dcc.v0.DeviceCalendarCore
import dcc.v0.HubApi
import java.time.LocalDate

/**
 * Domain model to wire message, and back.
 *
 * The domain types stay what they are: `CalendarNode` is the stored tree node,
 * `LocalEvent` is shared with the wall UI, `MemberProfile` is persisted. The
 * generated messages are the wire form. This file is the only place the two
 * meet, so a field added to the schema shows up as a compile error here rather
 * than as a silently missing key on one side.
 *
 * Conversions that lose information are called out where they happen. The two
 * that matter:
 *
 * - `url` is blanked when the caller may not read it and `url_redacted` says
 *   so. The flag leaks only that the calendar is an ICS feed, which its `kind`
 *   already says; the controller needs it to tell "no feed" apart from "not
 *   yours" when deciding whether to offer the URL editor.
 * - `on_wall` is the *effective* visibility, not the stored flag: a child
 *   follows its parent, and the root is always shown.
 */
object WireMap {

    // ---- calendars ---------------------------------------------------------

    fun calendar(
        node: CalendarNode,
        access: CalendarAccess,
        nodes: List<CalendarNode>,
        showUrl: Boolean,
    ): HubApi.CalendarNode = HubApi.CalendarNode.newBuilder()
        .setId(node.id)
        .setName(node.name)
        .setKind(kind(node.kind))
        .setState(state(node.state))
        .setParentId(node.parentId.orEmpty())
        .setSourceKey(node.sourceKey)
        .setUrl(if (showUrl) node.url.orEmpty() else "")
        .setUrlRedacted(!showUrl && !node.url.isNullOrBlank())
        .setOwnerFp(node.ownerFp.orEmpty())
        .setOnWall(node.isOnWall(nodes))
        .setColorIndex(node.colorIndex)
        .setAccess(accessOf(access))
        .setCreatedAt(node.createdAt)
        .setUpdatedAt(node.updatedAt)
        .setDeleted(node.deleted)
        .build()

    fun kind(kind: CalendarKind): HubApi.CalendarKind = when (kind) {
        CalendarKind.LOCAL -> HubApi.CalendarKind.CALENDAR_KIND_LOCAL
        CalendarKind.ICS -> HubApi.CalendarKind.CALENDAR_KIND_ICS
    }

    fun state(state: CalendarState): HubApi.CalendarState = when (state) {
        CalendarState.MAIN -> HubApi.CalendarState.CALENDAR_STATE_MAIN
        CalendarState.CHILD -> HubApi.CalendarState.CALENDAR_STATE_CHILD
        CalendarState.SNAPSHOT -> HubApi.CalendarState.CALENDAR_STATE_SNAPSHOT
    }

    fun accessOf(access: CalendarAccess): HubApi.CalendarAccess = when (access) {
        CalendarAccess.READ -> HubApi.CalendarAccess.CALENDAR_ACCESS_READ
        CalendarAccess.EDIT -> HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT
        CalendarAccess.ADMIN -> HubApi.CalendarAccess.CALENDAR_ACCESS_ADMIN
        CalendarAccess.OWNER -> HubApi.CalendarAccess.CALENDAR_ACCESS_OWNER
    }

    /** A bind request's kind; an unknown or unspecified value means ICS, as before. */
    fun kindOf(kind: HubApi.CalendarKind): CalendarKind = when (kind) {
        HubApi.CalendarKind.CALENDAR_KIND_LOCAL -> CalendarKind.LOCAL
        else -> CalendarKind.ICS
    }

    fun accessOf(access: HubApi.CalendarAccess): CalendarAccess = when (access) {
        HubApi.CalendarAccess.CALENDAR_ACCESS_READ -> CalendarAccess.READ
        HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT -> CalendarAccess.EDIT
        HubApi.CalendarAccess.CALENDAR_ACCESS_ADMIN -> CalendarAccess.ADMIN
        HubApi.CalendarAccess.CALENDAR_ACCESS_OWNER -> CalendarAccess.OWNER
        else -> CalendarAccess.READ
    }

    // ---- members and roles -------------------------------------------------

    fun member(profile: MemberProfile, role: ControllerRole): HubApi.MemberView =
        HubApi.MemberView.newBuilder()
            .setFingerprint(profile.fingerprint)
            .setDisplayName(profile.displayName)
            .setAvatar(profile.avatar)
            .setFamilyRole(profile.familyRole)
            .setColorIndex(profile.colorIndex)
            .setRole(roleOf(role))
            .build()

    /** A paired controller with no profile yet still has to render. */
    fun fallbackProfile(controller: PairedController): MemberProfile = MemberProfile(
        fingerprint = controller.fingerprint,
        displayName = controller.name.ifBlank { "Member" },
        colorIndex = controller.fingerprint.hashCode().mod(MemberProfile.COLOR_COUNT),
        updatedAt = controller.pairedAt,
    )

    fun roleOf(role: ControllerRole): HubApi.ControllerRole = when (role) {
        ControllerRole.VIEWER -> HubApi.ControllerRole.CONTROLLER_ROLE_VIEWER
        ControllerRole.EDITOR -> HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR
        ControllerRole.ADMIN -> HubApi.ControllerRole.CONTROLLER_ROLE_ADMIN
        ControllerRole.OWNER -> HubApi.ControllerRole.CONTROLLER_ROLE_OWNER
    }

    fun roleOf(role: HubApi.ControllerRole): ControllerRole = when (role) {
        HubApi.ControllerRole.CONTROLLER_ROLE_VIEWER -> ControllerRole.VIEWER
        HubApi.ControllerRole.CONTROLLER_ROLE_ADMIN -> ControllerRole.ADMIN
        HubApi.ControllerRole.CONTROLLER_ROLE_OWNER -> ControllerRole.OWNER
        else -> ControllerRole.EDITOR
    }

    // ---- local events ------------------------------------------------------

    fun event(event: LocalEvent): HubApi.LocalEvent = HubApi.LocalEvent.newBuilder()
        .setId(event.id)
        .setTitle(event.title)
        .setKind(event.kind.name.lowercase())
        .setDate(date(event.date))
        .setAllDay(event.allDay)
        .setStartMinute(event.startMinute)
        .setDurationMinutes(event.durationMinutes)
        .setYearly(event.yearly)
        .setColorIndex(event.colorIndex)
        .setNote(event.note)
        .setCalendarId(event.calendarId)
        .setActorFp(event.actorFp.orEmpty())
        .setCreatedAt(event.createdAt)
        .build()

    // ---- dates and view modes ---------------------------------------------

    fun date(date: LocalDate): DeviceCalendarCore.CalendarDate =
        DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(date.year)
            .setMonth(date.monthValue)
            .setDay(date.dayOfMonth)
            .build()

    fun date(date: DeviceCalendarCore.CalendarDate): LocalDate =
        LocalDate.of(date.year, date.month, date.day)

    fun viewMode(mode: ViewMode): HubApi.ViewMode = when (mode) {
        ViewMode.MONTH -> HubApi.ViewMode.VIEW_MODE_MONTH
        ViewMode.WEEK -> HubApi.ViewMode.VIEW_MODE_WEEK
        ViewMode.TIMELINE -> HubApi.ViewMode.VIEW_MODE_TIMELINE
        ViewMode.TABLE -> HubApi.ViewMode.VIEW_MODE_TABLE
        ViewMode.CHECKLIST -> HubApi.ViewMode.VIEW_MODE_CHECKLIST
        ViewMode.YEAR -> HubApi.ViewMode.VIEW_MODE_YEAR
        ViewMode.DAY -> HubApi.ViewMode.VIEW_MODE_DAY
    }

    fun viewMode(mode: HubApi.ViewMode): ViewMode = when (mode) {
        HubApi.ViewMode.VIEW_MODE_WEEK -> ViewMode.WEEK
        HubApi.ViewMode.VIEW_MODE_TIMELINE -> ViewMode.TIMELINE
        HubApi.ViewMode.VIEW_MODE_TABLE -> ViewMode.TABLE
        HubApi.ViewMode.VIEW_MODE_CHECKLIST -> ViewMode.CHECKLIST
        HubApi.ViewMode.VIEW_MODE_YEAR -> ViewMode.YEAR
        else -> ViewMode.MONTH
    }

    /**
     * The stored spelling of a view mode.
     *
     * Settings are persisted as strings keyed by catalog id, so the wire enum has
     * to cross into that representation somewhere. This is that one place; a
     * third overload is safer than letting each caller lowercase `name`.
     */
    fun viewModeName(mode: HubApi.ViewMode): String = when (mode) {
        HubApi.ViewMode.VIEW_MODE_WEEK -> "week"
        HubApi.ViewMode.VIEW_MODE_TIMELINE -> "timeline"
        HubApi.ViewMode.VIEW_MODE_TABLE -> "table"
        HubApi.ViewMode.VIEW_MODE_CHECKLIST -> "checklist"
        HubApi.ViewMode.VIEW_MODE_YEAR -> "year"
        else -> "month"
    }

    fun screensaverMode(mode: String): HubApi.ScreensaverMode =
        if (mode.equals("shuffle", ignoreCase = true)) {
            HubApi.ScreensaverMode.SCREENSAVER_MODE_SHUFFLE
        } else {
            HubApi.ScreensaverMode.SCREENSAVER_MODE_SEQUENCE
        }

    /** The stored spelling, which the settings validator also accepts. */
    fun screensaverMode(mode: HubApi.ScreensaverMode): String = when (mode) {
        HubApi.ScreensaverMode.SCREENSAVER_MODE_SHUFFLE -> "shuffle"
        else -> "sequence"
    }

    fun eventKind(kind: String): String = LocalEventKind.from(kind).name.lowercase()
}
