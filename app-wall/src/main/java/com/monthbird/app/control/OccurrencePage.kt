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
        fun parse(text: String): OccurrencePage? = runCatching {
            val o = JSONObject(text)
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
            OccurrencePage(
                revision = o.optLong("revision"),
                algo = o.optInt("algo", 0),
                zone = o.optString("zone"),
                from = LocalDate.parse(o.getString("from")),
                to = LocalDate.parse(o.getString("to")),
                occurrences = occurrences,
            )
        }.getOrNull()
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
