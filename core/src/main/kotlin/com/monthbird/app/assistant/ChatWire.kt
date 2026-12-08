package com.monthbird.app.assistant

/**
 * The wire format of an OpenAI-compatible chat endpoint, read and written by hand.
 *
 * `:core` carries no JSON library on purpose — every renderer links against it,
 * and a dependency that exists to talk to one optional assistant is a cost the
 * calendar pays on every launch. This file is the consequence: enough JSON to
 * build a request body and read a reply, and no more. It is not a general
 * parser and must not grow into one; the narrow job is why it can stay small and
 * be tested by hand.
 *
 * The shape it speaks:
 *
 * ```
 * request:  { model, messages[], tools[], tool_choice }
 * reply:    { choices: [ { message: { content, tool_calls[] } } ] }
 * ```
 *
 * Two decisions:
 *
 *  - **Tool arguments arrive as a JSON *string* inside the JSON.** The OpenAI
 *    shape nests a document inside a string, which is a real source of bugs; it
 *    is parsed back with the same reader rather than with string splitting.
 *  - **Anything unrecognised is skipped, not an error.** Providers add fields
 *    freely (`usage`, `id`, `object`); failing on one would make the wall break
 *    whenever a provider upgraded.
 */
object ChatWire {

    /** Builds the request body. Escapes everything it writes. */
    fun requestBody(
        model: String,
        messages: List<Conversation.Message>,
        tools: List<Tools.ToolDefinition>,
        temperature: Double = 0.2,
    ): String = buildString {
        append('{')
        append("\"model\":").append(quote(model))
        append(",\"temperature\":").append(temperature)
        append(",\"messages\":[")
        messages.forEachIndexed { i, m ->
            if (i > 0) append(',')
            if (m.role == Conversation.Role.TOOL) {
                // Tool results carry their call id as a "[id] " prefix (see
                // Conversation.withToolResults); a strict provider requires it
                // as the tool_call_id field, so split it back out here.
                val id = TOOL_ID.find(m.content)?.groupValues?.getOrNull(1).orEmpty()
                val text = m.content.substringAfter("] ").ifEmpty { m.content }
                append("{\"role\":\"tool\",\"tool_call_id\":").append(quote(id))
                append(",\"content\":").append(quote(text))
                append('}')
            } else {
                append("{\"role\":").append(quote(roleName(m.role)))
                append(",\"content\":").append(quote(m.content))
                append('}')
            }
        }
        append(']')
        if (tools.isNotEmpty()) {
            append(",\"tools\":[")
            tools.forEachIndexed { i, t ->
                if (i > 0) append(',')
                append("{\"type\":\"function\",\"function\":{\"name\":")
                append(quote(t.name))
                append(",\"description\":").append(quote(t.description))
                append(",\"parameters\":{\"type\":\"object\",\"properties\":{")
                t.parameters.entries.forEachIndexed { j, (name, spec) ->
                    if (j > 0) append(',')
                    append(quote(name)).append(":{\"type\":").append(quote(spec.type))
                    append(",\"description\":").append(quote(spec.description)).append('}')
                }
                append("},\"required\":[")
                t.required.forEachIndexed { j, name ->
                    if (j > 0) append(',')
                    append(quote(name))
                }
                append("]}}}")
            }
            append(']')
            // "auto" rather than "required": a greeting should not force a tool
            // call, and a model that always calls one answers "hello" with a
            // month dump.
            append(",\"tool_choice\":\"auto\"")
        }
        append('}')
    }

    /** Reads one reply: the text and any tool calls. Null when unreadable. */
    fun parseReply(body: String): Conversation.Reply? {
        // A provider's error document, a truncated response and a plain text body
        // are all things that arrive here. None of them is grounds for an
        // exception: the caller shows "the assistant sent something I cannot
        // read", which is both true and actionable, where a stack trace is
        // neither.
        val root = runCatching { Json.parse(body) }.getOrNull() as? Map<*, *> ?: return null
        val choices = root["choices"] as? List<*> ?: return null
        val first = choices.firstOrNull() as? Map<*, *> ?: return null
        val message = first["message"] as? Map<*, *> ?: return null
        val text = (message["content"] as? String).orEmpty()
        val calls = ArrayList<Conversation.ToolCall>()
        val rawCalls = message["tool_calls"] as? List<*> ?: emptyList<Any?>()
        for (raw in rawCalls) {
            val call = raw as? Map<*, *> ?: continue
            val id = (call["id"] as? String).orEmpty()
            val function = call["function"] as? Map<*, *> ?: continue
            val name = (function["name"] as? String).orEmpty()
            if (name.isEmpty()) continue
            // Arguments are a JSON document inside a string.
            val argText = function["arguments"] as? String ?: "{}"
            val args = (Json.parse(argText) as? Map<*, *>)
                ?.entries?.associate { (k, v) -> k.toString() to v }
                .orEmpty()
            calls.add(Conversation.ToolCall(id = id.ifBlank { name }, name = name, args = args))
        }
        return Conversation.Reply(text, calls)
    }

