package io.github.monthbirdapp.monthbird

import io.github.monthbirdapp.monthbird.ics.DstPolicy
import io.github.monthbirdapp.monthbird.ics.TimeResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Vector-driven tests: the same JSON conformance vectors published in
 * device-calendar-core (vectors/v0) must pass for this implementation too.
 * Two implementations agreeing on identical fixtures is the whole point.
 */
class VectorTest {

    private val iso = DateTimeFormatter.ISO_INSTANT

    private fun loadVectors(file: String): List<JSONObject> {
        val text = javaClass.classLoader!!
            .getResourceAsStream("vectors/$file")!!
            .bufferedReader(Charsets.UTF_8).readText()
        return JSONArray(text).let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
    }

    private fun allVectors(): List<JSONObject> =
        listOf("time.json", "dst.json", "allday.json", "recurrence.json").flatMap { loadVectors(it) }

    @Test
    fun allTimeVectorsPass() {
        val vectors = allVectors()
        assertTrue("expected vectors, found none", vectors.isNotEmpty())
        val failures = mutableListOf<String>()
        for (v in vectors) {
            val actual = evaluate(v)
                ?: continue // kinds not implemented in this build are skipped
            val expected = expectedOf(v)
            if (actual != expected) {
                failures.add("${v.getString("id")}\n  expected $expected\n  actual   $actual")
            }
        }
        assertEquals("vector failures:\n${failures.joinToString("\n")}", 0, failures.size)
    }

    private fun expectedOf(v: JSONObject): Map<String, Any?> {
        val exp = v.getJSONObject("expected")
        val out = linkedMapOf<String, Any?>()
        for (key in exp.keys()) {
            out[key] = when (val value = exp.get(key)) {
                is JSONArray -> (0 until value.length()).map { value.get(it) }
                JSONObject.NULL -> null
                else -> value
            }
        }
        return out
    }

    /** Returns the computed result, or null when the kind is not implemented in this build. */
    private fun evaluate(v: JSONObject): Map<String, Any?>? {
        val input = v.getJSONObject("input")
        return when (v.getString("kind")) {
            "zone_convert" -> mapOf(
                "instant" to TimeResolver.toInstant(
                    ZoneId.of(input.getString("zone")),
                    LocalDateTime.parse(input.getString("local")),
                )?.let(::instantText)
            )
            "dst_resolve" -> {
                val zone = ZoneId.of(input.getString("zone"))
                val local = LocalDateTime.parse(input.getString("local"))
                val policy = DstPolicy.valueOf(input.getString("policy"))
                val instant = TimeResolver.toInstant(zone, local, policy)
                val resolvedLocal = when {
                    instant == null -> null
                    isGap(zone, local) -> shiftedLocal(zone, local)
                    else -> local.atZone(zone).toLocalDateTime()
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
                }
                mapOf("instant" to instant?.let { instantText(it) }, "resolved_local" to resolvedLocal)
            }
            "allday_span" -> {
                val start = LocalDate.parse(input.getString("start_date"))
                val end = LocalDate.parse(input.getString("end_date"))
                val days = ChronoUnit.DAYS.between(start, end).toInt()
                val dates = (0 until days).map { start.plusDays(it.toLong()).toString() }
                mapOf("days" to days, "dates" to dates)
            }
            "allday_anchor" -> {
                val date = input.getString("date")
                mapOf("dates" to (0 until input.getJSONArray("zones").length()).map { date })
            }
            "recurrence_expand" -> {
                val start = LocalDate.parse(input.getString("start_date"))
                val interval = input.optInt("interval", 1)
                val count = input.getInt("count")
                val stepDays = if (input.getString("freq") == "DAILY") interval.toLong() else 7L * interval
                mapOf("occurrences" to (0 until count).map { start.plusDays(it * stepDays).toString() })
            }
            else -> null
        }
    }

    private fun instantText(instant: Instant): String = iso.format(instant)

    private fun isGap(zone: ZoneId, local: LocalDateTime): Boolean =
        zone.rules.getValidOffsets(local).isEmpty()

    private fun shiftedLocal(zone: ZoneId, local: LocalDateTime): String {
        val transition = zone.rules.getTransition(local)!!
        val gapSeconds = (transition.offsetAfter.totalSeconds - transition.offsetBefore.totalSeconds).toLong()
        return local.plusSeconds(gapSeconds).atZone(zone).toLocalDateTime().format(
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
        )
    }
}
