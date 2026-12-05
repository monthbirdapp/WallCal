package com.monthbird.app.assistant

/**
 * The conversation, as data, and the prompt that frames it.
 *
 * This is the part of an assistant that can be tested without a model, a network
 * or a key: what gets said to the model, how the reply is read back, and when the
 * loop stops. The HTTP call itself is a thin adapter over this, so swapping
 * providers is a URL change rather than a rewrite.
 *
 * The system prompt is assembled from three pieces and nothing else:
 *
 *  1. **What the wall is** — one sentence, so the model does not introduce itself
 *     as a general assistant or invent a product.
 *  2. **What it can do** — the feature brief generated from the catalog, so it
 *     answers "can it do X?" from the product's own description.
 *  3. **How to act** — read before writing, never guess a setting id, say when
 *     something is not available. Short and imperative, because a long prompt is
 *     a prompt whose later half the model skims.
 *
 * A skill, when one is configured, is appended as a fourth section. That is the
 * extension point the product exposes: a household can supply their own house
 * rules ("we call it 姥姥's house, not grandmother") without a code change, and
 * without the app shipping any of them.
 */
object Conversation {

    enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

    data class Message(val role: Role, val content: String)

    /** One request to the model, assembled and ready to be sent. */
    data class Request(
        val messages: List<Message>,
        val tools: List<Tools.ToolDefinition>,
        /**
         * True when the previous assistant turn ended in tool calls, so the
         * caller must send the results back rather than treat it as an answer.
         */
        val expectsToolResults: Boolean = false,
    )

    /** One tool call the model asked for. */
    data class ToolCall(val id: String, val name: String, val args: Map<String, Any?>)

    /** What the model said: either text to show, or tools to run. */
    data class Reply(val text: String, val calls: List<ToolCall>) {
        val isFinal: Boolean get() = calls.isEmpty()
    }

    /**
     * Marks the end of a turn.
     *
     * A model that keeps calling tools would otherwise loop until the caller's
     * patience or money runs out. Four round trips is enough for "what's on
     * Thursday, and make the font bigger if it is busy" and small enough that a
     * conversation cannot become a background job.
     */
    const val MAX_ROUNDS = 4

    /**
     * Assembles the system prompt.
     *
     * @param featureBrief rendered by [FeatureBrief.render]
     * @param skill free text the household supplied; blank when none
     */
    fun systemPrompt(featureBrief: String, skill: String, language: String): String {
        val zh = language.startsWith("zh")
        val identity = if (zh) {
            "你是这台挂墙家庭日历上的助手。回答简短、直接，用中文，不要寒暄。"
        } else {
            "You are the assistant on a wall-mounted family calendar. Answer briefly and " +
                "plainly, in English, without pleasantries."
        }
        val rules = if (zh) {
            """
            |规则：
            |- 先读后改：回答问题前先用工具查看实际数据，不要凭印象回答。
            |- 改设置时只使用 get_settings 返回的 id，值必须是墙能接受的；被拒绝时把原因告诉用户。
            |- 不确定的功能，说明它是否存在，不要编造。
            |- 只处理这台墙上的日历、任务和设置；你没有其他能力。
            """.trimMargin()
        } else {
            """
            |Rules:
            |- Read before you write: look at the actual data with a tool before answering.
            |- To change a setting, use an id returned by get_settings, and a value the wall accepts; if it is refused, tell the user why.
            |- If a feature does not exist, say so; do not invent one.
            |- You only handle this wall's calendars, tasks and settings. You have no other abilities.
            """.trimMargin()
        }
        return buildString {
            appendLine(identity)
            appendLine()
            appendLine(featureBrief)
            appendLine()
            appendLine(rules)
            if (skill.isNotBlank()) {
                appendLine()
                appendLine(if (zh) "这台设备额外的说明：" else "Additional notes for this device:")
                appendLine(skill.trim())
            }
        }.trim()
    }

    /** A conversation seeded with the system prompt and one user question. */
    fun start(systemPrompt: String, question: String): List<Message> = listOf(
        Message(Role.SYSTEM, systemPrompt),
        Message(Role.USER, question.trim()),
    )

    /**
     * Appends tool results as the model expects to see them.
     *
     * One message per result, tagged with the call id the model produced: a model
     * that issued two calls in one turn and gets one merged blob cannot tell which
     * answer belongs to which question, and will sometimes swap them.
     */
    fun withToolResults(
        messages: List<Message>,
        results: List<Pair<String, String>>,
    ): List<Message> {
        val out = ArrayList(messages)
        for ((callId, text) in results) {
            // The id travels in the text because `Message` is a flat string list;
            // the HTTP adapter turns it back into the provider's tool message
            // shape. Keeping one representation here is what lets this be tested
            // without an SDK.
            out.add(Message(Role.TOOL, "[$callId] $text"))
        }
        return out
    }

    /** The round limit, as an answer to give a person when it is hit. */
    fun exhausted(language: String): String = if (language.startsWith("zh")) {
        "这个问题需要更多步骤才能回答。试着问得更具体一些。"
    } else {
        "That took more steps than I can take in one go. Try asking something more specific."
    }
}
