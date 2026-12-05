package com.monthbird.app.hub.lan

import com.monthbird.app.ics.Occurrence
import dcc.v0.DeviceCalendarCore
import dcc.v0.HubApi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Renders an occurrence page in whichever encoding the caller asked for.
 *
 * The schema is the contract: [HubApi.OccurrencePage] is built once and then
 * either written as binary protobuf or projected to JSON by the standard
 * protobuf JSON mapping. The JSON is never hand-written, so the two encodings
 * cannot drift — there is one set of field names, and a schema change moves
 * both at once.
 *
 * Protobuf is the default because a page is the largest thing on the wire and
 * gzip(proto) is 1.4–1.8x smaller than gzip(JSON): protobuf drops the keys and
 * ISO strings before the compressor ever sees them.
 */
object OccurrencePageCodec {

    /**
     * True when the caller's `Accept` says it can parse protobuf.
     *
     * Deliberately not "prefer pb unless told otherwise": a wildcard accept
     * header does not claim protobuf support, and a curl session or a browser
     * reading the page is worth more than the bytes it would save. The app's
     * controller always sends the explicit type, so all product traffic is
     * protobuf; anything that does not ask keeps getting JSON and cannot break.
     */
    fun wantsProtobuf(accept: String): Boolean = accept.lowercase().contains("protobuf")

    fun encode(
        revision: Long,
        algo: Int,
        zone: ZoneId,
        from: LocalDate,
        to: LocalDate,
        occurrences: List<Occurrence>,
        protobuf: Boolean,
    ): LanResponse {
        val page = build(revision, algo, zone, from, to, occurrences)
        return if (protobuf) {
            LanResponse(LanResponse.OK, page.toByteArray(), LanResponse.PROTOBUF)
        } else {
            // The String constructor already defaults contentType to JSON.
            LanResponse(LanResponse.OK, json(page))
        }
    }

    fun build(
        revision: Long,
        algo: Int,
        zone: ZoneId,
        from: LocalDate,
        to: LocalDate,
        occurrences: List<Occurrence>,
    ): HubApi.OccurrencePage {
        val builder = HubApi.OccurrencePage.newBuilder()
            .setRevision(revision)
            .setAlgo(algo)
            .setZone(zone.id)
            .setFrom(date(from))
            .setTo(date(to))
        occurrences.forEach { builder.addOccurrences(occurrence(it)) }
        return builder.build()
    }

    /**
     * The JSON projection, generated from the schema's own descriptor.
     *
     * [ProtoJson] walks the message descriptor rather than a hand-written
     * shape, so the JSON cannot drift from the protobuf: one schema, two
     * renderings. It replaces the official JsonFormat, which would add Gson and
     * Guava — ~190 KB of APK — for a debugging convenience.
     */
    fun json(page: HubApi.OccurrencePage): String = ProtoJson.print(page)

    private fun occurrence(o: Occurrence): HubApi.Occurrence {
        val builder = HubApi.Occurrence.newBuilder()
            .setUid(o.uid)
            .setTitle(o.title)
            .setDay(date(o.day))
            .setAllDay(o.allDay)
            .setFeed(o.feedIndex)
            .setDescription(o.description)
            .setLocation(o.location)
        // Timestamps are only meaningful for timed events; an all-day
        // occurrence has a date and nothing else.
        o.startInstant?.let { builder.setStart(instant(it)) }
        o.endInstant?.let { builder.setEnd(instant(it)) }
        o.zone?.let { builder.setZone(it.id) }
        o.localId?.let { builder.setLocalId(it) }
        o.localKind?.let { builder.setLocalKind(it) }
        // A task carries two extra facts; -1 is the wire's "not a task", so a
        // plain event never reads as a finished 0-of-0 checklist.
        builder.setTaskDoneCount(o.taskDoneCount)
        builder.setTaskTotal(o.taskTotal)
        if (o.taskAssigneeName.isNotEmpty()) builder.setTaskAssigneeName(o.taskAssigneeName)
        o.taskRemindMinute?.let { builder.setTaskRemindMinute(it) }
        return builder.build()
    }

    private fun date(d: LocalDate): DeviceCalendarCore.CalendarDate =
        DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(d.year)
            .setMonth(d.monthValue)
            .setDay(d.dayOfMonth)
            .build()

    private fun instant(i: Instant): com.google.protobuf.Timestamp =
        com.google.protobuf.Timestamp.newBuilder()
            .setSeconds(i.epochSecond)
            .setNanos(i.nano)
            .build()
}
