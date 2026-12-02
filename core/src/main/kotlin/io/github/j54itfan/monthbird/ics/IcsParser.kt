package io.github.monthbirdapp.monthbird.ics

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * A parsed iCalendar date-time. All-day events carry a zone-less [LocalDate]
 * (iCalendar DATE semantics); timed events carry an instant plus the zone
 * identity their wall-clock time belongs to. Floating times (no TZID, no Z)
 * keep the local reading and are resolved in the display zone later.
 */
sealed interface DtValue {
    data class AllDay(val date: LocalDate) : DtValue
    data class Utc(val instant: Instant) : DtValue
    data class Zoned(val instant: Instant, val zone: ZoneId) : DtValue
    data class Floating(val local: LocalDateTime) : DtValue
}

enum class Weekday { MO, TU, WE, TH, FR, SA, SU;

    companion object {
        fun fromJava(dayOfWeek: java.time.DayOfWeek): Weekday =
            entries[dayOfWeek.value - 1]
    }
}

enum class RruleFreq { DAILY, WEEKLY, MONTHLY, YEARLY, UNSUPPORTED }

data class Rrule(
    val freq: RruleFreq,
    val interval: Int,
    val count: Int?,
    val untilDate: LocalDate?,
    val untilInstant: Instant?,
    val byDay: List<Weekday>,
)

data class IcsEvent(
    val uid: String,
    val summary: String,
    val start: DtValue,
    /** Exclusive end, only when DTEND was present. */
    val end: DtValue?,
    /** Only when DURATION was present instead of DTEND. */
    val duration: Duration?,
    val rrule: Rrule?,
    val exDates: List<DtValue>,
    val isOverride: Boolean,
    val description: String = "",
    val location: String = "",
    /** Lead times in minutes from each supported VALARM (multiple reminders per event). */
    val reminderMinutes: List<Int> = emptyList(),
)

class IcsParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

object IcsParser {

    /** Unfolds RFC 5545 line folding, then parses VEVENTs. Malformed events are skipped, not fatal. */
    fun parse(text: String): List<IcsEvent> {
        val lines = unfold(text)
        val events = mutableListOf<IcsEvent>()
        var inEvent = false
        var current = mutableMapOf<String, MutableList<Prop>>()
        val props = mutableListOf<Prop>()
        for (line in lines) {
            val upper = line.uppercase()
            when {
                upper == "BEGIN:VEVENT" -> {
                    inEvent = true
                    props.clear()
                }
                upper == "END:VEVENT" -> {
                    if (inEvent) {
                        parseEvent(props)?.let { events.add(it) }
                    }
                    inEvent = false
                }
                inEvent -> propertyOf(line)?.let { props.add(it) }
            }
        }
        return events
    }

    data class Prop(val name: String, val params: Map<String, String>, val value: String)

    /** Splits NAME;PARAM=V:value, respecting quoted param values containing ':'. */
    fun propertyOf(line: String): Prop? {
        val colon = findValueColon(line) ?: return null
        val head = line.substring(0, colon)
        val value = line.substring(colon + 1)
        val parts = head.split(';')
        val name = parts[0].uppercase()
        val params = mutableMapOf<String, String>()
        for (p in parts.drop(1)) {
            val eq = p.indexOf('=')
            if (eq > 0) params[p.substring(0, eq).uppercase()] = p.substring(eq + 1).trim('"')
        }
        return Prop(name, params, value)
    }

    private fun findValueColon(line: String): Int? {
        var inQuotes = false
        for (i in line.indices) {
            when (line[i]) {
                '"' -> inQuotes = !inQuotes
                ':' -> if (!inQuotes) return i
            }
        }
        return null
    }

    private fun unfold(text: String): List<String> {
        val raw = text.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        val out = mutableListOf<String>()
        for (line in raw) {
            if (line.isEmpty()) continue
            if ((line.startsWith(" ") || line.startsWith("\t")) && out.isNotEmpty()) {
                out[out.size - 1] += line.substring(1)
            } else {
                out.add(line)
            }
        }
        return out
    }

    private fun parseEvent(props: List<Prop>): IcsEvent? {
        val byName = props.groupBy { it.name }
        if (byName["DTSTART"] == null) return null
        if (byName["STATUS"]?.firstOrNull()?.value?.uppercase() == "CANCELLED") return null

        val start = byName["DTSTART"]?.firstOrNull()?.let { parseDt(it) } ?: return null
        val end = byName["DTEND"]?.firstOrNull()?.let { parseDt(it) }
        val duration = byName["DURATION"]?.firstOrNull()?.let { parseIcsDuration(it.value) }
        val isOverride = byName.containsKey("RECURRENCE-ID")
        val rruleRaw = byName["RRULE"]?.firstOrNull()?.value
        val exDates = byName["EXDATE"]?.flatMap { it.value.split(',') }
            ?.mapNotNull { v -> v.trim().takeIf { it.isNotEmpty() } }
            ?.mapNotNull { v -> parseDt(Prop("EXDATE", emptyMap(), v)) }
            ?: emptyList()

        return IcsEvent(
            uid = byName["UID"]?.firstOrNull()?.value ?: "",
            summary = unescape(byName["SUMMARY"]?.firstOrNull()?.value ?: ""),
            start = start,
            end = end,
            duration = duration,
            rrule = rruleRaw?.let { parseRrule(it) },
            exDates = exDates,
            isOverride = isOverride,
            description = unescape(byName["DESCRIPTION"]?.firstOrNull()?.value ?: ""),
            location = unescape(byName["LOCATION"]?.firstOrNull()?.value ?: ""),
            reminderMinutes = byName["TRIGGER"]
                ?.mapNotNull { parseReminderTrigger(it.value) }
                ?.distinct()
                ?: emptyList(),
        )
    }

