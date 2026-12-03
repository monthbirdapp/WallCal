package com.monthbird.app.control

import com.monthbird.app.ics.Occurrence
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A pre-expanded page served by `/occurrences`. Expansion is a pure function
 * of (events, zone, window, algorithm version), so a page is cacheable by
 * revision without re-deriving it on the controller. The page may come from
 * the wall or from a paired peer that serves the same contract.
 */
data class OccurrencePage(
    val revision: Long,
    val algo: Int,
    val zone: String,
    val from: LocalDate,
    val to: LocalDate,
    val occurrences: List<Occurrence>,
) {
    companion object {
        /**
         * Media type that asks the hub for a protobuf page. The controller sends
         * this on every page request; without it the hub answers JSON, which is
         * what curl and older builds get.
         */
        const val PROTOBUF = "application/x-protobuf"

        /**
         * Decodes a page from the wire.
         *
         * Protobuf when the body starts like a protobuf message, JSON otherwise.
         * The fallback is compatibility, not redundancy: a hub built before
         * protobuf existed still answers the old snake_case JSON, and a
         * controller must not fail to draw a month because the peer is older.
         * It reads that legacy shape specifically — a *current* hub's JSON is
         * the schema projection, which the tests pin, not this parser.
         */
        fun parse(bytes: ByteArray): OccurrencePage? = runCatching {
            if (looksLikeProtobuf(bytes)) parseProtobuf(bytes) else parseLegacyJson(bytes)
        }.getOrNull()

        fun parse(text: String): OccurrencePage? =
            runCatching { parseLegacyJson(text.toByteArray(Charsets.UTF_8)) }.getOrNull()

        /**
         * A protobuf message starts with a field header byte; a JSON document
         * starts with an opening brace or bracket. Whitespace is skipped because
         * a JSON body may be pretty-printed.
         */
        private fun looksLikeProtobuf(bytes: ByteArray): Boolean {
            val first = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } ?: return false
            return first != '{'.code.toByte() && first != '['.code.toByte()
        }

        private fun parseProtobuf(bytes: ByteArray): OccurrencePage {
            val page = dcc.v0.HubApi.OccurrencePage.parseFrom(bytes)
            return OccurrencePage(
                revision = page.revision,
                algo = page.algo,
                zone = page.zone,
                from = date(page.from),
                to = date(page.to),
                occurrences = page.occurrencesList.map { occurrence(it) },
            )
        }

        private fun occurrence(o: dcc.v0.HubApi.Occurrence): Occurrence = Occurrence(
            uid = o.uid,
            title = o.title,
            day = date(o.day),
            allDay = o.allDay,
            startInstant = o.takeIf { it.hasStart() }
                ?.let { Instant.ofEpochSecond(it.start.seconds, it.start.nanos.toLong()) },
            endInstant = o.takeIf { it.hasEnd() }
                ?.let { Instant.ofEpochSecond(it.end.seconds, it.end.nanos.toLong()) },
            zone = o.zone.takeIf { it.isNotBlank() }
                ?.let { runCatching { ZoneId.of(it) }.getOrNull() },
            description = o.description,
            location = o.location,
            feedIndex = o.feed,
            localId = o.localId.takeIf { it.isNotBlank() },
            localKind = o.localKind.takeIf { it.isNotBlank() },
        )

        private fun date(d: dcc.v0.DeviceCalendarCore.CalendarDate): LocalDate =
            LocalDate.of(d.year, d.month, d.day)

        /** Reads the pre-protobuf page shape. See [parse]. */
        private fun parseLegacyJson(bytes: ByteArray): OccurrencePage {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = o.getJSONArray("occurrences")
            val occurrences = ArrayList<Occurrence>(arr.length())
            for (i in 0 until arr.length()) {
                val j = arr.optJSONObject(i) ?: continue
                val day = LocalDate.parse(j.getString("day"))
                val zone = j.optString("zone").takeIf { it.isNotBlank() }?.let {
                    runCatching { ZoneId.of(it) }.getOrNull()
                }
                occurrences += Occurrence(
                    uid = j.optString("uid"),
                    title = j.optString("title"),
                    day = day,
                    allDay = j.optBoolean("all_day"),
                    startInstant = j.optString("start").takeIf { it.isNotBlank() }
                        ?.let { runCatching { Instant.parse(it) }.getOrNull() },
                    endInstant = j.optString("end").takeIf { it.isNotBlank() }
                        ?.let { runCatching { Instant.parse(it) }.getOrNull() },
                    zone = zone,
                    description = j.optString("desc"),
                    location = j.optString("loc"),
                    feedIndex = j.optInt("feed", 0),
                    localId = j.optString("local_id").takeIf { it.isNotBlank() },
                    localKind = j.optString("local_kind").takeIf { it.isNotBlank() },
                )
            }
            return OccurrencePage(
                revision = o.optLong("revision"),
                algo = o.optInt("algo", 0),
                zone = o.optString("zone"),
                from = LocalDate.parse(o.getString("from")),
                to = LocalDate.parse(o.getString("to")),
                occurrences = occurrences,
            )
        }
    }
}

/** Cache identity: any change to revision, zone or algorithm invalidates it. */
data class OccurrencePageKey(
    val wall: String,
    val revision: Long,
    val algo: Int,
    val zone: String,
    val from: LocalDate,
    val to: LocalDate,
)

/**
 * Small LRU of pre-expanded pages. Six pages covers current + neighbours for
 * two walls; like the wall-side cache it never grows with the data set.
 */
internal class OccurrencePageCache(private val maxPages: Int = 6) {
    private val pages = object : LinkedHashMap<OccurrencePageKey, List<Occurrence>>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<OccurrencePageKey, List<Occurrence>>,
        ): Boolean = size > maxPages
    }

    @Synchronized
    fun get(key: OccurrencePageKey): List<Occurrence>? = pages[key]

    /** Newest page for the same wall/zone/range, regardless of revision. */
    @Synchronized
    fun getAny(wall: String, zone: String, from: LocalDate, to: LocalDate): List<Occurrence>? =
        pages.entries
            .filter {
                it.key.wall == wall && it.key.zone == zone &&
                    it.key.from == from && it.key.to == to
            }
            .maxByOrNull { it.key.revision }
            ?.value

    @Synchronized
    fun put(key: OccurrencePageKey, occurrences: List<Occurrence>) {
        pages[key] = occurrences
    }

    @Synchronized
    fun clear() {
        pages.clear()
    }
}
