package com.monthbird.app.assistant

/**
 * The list of things this wall can do, as text an assistant can read.
 *
 * The catalog in `docs/features.json` is the product's own description of
 * itself; handing that to a language model is what lets it answer "can this wall
 * do X?" or "how do I turn X on?" without being told about Monthbird in advance.
 * It is generated from the catalog at build time rather than written twice, so a
 * feature that ships appears in the briefing and a feature that is removed stops
 * being claimed.
 *
 * What is deliberately left out: internal file paths, protocol field names that
 * are not user-facing, and anything about the commercial tiering. An assistant
 * answering a household's question does not need to know that a feature is
 * planned for Pro, and telling it invites it to explain business decisions to
 * someone who asked how to add a calendar.
 */
object FeatureBrief {

    /** One line of the brief: a name and what it does, in the user's language. */
    data class Line(val id: String, val name: String, val summary: String)

    /**
     * Builds the lines from an already-parsed catalog.
     *
     * Takes the data rather than reading a file so it can be tested with a small
     * fixture and so the Android side can ship the same catalog as an asset
     * instead of re-parsing JSON from a resource at runtime.
     *
     * @param features catalog entries as (id, title in [language], description
     *        in [language], status); `planned` entries are kept so the assistant
     *        can say "not yet" rather than "no".
     */
    fun lines(features: List<RawFeature>, language: String): List<Line> = features
        .filter { it.title.isNotBlank() }
        .map { feature ->
            Line(
                id = feature.id,
                name = feature.title,
                summary = buildString {
                    if (feature.status == "planned") {
                        append(if (language.startsWith("zh")) "（尚未提供）" else "(not yet available) ")
                    }
                    append(feature.description)
                },
            )
        }

    /** A compact plain-text brief, for a system prompt. */
    fun render(lines: List<Line>, language: String): String {
        val zh = language.startsWith("zh")
        val header = if (zh) {
            "这台挂墙日历支持以下功能："
        } else {
            "This wall calendar supports the following features:"
        }
        return buildString {
            appendLine(header)
            for (line in lines) {
                append("- ")
                append(line.name)
                append(": ")
                appendLine(line.summary)
            }
        }.trim()
    }

    /**
     * The catalog entry as the assistant needs it.
     *
     * Deliberately not the full `features.json` shape: `code`, `strings`,
     * `acceptance` and `tests` are for the build, and a model given them will
     * quote file paths back to a household.
     */
    data class RawFeature(
        val id: String,
        val title: String,
        val description: String,
        val status: String = "live",
    )

    /**
     * Reads a `features.json` document into [RawFeature]s for [language].
     *
     * Hand-rolled because `:core` has no JSON dependency (the same reason
     * `GeoFix` carries its own minimal parser): adding one to the module every
     * renderer links against, to parse one file at build time, is a dependency
     * the wall would pay for on every launch.
     */
    fun parseCatalog(json: String, language: String): List<RawFeature> {
        val zh = language.startsWith("zh")
        val out = ArrayList<RawFeature>()
        // Walk the "features" array object by object at brace depth 1. Strings
        // are skipped with escapes handled, so a description containing `{` or
        // `"` cannot desynchronise the walk.
        var i = 0
        val featuresStart = json.indexOf("\"features\"")
        if (featuresStart < 0) return out
        i = json.indexOf('[', featuresStart)
        if (i < 0) return out
        i++
        while (i < json.length) {
            while (i < json.length && json[i].isWhitespace()) i++
            if (i >= json.length || json[i] == ']') break
            if (json[i] == ',') { i++; continue }
            if (json[i] != '{') { i++; continue }
            val end = matchingBrace(json, i)
            if (end < 0) break
            val body = json.substring(i + 1, end)
            val id = field(body, "id") ?: ""
            val status = field(body, "status") ?: "live"
            val title = i18nField(body, "title", zh)
            val desc = i18nField(body, "desc", zh)
            if (id.isNotBlank() && title.isNotBlank()) {
                out.add(
                    RawFeature(
                        id = id,
                        title = title,
                        description = desc,
                        status = if (status == "planned") "planned" else "live",
                    ),
                )
            }
            i = end + 1
        }
        return out
    }

    /** Index of the `}` that closes the `{` at [open], skipping strings. */
    private fun matchingBrace(json: String, open: Int): Int {
        var depth = 0
        var i = open
        var inString = false
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    /** A top-level string field's value, or null. */
    private fun field(body: String, key: String): String? {
        val marker = "\"$key\""
        var from = 0
        while (true) {
            val at = body.indexOf(marker, from)
            if (at < 0) return null
            var i = at + marker.length
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length || body[i] != ':') { from = at + marker.length; continue }
            i++
            while (i < body.length && body[i].isWhitespace()) i++
            if (i < body.length && body[i] == '"') return readString(body, i)
            return null
        }
    }

    /** A `{"zh": "...", "en": "..."}` field, picking [zh] or the other. */
    private fun i18nField(body: String, key: String, zh: Boolean): String {
        val marker = "\"$key\""
        val at = body.indexOf(marker)
        if (at < 0) return ""
        val open = body.indexOf('{', at)
        if (open < 0) return ""
        val close = matchingBrace(body, open)
        if (close < 0) return ""
        val inner = body.substring(open + 1, close)
        return field(inner, if (zh) "zh" else "en")
            ?: field(inner, if (zh) "en" else "zh")
            ?: ""
    }

    /** Reads a JSON string starting at the opening quote, unescaping. */
    private fun readString(s: String, start: Int): String {
        val sb = StringBuilder()
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'u' -> {
                        if (i + 5 < s.length) {
                            val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                    }
                    else -> sb.append(n)
                }
                i += 2
                continue
            }
            if (c == '"') return sb.toString()
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}
