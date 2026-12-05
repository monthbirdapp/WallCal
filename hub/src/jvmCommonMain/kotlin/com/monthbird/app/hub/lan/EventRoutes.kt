package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.policy.AccessPolicy
import com.monthbird.app.hub.policy.EventInput
import com.monthbird.app.hub.policy.EventInputRules
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Event reads and writes on the addressable calendars.
 *
 * All validation and authorisation is delegated: [EventInputRules] decides what
 * a well-formed event is and [AccessPolicy] decides who may write where. This
 * class only maps a request body onto those rules and records the revision.
 */
class EventRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): LanResponse {
        val (nodes, grants) = runBlocking {
            ctx.store.ensureCalendarsMigrated()
            ctx.store.calendars() to ctx.store.calendarGrants()
        }
        val actorFp = caller()?.fingerprint
        val readable = AccessPolicy.readableIds(nodes, grants, actorFp, currentRole())
        val events = ctx.store.localEventsSnapshot().filter { it.calendarId in readable }
        val response = HubApi.EventListResponse.newBuilder()
            .setOk(true)
            .setRevision(currentRevision())
        events.forEach { response.addEvents(WireMap.event(it)) }
        return respond(response.build())
    }

    fun apply(request: HubApi.EventWrite): LanResponse {
        val add = if (request.hasAdd()) request.add else null
        val remove = request.remove.trim()
        if (add == null && remove.isEmpty()) return badRequest("nothing to do")

        return withGate(request.context) { opId ->
            val actor = caller()
            val (nodes, grants) = runBlocking {
                ctx.store.ensureCalendarsMigrated()
                ctx.store.calendars() to ctx.store.calendarGrants()
            }
            val nodesById = nodes.filterNot { it.deleted }.associateBy { it.id }
            val role = currentRole()

            fun mayEdit(calendarId: String): Boolean = AccessPolicy.mayWriteEvents(
                node = nodesById[calendarId],
                nodes = nodes,
                grants = grants,
                actorFp = actor?.fingerprint,
                role = role,
            )

            if (add != null) {
                val parsed = EventInputRules.validate(rawFrom(add, actor?.fingerprint))
                val event = when (parsed) {
                    is EventInput.Rejected -> return@withGate badRequest("invalid event")
                    is EventInput.Accepted -> parsed.event
                }
                if (!mayEdit(event.calendarId)) {
                    return@withGate forbidden("cannot write to this calendar")
                }
                // The member's colour wins over whatever the phone guessed:
                // two members sharing a colour merge into one timeline column.
                val stamped = if (actor != null) {
                    val color = runBlocking { ctx.store.memberProfile(actor.fingerprint)?.colorIndex }
                    event.copy(actorFp = actor.fingerprint, colorIndex = color ?: event.colorIndex)
                } else event
                runBlocking { ctx.store.addLocalEvent(stamped) }
            }

            if (remove.isNotEmpty()) {
                val stored = ctx.store.localEventsSnapshot().firstOrNull { it.id == remove }
                if (stored != null && !mayEdit(stored.calendarId)) {
                    return@withGate forbidden("cannot delete from this calendar")
                }
                runBlocking { ctx.store.removeLocalEvent(remove) }
            }

            ctx.bump(
                type = "event",
                entityId = add?.id?.takeIf { it.isNotBlank() } ?: remove,
                // An add that names an id is an update: the id is the identity,
                // so the wire does not need a second verb to say so.
                action = if (add != null) "upsert" else "delete",
                opId = opId,
            )
            ack()
        }
    }

    /** Maps the wire fields onto the validator's input; no rules live here. */
    private fun rawFrom(o: HubApi.LocalEventInput, actorFp: String?): EventInputRules.Raw =
        EventInputRules.Raw(
            id = o.id.takeIf { it.isNotBlank() },
            title = o.title,
            kind = o.kind.takeIf { it.isNotBlank() },
            date = if (o.hasDate()) WireMap.date(o.date) else null,
            allDay = if (o.hasAllDay()) o.allDay else null,
            startMinute = if (o.hasStartMinute()) o.startMinute else null,
            durationMinutes = if (o.hasDurationMinutes()) o.durationMinutes else null,
            yearly = if (o.hasYearly()) o.yearly else null,
            colorIndex = if (o.hasColorIndex()) o.colorIndex else null,
            note = o.note.takeIf { it.isNotEmpty() },
            calendarId = o.calendarId.takeIf { it.isNotBlank() },
            actorFp = actorFp,
            // Attribution is the caller's, never the phone's to assert.
            createdAt = null,
        )
}