    /**
     * VALARM TRIGGER as minutes before the event. v1 supports only negative
     * durations (-PT15M, -PT1H30M, -P1D); absolute DATE-TIME triggers and
     * after-the-fact triggers return null (no reminder for that VALARM).
     */
    fun parseReminderTrigger(raw: String): Int? {
        val v = raw.trim().uppercase()
        if (!v.startsWith("-P")) return null
        var total = 0L
        var number = 0L
        var sawNumber = false
        var inTime = false
        for (c in v.substring(2)) {
            when (c) {
                'P' -> return null
                'T' -> inTime = true
                in '0'..'9' -> { number = number * 10 + (c - '0'); sawNumber = true }
                'W' -> { total += number * 7 * 24 * 60; number = 0; sawNumber = false }
                'D' -> { total += number * 24 * 60; number = 0; sawNumber = false }
                'H' -> { if (!inTime) return null; total += number * 60; number = 0; sawNumber = false }
                'M' -> {
                    // Bare "M" before T is a month in the date part — unsupported.
                    if (!inTime) return null
                    total += number; number = 0; sawNumber = false
                }
                'S' -> return null // sub-minute precision: not schedulable at minute granularity
                else -> return null
            }
        }
        if (sawNumber) return null // trailing number without a unit suffix
        val minutes = total
        return if (minutes in 1..60L * 24 * 7) minutes.toInt() else null
    }

    fun parseRrule(raw: String): Rrule {
        var freq = RruleFreq.UNSUPPORTED
        var interval = 1
        var count: Int? = null
        var untilDate: LocalDate? = null
        var untilInstant: Instant? = null
        var byDay: List<Weekday> = emptyList()
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).uppercase()
            val value = part.substring(eq + 1).uppercase()
            when (key) {
                "FREQ" -> freq = runCatching { RruleFreq.valueOf(value) }.getOrDefault(RruleFreq.UNSUPPORTED)
                "INTERVAL" -> interval = value.toIntOrNull()?.coerceAtLeast(1) ?: 1
                "COUNT" -> count = value.toIntOrNull()?.takeIf { it > 0 }
                "UNTIL" -> {
                    if (value.length == 8) {
                        untilDate = LocalDate.of(
                            value.substring(0, 4).toInt(),
                            value.substring(4, 6).toInt(),
                            value.substring(6, 8).toInt(),
                        )
                    } else {
                        runCatching { untilInstant = Instant.parse(value.withZSuffix()) }
                    }
                }
                "BYDAY" -> {
                    // v1: plain weekdays only. Prefixed ordinals (2TU, -1FR) mark the
                    // whole rule unsupported so the event degrades to a single occurrence.
                    val tokens = value.split(',')
                    val exact = tokens.mapNotNull { token ->
                        Weekday.entries.firstOrNull { token == it.name }
                    }
                    byDay = if (exact.size == tokens.size) exact else {
                        freq = RruleFreq.UNSUPPORTED
                        emptyList()
                    }
                }
            }
        }
        return Rrule(freq, interval, count, untilDate, untilInstant, byDay)
    }

    private fun String.withZSuffix(): String = if (endsWith("Z")) this else "${this}Z"

    fun parseDt(prop: Prop): DtValue? {
        val v = prop.value.trim()
        if (prop.params["VALUE"] == "DATE" || v.length == 8) {
            return parseDate(v)?.let { DtValue.AllDay(it) }
        }
        return when {
            v.endsWith("Z") -> runCatching { DtValue.Utc(Instant.parse(v)) }.getOrNull()
                ?: parseBasicInstant(v)?.let { DtValue.Utc(it) }
            prop.params.containsKey("TZID") -> {
                val zone = runCatching { ZoneId.of(prop.params["TZID"]!!) }.getOrNull()
                val ldt = runCatching { LocalDateTime.parse(v) }.getOrNull()
                    ?: parseBasicLocal(v)
                if (zone != null && ldt != null) {
                    // Resolution uses the default policy; event expansion resolves again
                    // against occurrence-local readings.
                    DtValue.Zoned(TimeResolver.toInstant(zone, ldt) ?: Instant.EPOCH, zone)
                } else null
            }
            else -> runCatching { DtValue.Floating(LocalDateTime.parse(v)) }.getOrNull()
                ?: parseBasicLocal(v)?.let { DtValue.Floating(it) }
        }
    }

    /** iCalendar basic format: 20260615T090000 (seconds optional). */
    private fun parseBasicLocal(v: String): LocalDateTime? = runCatching {
        if (v.length !in 13..15) return@runCatching null
        val date = parseDate(v.take(8)) ?: return@runCatching null
        if (v[8] != 'T') return@runCatching null
        val hour = v.substring(9, 11).toInt()
        val minute = v.substring(11, 13).toInt()
        val second = if (v.length == 15) v.substring(13, 15).toInt() else 0
        if (hour > 23 || minute > 59 || second > 59) return@runCatching null
        date.atTime(hour, minute, second)
    }.getOrNull()

    private fun parseBasicInstant(v: String): Instant? =
        parseBasicLocal(v.removeSuffix("Z"))?.toInstant(java.time.ZoneOffset.UTC)

    private fun parseDate(v: String): LocalDate? = runCatching {
        LocalDate.of(
            v.substring(0, 4).toInt(),
            v.substring(4, 6).toInt(),
            v.substring(6, 8).toInt(),
        )
    }.getOrNull()

    private fun unescape(s: String): String = s
        .replace("\\n", "\n")
        .replace("\\N", "\n")
        .replace("\\,", ",")
        .replace("\\;", ";")
        .replace("\\\\", "\\")
}
