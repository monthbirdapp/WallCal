package com.monthbird.app.assistant

/**
 * The tools an assistant may call, and the rules for calling them.
 *
 * Deliberately a small, closed set: read the month, read a day, list calendars,
 * read and change one setting. That is enough for "what's on Thursday?" and
 * "make the font bigger", and it is small enough that every tool can be audited
 * to see that it cannot do anything a household would not do by hand.
 *
 * Three rules the design enforces rather than documents:
 *
 *  - **A tool declares its own JSON schema.** The schema is what gets sent to the
 *    model, so a tool that is not in this list cannot be called *and* cannot be
 *    described. There is no second place to keep them in step.
 *  - **Writes go through the same validation as the settings route.** A model
 *    asking to set `brightness = 900` is refused by the catalog's own rule, not
 *    by a second range check here — two checks that disagree is how a value gets
 *    stored that the UI then cannot render.
 *  - **Every result is a string the model can read, never an object graph.** A
 *    wall's month is small; a compact table of text is both what a model handles
 *    best and what can be logged without leaking structured state.
 *
 * Execution is synchronous and side-effect-honest: [Executor] is supplied by the
 * host, which is the only layer that knows about Android, the LAN store or the
 * network. This object is testable on a JVM with a fake executor.
 */
object Tools {

    /** One callable tool: how to describe it, and what its arguments mean. */
    data class Tool(
        val name: String,
        val description: String,
        /** Parameter name → (type, required, description). */
        val parameters: List<Param>,
    ) {
        data class Param(
            val name: String,
            val type: String, // "string" | "integer" | "boolean"
            val required: Boolean,
            val description: String,
        )
    }

    /**
     * The tools, in the order a model should try them.
     *
     * Read tools come first because a well-behaved assistant looks before it
     * changes anything, and the order is also the order the system prompt lists
     * them, which nudges that behaviour without forbidding it.
     */
    val ALL: List<Tool> = listOf(
        Tool(
            name = "list_calendars",
            description = "List the calendars on this wall, with their ids and whether they are shown on the wall.",
            parameters = emptyList(),
        ),
        Tool(
            name = "read_month",
            description = "Read the events for a month (YYYY-MM). Defaults to the current month.",
            parameters = listOf(
                Tool.Param("month", "string", false, "Month as YYYY-MM; omit for this month."),
            ),
        ),
        Tool(
            name = "read_day",
            description = "Read the events and tasks for one day (YYYY-MM-DD). Defaults to today.",
            parameters = listOf(
                Tool.Param("date", "string", false, "Day as YYYY-MM-DD; omit for today."),
            ),
        ),
        Tool(
            name = "get_settings",
            description = "Read the wall's settings (brightness, view mode, skin, screensaver, language, and so on).",
            parameters = emptyList(),
        ),
        Tool(
            name = "add_event",
            description = "Create an event on this wall's local calendar. The event appears on the wall immediately and can be undone by the person.",
            parameters = listOf(
                Tool.Param("date", "string", true, "Day as YYYY-MM-DD."),
                Tool.Param("time", "string", false, "Start time as HH:MM; omit for an all-day event."),
                Tool.Param("title", "string", true, "Short event title, e.g. dental appointment."),
            ),
        ),
        Tool(
            name = "remove_event",
            description = "Delete a locally-created event by id. This is destructive: the host asks the person to confirm before it runs, so do not assume it happened.",
            parameters = listOf(
                Tool.Param("id", "string", true, "Event id; use read_day or read_month to find it."),
            ),
        ),
        Tool(
            name = "set_setting",
            description = "Change one setting. The value must be one the wall accepts; an invalid value is refused with the reason.",
            parameters = listOf(
                Tool.Param("id", "string", true, "Setting id, as returned by get_settings."),
                Tool.Param("value", "string", true, "New value as text, e.g. \"80\" or \"dark\"."),
            ),
        ),
    )

    fun byName(name: String): Tool? = ALL.firstOrNull { it.name == name }

