package com.monthbird.app.hub.lan

import com.google.protobuf.util.JsonFormat
import com.monthbird.app.ics.Occurrence
import dcc.v0.HubApi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The encoding contract for occurrence pages.
 *
 * The point of these tests is that there is exactly one schema: the same
 * `OccurrencePage` message is written as protobuf or printed as JSON, so a
 * field cannot exist in one encoding and not the other. Everything else here
 * guards the two ways that guarantee can quietly break — a hand-rolled JSON
 * path reappearing, and a timestamp losing precision.
 */
class OccurrencePageCodecTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val from = LocalDate.of(2026, 12, 1)
    private val to = LocalDate.of(2026, 12, 31)

    private fun sample(): List<Occurrence> = listOf(
        Occurrence(
            uid = "timed@example.com",
            title = "Piano lesson",
            day = LocalDate.of(2026, 12, 3),
            allDay = false,
            startInstant = Instant.parse("2026-12-03T09:00:00Z"),
            endInstant = Instant.parse("2026-12-03T10:00:00Z"),
            zone = zone,
            description = "Bring the book",
            location = "Room 2",
            feedIndex = 2,
        ),
        Occurrence(
            uid = "birthday",
            title = "Grandma's birthday",
            day = LocalDate.of(2026, 12, 8),
            allDay = true,
            startInstant = null,
            endInstant = null,
            zone = null,
            feedIndex = 0,
            localId = "evt-1",
            localKind = "birthday",
        ),
    )

    @Test
    fun protobufRoundTripsEveryField() {
        val built = OccurrencePageCodec.build(42, 7, zone, from, to, sample())
        val decoded = HubApi.OccurrencePage.parseFrom(built.toByteArray())

        assertEquals(42, decoded.revision)
        assertEquals(7, decoded.algo)
        assertEquals("Asia/Shanghai", decoded.zone)
        assertEquals(LocalDate.of(2026, 12, 1), LocalDate.of(
            decoded.from.year, decoded.from.month, decoded.from.day,
        ))

        val timed = decoded.getOccurrences(0)
        assertEquals("Piano lesson", timed.title)
        assertEquals(
            Instant.parse("2026-12-03T09:00:00Z"),
            Instant.ofEpochSecond(timed.start.seconds, timed.start.nanos.toLong()),
        )
        assertEquals(2, timed.feed)
        assertEquals("Room 2", timed.location)

        // An all-day occurrence must not gain a fake instant in transit.
        val allDay = decoded.getOccurrences(1)
        assertTrue(allDay.allDay)
        assertFalse(allDay.hasStart(), "all-day occurrences carry no instant")
        assertEquals("evt-1", allDay.localId)
        assertEquals("birthday", allDay.localKind)
        assertTrue(allDay.zone.isEmpty())
    }

    @Test
    fun jsonIsTheSchemaProjectionNotAHandWrittenShape() {
        val page = OccurrencePageCodec.build(42, 7, zone, from, to, sample())
        val text = OccurrencePageCodec.json(page)

        // Every name and shape comes from the schema, including protobuf's
        // standard JSON quirks: int64 is a string (no precision loss in a JS
        // client) and CalendarDate is an object rather than "2026-12-03".
        val parsed = org.json.JSONObject(text)
        assertEquals("42", parsed.getString("revision"))
        assertEquals(7, parsed.getInt("algo"))
        val timed = parsed.getJSONArray("occurrences").getJSONObject(0)
        assertEquals(2, timed.getInt("feed"))
        assertEquals("Asia/Shanghai", timed.getString("zone"))
        assertEquals(2026, timed.getJSONObject("day").getInt("year"))
        // proto3 omits false, so a timed occurrence simply has no allDay key.
        assertFalse(timed.has("all_day"))
        val allDay = parsed.getJSONArray("occurrences").getJSONObject(1)
        assertTrue(allDay.getBoolean("all_day"))
        assertEquals("birthday", allDay.getString("local_kind"))

        // The real guarantee: our descriptor-driven printer and the official
        // JsonFormat must produce the same document. Parsing both back through
        // the schema and comparing messages is order-independent.
        val ours = HubApi.OccurrencePage.newBuilder()
            .also { JsonFormat.parser().merge(text, it) }
            .build()
        val official = HubApi.OccurrencePage.newBuilder()
            .also { JsonFormat.parser().merge(JsonFormat.printer().print(page), it) }
            .build()
        assertEquals(official, ours)
        assertEquals(page, ours)
    }

    @Test
    fun protobufIsSmallerThanJsonOnTheWire() {
        val page = OccurrencePageCodec.build(42, 7, zone, from, to, sample())
        val binary = page.toByteArray().size
        val json = OccurrencePageCodec.json(page).toByteArray().size
        assertTrue(
            binary < json,
            "protobuf ($binary B) should be smaller than JSON ($json B) — that is the reason it is the default",
        )
    }

    @Test
    fun subSecondTimestampsSurviveTheJsonProjection() {
        // A calendar alarm at .250 is real; a printer that truncates to whole
        // seconds would move it, and the official JsonFormat keeps the fraction.
        val page = OccurrencePageCodec.build(
            revision = 1,
            algo = 1,
            zone = ZoneId.of("UTC"),
            from = from,
            to = to,
            occurrences = listOf(
                Occurrence(
                    uid = "precise",
                    title = "Alarm",
                    day = LocalDate.of(2026, 12, 3),
                    allDay = false,
                    startInstant = Instant.parse("2026-12-03T09:00:00.250Z"),
                    endInstant = Instant.parse("2026-12-03T09:00:00.750Z"),
                    zone = ZoneId.of("UTC"),
                )
            ),
        )
        val ours = ProtoJson.print(page)
        assertTrue(ours.contains("09:00:00.25Z"), ours)
        assertTrue(ours.contains("09:00:00.75Z"), ours)

        val official = HubApi.OccurrencePage.newBuilder()
            .also { JsonFormat.parser().merge(JsonFormat.printer().print(page), it) }
            .build()
        val mine = HubApi.OccurrencePage.newBuilder()
            .also { JsonFormat.parser().merge(ours, it) }
            .build()
        assertEquals(official, mine)
    }

    @Test
    fun onlyAnExplicitAcceptGetsProtobuf() {
        // curl and browsers send a wildcard or JSON; they get JSON and stay usable.
        assertFalse(OccurrencePageCodec.wantsProtobuf(""))
        assertFalse(OccurrencePageCodec.wantsProtobuf("application/json"))
        assertFalse(OccurrencePageCodec.wantsProtobuf("text/html,application/xhtml+xml,*/*;q=0.8"))

        assertTrue(OccurrencePageCodec.wantsProtobuf("application/x-protobuf"))
        assertTrue(OccurrencePageCodec.wantsProtobuf("application/x-protobuf, application/json"))
    }

    @Test
    fun encodeChoosesTheContentTypeItReturned() {
        val pb = OccurrencePageCodec.encode(42, 7, zone, from, to, sample(), protobuf = true)
        assertEquals(LanResponse.PROTOBUF, pb.contentType)
        assertTrue(pb.body.isNotEmpty())

        val json = OccurrencePageCodec.encode(42, 7, zone, from, to, sample(), protobuf = false)
        assertEquals(LanResponse.JSON, json.contentType)
        assertEquals('{', json.body.first().toInt().toChar())
    }
}
