package com.monthbird.app.lan

import com.monthbird.app.PerfTrace
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.policy.AccessPolicy
import com.monthbird.app.hub.policy.EventInput
import com.monthbird.app.hub.policy.EventInputRules
import com.monthbird.app.pairing.ControllerRole
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

    fun list(): Response {
        val (nodes, grants) = runBlocking {
            ctx.settings.ensureCalendarsMigrated()
            ctx.settings.calendars() to ctx.settings.calendarGrants()
        }
        val actorFp = caller()?.fingerprint
        val readable = AccessPolicy.readableIds(nodes, grants, actorFp, currentRole())
        val events = ctx.settings.localEventsSnapshot().filter { it.calendarId in readable }
        return json(
            Response.Status.OK,
            JSONObject().put("ok", true)
                .put("revision", currentRevision())
                .put("events", LanJson.events(events)),
        )
    }

    fun apply(body: JSONObject): Response {
        val update = body.optJSONObject("update")
        val add = body.optJSONObject("add") ?: update
        val remove = body.optString("remove", "").trim()
        if (add == null && remove.isEmpty()) return badRequest("nothing to do")

        return withGate(body) { opId ->
            PerfTrace.mark("lan-event-received")
            val actor = caller()
            val (nodes, grants) = runBlocking {
                ctx.settings.ensureCalendarsMigrated()
                ctx.settings.calendars() to ctx.settings.calendarGrants()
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
                    val color = runBlocking { ctx.settings.memberProfile(actor.fingerprint)?.colorIndex }
                    event.copy(actorFp = actor.fingerprint, colorIndex = color ?: event.colorIndex)
                } else event
                runBlocking { ctx.settings.addLocalEvent(stamped) }
                PerfTrace.mark("lan-event-persisted")
            }

            if (remove.isNotEmpty()) {
                val stored = ctx.settings.localEventsSnapshot().firstOrNull { it.id == remove }
                if (stored != null && !mayEdit(stored.calendarId)) {
                    return@withGate forbidden("cannot delete from this calendar")
                }
                runBlocking { ctx.settings.removeLocalEvent(remove) }
            }

            ctx.bump(
                type = "event",
                entityId = add?.optString("id")?.takeIf { it.isNotBlank() } ?: remove,
                action = when {
                    update != null -> "update"
                    add != null -> "upsert"
                    else -> "delete"
                },
                opId = opId,
            )
            PerfTrace.mark("lan-event-revision")
            okRevision()
        }
    }

    /** Maps the wire fields onto the validator's input; no rules live here. */
    private fun rawFrom(o: JSONObject, actorFp: String?): EventInputRules.Raw =
        EventInputRules.Raw(
            id = o.optString("id").takeIf { it.isNotBlank() },
            title = o.optString("title"),
            kind = o.optString("kind").takeIf { it.isNotBlank() },
            date = runCatching { LocalDate.parse(o.optString("date")) }.getOrNull(),
            allDay = if (o.has("all_day")) o.optBoolean("all_day") else null,
            startMinute = if (o.has("start_minute")) o.optInt("start_minute") else null,
            durationMinutes = if (o.has("duration_minutes")) o.optInt("duration_minutes") else null,
            yearly = if (o.has("yearly")) o.optBoolean("yearly") else null,
            colorIndex = if (o.has("color_index")) o.optInt("color_index") else null,
            note = o.optString("note").takeIf { it.isNotEmpty() },
            calendarId = o.optString("calendar_id").takeIf { it.isNotBlank() },
            actorFp = actorFp,
            createdAt = if (o.has("created_at")) o.optLong("created_at") else null,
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

    fun page(params: Map<String, List<String>>): Response {
        val from = parseDay(params["from"]?.firstOrNull())
            ?: return badRequest("from required (YYYY-MM-DD)")
        val to = parseDay(params["to"]?.firstOrNull())
            ?: return badRequest("to required (YYYY-MM-DD)")
        if (!to.isAfter(from)) return badRequest("to must be after from")
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            return badRequest("range too large")
        }
        val zoneRaw = params["zone"]?.firstOrNull().orEmpty()
            .ifBlank { ZoneId.systemDefault().id }
        val zone = runCatching { ZoneId.of(zoneRaw) }.getOrNull()
            ?: return badRequest("unknown zone")

        val actor = caller()
        val result = runBlocking {
            pageBuilder().build(from, to, zone, actor?.fingerprint, currentRole())
        }
        return when (result) {
            is com.monthbird.app.hub.page.PageResult.Rejected -> badRequest(result.reason)
            is com.monthbird.app.hub.page.PageResult.Ok -> json(
                Response.Status.OK,
                JSONObject()
                    .put("ok", true)
                    .put("revision", result.revision)
                    .put("algo", result.algo)
                    .put("zone", result.zone.id)
                    .put("from", result.from.toString())
                    .put("to", result.to.toString())
                    .put("occurrences", LanJson.occurrences(result.occurrences)),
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
                ctx.settings.ensureCalendarsMigrated()
                return ctx.settings.calendars()
            }

            override suspend fun grants() =
                ctx.settings.calendarGrants()

            override suspend fun feeds() =
                ctx.repo.feedsWithEvents().map { snapshot ->
                    com.monthbird.app.hub.page.FeedSource(
                        calendarId = snapshot.subscription.id,
                        url = snapshot.subscription.url,
                        colorIndex = snapshot.subscription.colorIndex,
                        events = snapshot.events,
                    )
                }

            override suspend fun localEvents(): List<LocalEvent> =
                ctx.settings.localEventsSnapshot()

            override fun revision(): Long = currentRevision()
        }
    )

    private fun parseDay(raw: String?): LocalDate? =
        runCatching { raw?.let(LocalDate::parse) }.getOrNull()
}