/**
 * Pre-expanded occurrence pages.
 *
 * The rules are in the hub's [com.monthbird.app.hub.page.OccurrencePageBuilder];
 * this maps query parameters onto it and renders the result, because a page is
 * what a display actually draws and the wire shape is this host's concern.
 */
class OccurrenceRoutes(ctx: LanContext) : Routes(ctx) {

    companion object {
        /** A page is one screen, not a year. */
        const val MAX_RANGE_DAYS = 62L
    }

    fun page(params: Map<String, String>): LanResponse {
        val from = parseDay(params["from"])
            ?: return badRequest("from required (YYYY-MM-DD)")
        val to = parseDay(params["to"])
            ?: return badRequest("to required (YYYY-MM-DD)")
        if (!to.isAfter(from)) return badRequest("to must be after from")
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            return badRequest("range too large")
        }
        val zoneRaw = params["zone"].orEmpty()
            .ifBlank { ZoneId.systemDefault().id }
        val zone = runCatching { ZoneId.of(zoneRaw) }.getOrNull()
            ?: return badRequest("unknown zone")

        val actor = caller()
        val result = runBlocking {
            pageBuilder().build(from, to, zone, actor?.fingerprint, currentRole())
        }
        return when (result) {
            is com.monthbird.app.hub.page.PageResult.Rejected -> badRequest(result.reason)
            is com.monthbird.app.hub.page.PageResult.Ok -> OccurrencePageCodec.encode(
                revision = result.revision,
                algo = result.algo,
                zone = result.zone,
                from = result.from,
                to = result.to,
                occurrences = result.occurrences,
                protobuf = wantsProtobuf(),
            )
        }
    }

    /**
     * Adapter between the hub's page builder and this host's data sources. The
     * builder holds the rules; this only supplies IO.
     */
    private fun pageBuilder() = com.monthbird.app.hub.page.OccurrencePageBuilder(
        object : com.monthbird.app.hub.page.PageInputs {
            override suspend fun nodes(): List<CalendarNode> {
                ctx.store.ensureCalendarsMigrated()
                return ctx.store.calendars()
            }

            override suspend fun grants() =
                ctx.store.calendarGrants()

            override suspend fun feeds() =
                ctx.feeds.feedsWithEvents().map { snapshot ->
                    com.monthbird.app.hub.page.FeedSource(
                        calendarId = snapshot.calendarId,
                        url = snapshot.url,
                        colorIndex = snapshot.colorIndex,
                        events = snapshot.events,
                    )
                }

            override suspend fun localEvents(): List<LocalEvent> =
                ctx.store.localEventsSnapshot()

            // A scheduled checklist is a task on its day, so it comes through
            // the same page as everything else. Deliberately unfiltered by
            // grants: a checklist is household content with no owning calendar,
            // and the route that created it already required EDITOR.
            override suspend fun checklists() = ctx.store.checklists()

            // Names for assigned tasks. The wall reads `memberProfiles` from
            // its own store; the hub has the same list through `memberProfiles()`.
            override suspend fun memberNames(): Map<String, String> {
                ctx.store.ensureMemberProfilesMigrated()
                return ctx.store.memberProfiles().associate { it.fingerprint to it.displayName }
            }

            override fun revision(): Long = currentRevision()
        }
    )

    private fun parseDay(raw: String?): LocalDate? =
        runCatching { raw?.let(LocalDate::parse) }.getOrNull()
}
