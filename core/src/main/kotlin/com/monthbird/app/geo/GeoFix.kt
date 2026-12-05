package com.monthbird.app.geo

/**
 * Where this wall is, as far as the network can tell.
 *
 * A frame is often shipped with a factory time zone (UTC, or the vendor's),
 * and its owner never opens the system settings — the wall is a calendar, not
 * a phone. Asking the network once is the only way "the clock is two hours
 * off" gets fixed without a support thread.
 *
 * This is deliberately **coarse**: IP geolocation is a city at best and a
 * country at worst, which is exactly right for a time zone and wrong for
 * anything else. The type is called Fix, not Position, to keep that honest.
 *
 * Parsing lives here, in `:core`, with no Android and no network: three
 * providers return three different shapes, and the shapes are the part that
 * breaks silently.
 */
data class GeoFix(
    val city: String,
    val latitude: Double,
    val longitude: Double,
    /** An IANA zone id, or blank when the provider did not report one. */
    val zoneId: String,
) {
    /** True when the fix can be used to place a clock and a weather lookup. */
    val isUsable: Boolean
        get() = zoneId.isNotBlank() ||
            (latitude != 0.0 || longitude != 0.0)

    companion object {

        /**
         * Parses any of the three keyless providers we fall back through.
         *
         * They disagree on almost everything — `lat` vs `latitude`, a string
         * zone vs `{"id": ...}`, success flags under three names — so the
         * parser looks for the fact rather than the schema. Being tolerant here
         * is not laziness: the alternative is three parsers and a fallback
         * chain that picks the wrong one after a provider renames a field.
         *
         * Returns null for a body that carries no usable fix at all, which is
         * the signal to try the next provider.
         */
        fun parse(body: String): GeoFix? {
            val root = runCatching { Json.parse(body) }.getOrNull() as? Map<*, *> ?: return null

            // Every provider has a failure shape; none of them is consistent.
            // A recorded failure must not be read as a fix at 0,0.
            val success = when {
                root["success"] is Boolean -> root["success"] as Boolean
                root["status"] != null -> (root["status"] as? String) == "success"
                root["error"] is Boolean -> !(root["error"] as Boolean)
                else -> true
            }
            if (!success) return null

            val lat = number(root["latitude"] ?: root["lat"])
            val lon = number(root["longitude"] ?: root["lon"])
            // 0,0 is in the Gulf of Guinea and is the classic "no fix" sentinel.
            // A provider that sends it alongside a zone is not locating us, it is
            // failing to; taking the zone from that answer is taking a guess.
            if (lat == 0.0 && lon == 0.0) return null
            val coords = if (lat != null && lon != null) lat to lon else null
            val usableCoords = coords?.takeIf {
                it.first in -90.0..90.0 && it.second in -180.0..180.0
            }

            val city = (root["city"] ?: root["region"] ?: root["country"])
                ?.let { it as? String }
                ?.trim()
                .orEmpty()

            val rawZone = root["timezone"]
            val zoneId = when (rawZone) {
                is String -> rawZone
                is Map<*, *> -> (rawZone["id"] ?: rawZone["name"]) as? String ?: ""
                else -> ""
            }.trim().takeIf { it.isNotEmpty() && isValidZone(it) }.orEmpty()

            // A zone alone is a usable fix: a provider that knows the clock but
            // not the coordinates still fixes the one thing the wall's owner
            // reported. A fix with neither is nothing.
            if (zoneId.isEmpty() && usableCoords == null) return null

            return GeoFix(
                city = city,
                latitude = usableCoords?.first ?: 0.0,
                longitude = usableCoords?.second ?: 0.0,
                zoneId = zoneId,
            )
        }

        private fun number(value: Any?): Double? = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }

        /**
         * Whether a provider's zone id is real.
         *
         * Providers do send ids that do not exist ("Asia/Calcutta" is an alias
         * and works; "America/Phoenix " with a space does not). Validating here
         * means the wall never stores a zone it cannot display.
         */
        fun isValidZone(id: String): Boolean =
            runCatching { java.time.ZoneId.of(id) }.isSuccess
    }
}

/**
 * The smallest JSON reader the parser needs.
 *
 * A full JSON library in `:core` would add a dependency to the module every
 * other module links against, for one call that reads five fields. This handles
 * exactly objects, arrays, strings, numbers, booleans and null — which is all
 * any of the three providers returns.
 */
internal object Json {

    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value()
        reader.skipSpace()
        return value
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun skipSpace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skipSpace()
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("bad literal at $i")
            i += word.length
            return result
        }

        private fun obj(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            i++ // {
            skipSpace()
            if (peek() == '}') { i++; return map }
            while (true) {
                skipSpace()
                val key = string()
                skipSpace()
                require(peek() == ':') { "expected ':' at $i" }
                i++
                map[key] = value()
                skipSpace()
                when (peek()) {
                    ',' -> { i++ }
                    '}' -> { i++; return map }
                    else -> throw IllegalArgumentException("expected ',' or '}' at $i")
                }
            }
        }

        private fun array(): List<Any?> {
            val list = ArrayList<Any?>()
            i++ // [
            skipSpace()
            if (peek() == ']') { i++; return list }
            while (true) {
                list.add(value())
                skipSpace()
                when (peek()) {
                    ',' -> { i++ }
                    ']' -> { i++; return list }
                    else -> throw IllegalArgumentException("expected ',' or ']' at $i")
                }
            }
        }

        private fun string(): String {
            require(peek() == '"') { "expected '\"' at $i" }
            i++
            val out = StringBuilder()
            while (i < s.length) {
                when (val c = s[i++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> out.append(esc)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                out.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape at $i")
                        }
                    }
                    else -> out.append(c)
                }
            }
            throw IllegalArgumentException("unterminated string")
        }

        private fun number(): Double {
            val start = i
            if (peek() == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDoubleOrNull()
                ?: throw IllegalArgumentException("bad number at $start")
        }

        private fun peek(): Char = if (i < s.length) s[i] else '\u0000'
    }
}
