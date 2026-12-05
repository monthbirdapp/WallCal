package com.monthbird.app.control

import com.monthbird.app.ics.Occurrence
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
         * Protobuf only. There is one schema and one encoding for pages: a
         * second reader for an old JSON shape would be exactly the kind of
         * parallel definition this migration removed, and any hub new enough
         * to answer a page is new enough to answer it as protobuf.
         */
        fun parse(bytes: ByteArray): OccurrencePage? = runCatching {
            parseProtobuf(bytes)
        }.getOrNull()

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
            taskRemindMinute = o.takeIf { it.hasTaskRemindMinute() }?.taskRemindMinute,
            taskDoneCount = o.taskDoneCount,
            taskTotal = o.taskTotal,
            taskAssigneeName = o.taskAssigneeName,
        )

        private fun date(d: dcc.v0.DeviceCalendarCore.CalendarDate): LocalDate =
            LocalDate.of(d.year, d.month, d.day)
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