    /** The "[id] " prefix Conversation.withToolResults puts on tool results. */
    private val TOOL_ID = Regex("^\\[([^\\]]+)\\] ")

    private fun roleName(role: Conversation.Role): String = when (role) {
        Conversation.Role.SYSTEM -> "system"
        Conversation.Role.USER -> "user"
        Conversation.Role.ASSISTANT -> "assistant"
        Conversation.Role.TOOL -> "tool"
    }

    /** JSON string escaping: quotes, backslashes and control characters. */
    fun quote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
        append('"')
    }

    /**
     * A minimal JSON reader: objects, arrays, strings, numbers, booleans, null.
     *
     * Returns `Map<String, Any?>`, `List<Any?>`, `String`, `Double`, `Boolean` or
     * null. Numbers become `Double` because that is the one type every JSON
     * consumer agrees on; a caller that needs an integer calls `toInt()` on it.
     * Throws on malformed input — a reply that is not JSON is a bug worth seeing,
     * and the HTTP layer catches it and reports "unreadable reply".
     */
    object Json {
        fun parse(text: String): Any? {
            val p = Parser(text)
            p.skipWs()
            val v = p.value()
            p.skipWs()
            return v
        }

        private class Parser(private val s: String) {
            private var i = 0

            fun skipWs() {
                while (i < s.length && s[i].isWhitespace()) i++
            }

            fun value(): Any? {
                if (i >= s.length) error("unexpected end")
                return when (s[i]) {
                    '{' -> obj()
                    '[' -> array()
                    '"' -> str()
                    't' -> { expect("true"); true }
                    'f' -> { expect("false"); false }
                    'n' -> { expect("null"); null }
                    else -> number()
                }
            }

            private fun obj(): Map<String, Any?> {
                val out = LinkedHashMap<String, Any?>()
                i++ // {
                skipWs()
                if (i < s.length && s[i] == '}') { i++; return out }
                while (true) {
                    skipWs()
                    val key = str()
                    skipWs()
                    if (i >= s.length || s[i] != ':') error("expected :")
                    i++
                    skipWs()
                    out[key] = value()
                    skipWs()
                    if (i >= s.length) error("unexpected end in object")
                    when (s[i]) {
                        ',' -> { i++; continue }
                        '}' -> { i++; return out }
                        else -> error("expected , or }")
                    }
                }
            }

            private fun array(): List<Any?> {
                val out = ArrayList<Any?>()
                i++ // [
                skipWs()
                if (i < s.length && s[i] == ']') { i++; return out }
                while (true) {
                    skipWs()
                    out.add(value())
                    skipWs()
                    if (i >= s.length) error("unexpected end in array")
                    when (s[i]) {
                        ',' -> { i++; continue }
                        ']' -> { i++; return out }
                        else -> error("expected , or ]")
                    }
                }
            }

            private fun str(): String {
                if (i >= s.length || s[i] != '"') error("expected string")
                i++
                val sb = StringBuilder()
                while (i < s.length) {
                    val c = s[i]
                    when {
                        c == '"' -> { i++; return sb.toString() }
                        c == '\\' -> {
                            i++
                            if (i >= s.length) error("bad escape")
                            when (val n = s[i]) {
                                'n' -> sb.append('\n')
                                't' -> sb.append('\t')
                                'r' -> sb.append('\r')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                '/' -> sb.append('/')
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                'u' -> {
                                    if (i + 4 >= s.length) error("bad \\u")
                                    val code = s.substring(i + 1, i + 5).toIntOrNull(16)
                                        ?: error("bad \\u")
                                    sb.append(code.toChar())
                                    i += 4
                                }
                                else -> error("unknown escape \\$n")
                            }
                            i++
                        }
                        else -> { sb.append(c); i++ }
                    }
                }
                error("unterminated string")
            }

            private fun number(): Double {
                val start = i
                if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
                while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' ||
                        s[i] == 'E' || s[i] == '-' || s[i] == '+')
                ) i++
                return s.substring(start, i).toDoubleOrNull() ?: error("bad number")
            }

            private fun expect(word: String) {
                if (!s.startsWith(word, i)) error("expected $word")
                i += word.length
            }
        }
    }
}
