package com.monthbird.app.hub.model

import com.monthbird.app.ics.Occurrence
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

/**
 * What a locally-created entry represents; birthdays/anniversaries repeat
 * yearly. COUNTDOWN is NAVBAR_CONTENT §15.2 (v1.9): a user-created target
 * date that lives IN the important-days collection (same data domain, one
 * extra kind — not a new table) but recurs never; after its date it is
 * archived (kept in the store, excluded from countdown results and from the
 * important-day dot).
 */
enum class LocalEventKind { EVENT, BIRTHDAY, ANNIVERSARY, COUNTDOWN;

    companion object {
        fun from(raw: String?): LocalEventKind =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: EVENT
    }
}

/**
 * An event created in the app rather than imported from ICS. Stored as JSON in
 * SettingsStore so the LAN protocol and the local UI share one write path.
 *
 * Times are wall-clock minutes from midnight in the display zone: an all-day
 * event has no time; birthdays/anniversaries are always all-day and yearly.
 */
data class LocalEvent(
    val id: String,
    val title: String,
    val kind: LocalEventKind,
    val date: LocalDate,
    val allDay: Boolean,
    /** Minutes since midnight, 0..1439; only used when [allDay] is false. */
    val startMinute: Int = 0,
    val durationMinutes: Int = 60,
    val yearly: Boolean = false,
    val colorIndex: Int = 0,
    val note: String = "",
    /** Calendar node this event belongs to; legacy events live on the family root. */
    val calendarId: String = CalendarNode.ROOT_ID,
    /** Controller that created it; null for wall-created events. */
    val actorFp: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("kind", kind.name.lowercase())
        .put("date", date.toString())
        .put("all_day", allDay)
        .put("start_minute", startMinute)
        .put("duration_minutes", durationMinutes)
        .put("yearly", yearly)
        .put("color_index", colorIndex)
        .put("note", note)
        .put("calendar_id", calendarId)
        .put("actor_fp", actorFp ?: "")
        .put("created_at", createdAt)

    companion object {
        const val MAX_TITLE = 100

        fun fromJson(o: JSONObject): LocalEvent? = runCatching {
            val title = o.optString("title").trim().take(MAX_TITLE)
            if (title.isEmpty()) return null
            val date = LocalDate.parse(o.getString("date"))
            val kind = LocalEventKind.from(o.optString("kind"))
            val allDay = o.optBoolean("all_day", kind != LocalEventKind.EVENT)
            LocalEvent(
                id = o.optString("id").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                title = title,
                kind = kind,
                date = date,
                allDay = allDay,
                startMinute = o.optInt("start_minute", 0).coerceIn(0, 1439),
                durationMinutes = o.optInt("duration_minutes", 60).coerceIn(5, 24 * 60),
                yearly = o.optBoolean("yearly", kind != LocalEventKind.EVENT),
                colorIndex = o.optInt("color_index", 0).coerceAtLeast(0),
                note = o.optString("note").take(500),
                calendarId = o.optString("calendar_id").takeIf { it.isNotBlank() }
                    ?: CalendarNode.ROOT_ID,
                actorFp = o.optString("actor_fp").takeIf { it.isNotBlank() },
                createdAt = o.optLong("created_at", System.currentTimeMillis()),
            )
        }.getOrNull()

        fun listToJson(events: List<LocalEvent>): String =
            JSONArray().apply { events.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<LocalEvent> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let(::fromJson)
                }
            }.getOrDefault(emptyList())
        }
    }
}

/** Builds display occurrences and countdowns from the local store. */
object LocalEvents {

    private const val LOCAL_COLOR_BASE = 100

    /**
     * Expands local events into the same [Occurrence] shape the ICS path
     * produces, so the grid, agenda and detail sheet need no special case.
     * Yearly entries are projected onto the years the window touches.
     */
    fun occurrencesFor(
        events: List<LocalEvent>,
        anchor: YearMonth,
        displayZone: ZoneId,
    ): List<Occurrence> = occurrencesBetween(
        events,
        anchor.atDay(1).minusDays(10),
        anchor.plusMonths(1).atDay(1).plusDays(10),
        displayZone,
    )

    /** Range form used by `/occurrences`; one pass over the local store. */
    fun occurrencesBetween(
        events: List<LocalEvent>,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
    ): List<Occurrence> {
        val out = mutableListOf<Occurrence>()
        for (event in events) {
            if (event.yearly) {
                for (year in windowStart.year..windowEndExclusive.year) {
                    val day = MonthDay.from(event.date).atYear(year)
                    if (day >= windowStart && day < windowEndExclusive) {
                        out += event.toOccurrence(day, displayZone)
                    }
                }
            } else if (event.date >= windowStart && event.date < windowEndExclusive) {
                out += event.toOccurrence(event.date, displayZone)
            }
        }
        return out
    }

