package io.github.monthbirdapp.monthbird.ics

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Resolving a wall-clock reading to an instant. Mirrors the rules in
 * device-calendar-core chapter 02: a local time may map to one instant,
 * two instants (autumn overlap) or none (spring gap).
 */
sealed interface LocalResolve {
    data class Single(val instant: Instant) : LocalResolve
    data class Ambiguous(val first: Instant, val last: Instant) : LocalResolve
    data object Gap : LocalResolve
}

enum class DstPolicy {
    SKIP,
    SHIFT_FORWARD,
    FIRST_OCCURRENCE,
    LAST_OCCURRENCE,
}

object TimeResolver {

    /** One policy governs every conversion; the default matches the spec. */
    val DEFAULT_POLICY: DstPolicy = DstPolicy.SHIFT_FORWARD

    fun resolve(zone: ZoneId, local: LocalDateTime): LocalResolve {
        val rules = zone.rules
        val offsets = rules.getValidOffsets(local)
        return when {
            offsets.size == 1 -> LocalResolve.Single(local.toInstant(offsets[0]))
            offsets.size > 1 -> {
                // Chronological order: the earlier instant carries the larger offset.
                val sorted = offsets.sortedByDescending { it.totalSeconds }
                LocalResolve.Ambiguous(local.toInstant(sorted.first()), local.toInstant(sorted.last()))
            }
            else -> LocalResolve.Gap // spring gap: the wall-clock reading does not exist
        }
    }

    fun toInstant(
        zone: ZoneId,
        local: LocalDateTime,
        policy: DstPolicy = DEFAULT_POLICY,
    ): Instant? = when (val r = resolve(zone, local)) {
        is LocalResolve.Single -> r.instant
        is LocalResolve.Ambiguous -> when (policy) {
            DstPolicy.LAST_OCCURRENCE -> r.last
            else -> r.first
        }
        LocalResolve.Gap -> when (policy) {
            DstPolicy.SKIP -> null
            else -> {
                // SHIFT_FORWARD (and the gap cases of FIRST/LAST): keep the occurrence
                // by jumping over the hole in local time.
                val transition = zone.rules.getTransition(local) ?: return null
                val after = transition.offsetAfter
                val gapSeconds = (after.totalSeconds - transition.offsetBefore.totalSeconds).toLong()
                local.plusSeconds(gapSeconds).toInstant(after)
            }
        }
    }
}

/** Minimal RFC 5545 DURATION: PnW / PnD / PnDTnHnMnS. Months and years are not supported. */
fun parseIcsDuration(raw: String): Duration? {
    val s = raw.trim().uppercase()
    if (!s.startsWith("P")) return null
    var i = 1
    var weeks = 0L
    var days = 0L
    var hours = 0L
    var minutes = 0L
    var seconds = 0L
    var inTime = false
    var number = StringBuilder()
    fun flushNumber(unit: Char): Boolean {
        if (number.isEmpty()) return false
        val v = number.toString().toLongOrNull() ?: return false
        number = StringBuilder()
        when (unit) {
            'W' -> weeks = v
            'D' -> days = v
            'H' -> hours = v
            'M' -> if (inTime) minutes = v else return false // month designator is unsupported
            'S' -> seconds = v
            else -> return false
        }
        return true
    }
    while (i < s.length) {
        val c = s[i]
        if (c == 'T') {
            inTime = true
        } else if (c.isDigit()) {
            number.append(c)
        } else {
            if (!flushNumber(c)) return null
        }
        i++
    }
    if (number.isNotEmpty()) return null
    return Duration.ofDays(weeks * 7 + days).plusHours(hours).plusMinutes(minutes).plusSeconds(seconds)
}