    /**
     * The tool definitions in the shape an OpenAI-compatible `tools` array wants.
     *
     * Rendered here rather than in the HTTP client so the same definitions serve
     * any provider with that request shape, and so a test can assert them without
     * a network.
     */
    fun definitions(): List<ToolDefinition> = ALL.map { tool ->
        ToolDefinition(
            name = tool.name,
            description = tool.description,
            parameters = tool.parameters.associate {
                it.name to ParamSpec(
                    type = it.type,
                    description = it.description,
                )
            },
            required = tool.parameters.filter { it.required }.map { it.name },
        )
    }

    data class ToolDefinition(
        val name: String,
        val description: String,
        val parameters: Map<String, ParamSpec>,
        val required: List<String>,
    )

    data class ParamSpec(val type: String, val description: String)

    /**
     * A validated call. Constructed only by [parse], so an executor can trust that
     * required arguments are present and that no unknown tool reached it.
     */
    data class Call(val tool: Tool, val args: Map<String, String>)

    sealed interface Parsed {
        data class Ok(val call: Call) : Parsed
        /** The model asked for something this wall does not offer. */
        data class Unknown(val name: String) : Parsed
        /** A required argument is missing or an argument has the wrong shape. */
        data class Bad(val reason: String) : Parsed
    }

    /**
     * Validates a tool call as it would arrive from a model.
     *
     * Arguments arrive as strings whatever their declared type, because that is
     * what a model produces and because a JSON-number-versus-string mismatch is
     * not a reason to fail a request a person is waiting on. An integer parameter
     * is checked to parse as an integer here, so the error names the argument
     * rather than surfacing later as a cast failure.
     */
    fun parse(name: String, rawArgs: Map<String, Any?>): Parsed {
        val tool = byName(name) ?: return Parsed.Unknown(name)
        val args = LinkedHashMap<String, String>()
        for (param in tool.parameters) {
            val raw = rawArgs[param.name]
            val text = raw?.toString()?.trim().orEmpty()
            if (text.isEmpty()) {
                if (param.required) {
                    return Parsed.Bad("${tool.name} needs '${param.name}'")
                }
                continue
            }
            when (param.type) {
                "integer" -> if (text.toIntOrNull() == null) {
                    return Parsed.Bad("${tool.name}: '${param.name}' must be an integer")
                }
                "boolean" -> if (text != "true" && text != "false") {
                    return Parsed.Bad("${tool.name}: '${param.name}' must be true or false")
                }
            }
            args[param.name] = text
        }
        return Parsed.Ok(Call(tool, args))
    }

    /**
     * What the host does when a tool is called.
     *
     * Returns text, not a data type, for the same reason the tools do: the model
     * reads it next, and the log gets the same thing. A failure is a normal
     * return value rather than an exception — a calendar that does not exist is
     * something to tell the model, not something to crash the conversation over.
     */
    interface Executor {
        suspend fun listCalendars(): String
        suspend fun readMonth(month: String?): String
        suspend fun readDay(date: String?): String
        suspend fun settings(): String
        /** Returns the fresh value, or a refusal explaining what the wall expects. */
        suspend fun setSetting(id: String, value: String): String

        /** Creates one local event; returns what happened as model-readable text. */
        suspend fun addEvent(date: String, time: String?, title: String): String =
            "This wall does not accept new events."

        /**
         * Deletes one local event. Deliberately NOT called by the loop: the
         * host turns the call into a confirmation card instead, because the
         * person, not the model, presses the delete button.
         */
        suspend fun removeEvent(id: String): String =
            "This wall does not remove events."
    }

    /** Runs a validated call, dispatching to [executor]. */
    suspend fun execute(call: Call, executor: Executor): String = when (call.tool.name) {
        "list_calendars" -> executor.listCalendars()
        "read_month" -> executor.readMonth(call.args["month"])
        "read_day" -> executor.readDay(call.args["date"])
        "get_settings" -> executor.settings()
        "set_setting" -> executor.setSetting(
            call.args["id"].orEmpty(),
            call.args["value"].orEmpty(),
        )
        "add_event" -> executor.addEvent(
            call.args["date"].orEmpty(),
            call.args["time"],
            call.args["title"].orEmpty(),
        )
        "remove_event" -> executor.removeEvent(call.args["id"].orEmpty())
        else -> "Unknown tool ${call.tool.name}"
    }
}