    /**
     * The next birthday/anniversary within the next 365 days (today counts as
     * 0). One-off events are ignored: they are already visible in the grid.
     */
    fun nextCountdown(
        events: List<LocalEvent>,
        today: LocalDate,
        /**
         * NAVBAR_CONTENT §14.8 (v1.8): events already shown by a nextup
         * control are skipped — the strong strip yields to the control.
         */
        excludeIds: Set<String> = emptySet(),
        /** §15.5 (v1.9): the control's bound entry; null/empty = nearest. */
        onlyId: String? = null,
    ): Countdown? {
        /**
         * The anniversary on or after [from], in the previous cycle.
         *
         * Asking the same helper "on or after the day before the next one" is
         * what makes this correct for 29 February: a bare `minusYears(1)` on
         * 28 February 2027 would try to build 29 February 2026 and throw.
         */
        fun previousAnniversary(date: LocalDate, next: LocalDate): LocalDate =
            com.monthbird.app.calendar.DayDistance.nextAnniversary(date, next.minusDays(1))

        val candidates = yearlyCandidates(events, today, excludeIds, onlyId).mapNotNull { event ->
            val next = com.monthbird.app.calendar.DayDistance.nextAnniversary(event.date, today)
            val ahead = com.monthbird.app.calendar.DayDistance.between(today, next)
            val previous = previousAnniversary(event.date, next)
            val behind = -com.monthbird.app.calendar.DayDistance.between(today, previous)

            // Prefer the nearer side. The days right after a birthday read as
            // "3 days ago"; everything else reads as the countdown. The past
            // reading is capped at a month because "340 days ago" is not a
            // countdown, it is a bug in the arithmetic.
            if (behind in 1..30 && behind < ahead) {
                Countdown(event.id, event.title, previous, behind.toInt(), event.kind, past = true)
            } else if (ahead in 0..366) {
                Countdown(event.id, event.title, next, ahead.toInt(), event.kind)
            } else {
                null
            }
        }
        return candidates.minByOrNull { it.days }
    }

    /**
     * §15.1 (v1.9): the next ONE-OFF countdown, for the nextup source
     * `countdown`. Different from the yearly reading by design: a target
     * date has no "N days ago" phase — once the date passes the entry is
     * ARCHIVED (§15.2) and simply stops being a candidate.
     */
    fun nextCountdownOnce(
        events: List<LocalEvent>,
        today: LocalDate,
        excludeIds: Set<String> = emptySet(),
        onlyId: String? = null,
    ): Countdown? =
        events
            .filter {
                it.kind == LocalEventKind.COUNTDOWN &&
                    !it.yearly && // a countdown never repeats
                    it.id !in excludeIds &&
                    (onlyId == null || onlyId.isEmpty() || it.id == onlyId) &&
                    !it.date.isBefore(today) // past = archived
            }
            .mapNotNull { event ->
                val ahead = com.monthbird.app.calendar.DayDistance.between(today, event.date)
                if (ahead !in 0..366 * 5) null // far-future junk guard
                else Countdown(event.id, event.title, event.date, ahead.toInt(), event.kind)
            }
            .minByOrNull { it.days }

    /** All one-off countdowns not yet archived, nearest first (§15.5 panel). */
    fun countdownList(events: List<LocalEvent>, today: LocalDate): List<Countdown> =
        events.filter { it.kind == LocalEventKind.COUNTDOWN && !it.yearly }
            .mapNotNull { event ->
                if (event.date.isBefore(today)) null
                else Countdown(
                    event.id, event.title, event.date,
                    com.monthbird.app.calendar.DayDistance.between(today, event.date).toInt(),
                    event.kind,
                )
            }
            .sortedBy { it.days }

    private fun yearlyCandidates(
        events: List<LocalEvent>,
        today: LocalDate,
        excludeIds: Set<String>,
        onlyId: String? = null,
    ): List<LocalEvent> =
        events.filter { it.yearly && it.id !in excludeIds && (onlyId == null || onlyId.isEmpty() || it.id == onlyId) }

    data class Countdown(
        /** The LocalEvent id, for nextup dedupe (§14.8). */
        val id: String = "",
        val title: String,
        val date: LocalDate,
        /** Whole days from today; never negative — [past] carries the side. */
        val days: Int,
        val kind: LocalEventKind,
        /**
         * True when this anniversary has already passed and the reading is
         * "N days ago".
         *
         * A yearly birthday has a past reading worth showing: the week after a
         * birthday, "3 days ago" is more useful than jumping straight to next
         * year's "in 362 days". The nearest anniversary in either direction is
         * what a person means by "coming up".
         */
        val past: Boolean = false,
    )

    private fun LocalEvent.toOccurrence(day: LocalDate, zone: ZoneId): Occurrence {
        val start = if (allDay) null else
            day.atTime(LocalTime.of(startMinute / 60, startMinute % 60)).atZone(zone).toInstant()
        val end = start?.plusSeconds(durationMinutes * 60L)
        return Occurrence(
            uid = "local:$id",
            title = title,
            day = day,
            allDay = allDay,
            startInstant = start,
            endInstant = end,
            zone = if (allDay) null else zone,
            description = note,
            feedIndex = LOCAL_COLOR_BASE + colorIndex,
            localId = id,
            localKind = kind.name.lowercase(),
        )
    }
}
