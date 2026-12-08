package com.monthbird.app.data

import com.monthbird.app.assistant.ChatWire
import com.monthbird.app.assistant.Conversation
import com.monthbird.app.assistant.FeatureBrief
import com.monthbird.app.assistant.Tools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Drives one question through a chat endpoint, running the tools it asks for.
 *
 * The loop is the assistant, and it is short enough to read in one screen: ask,
 * if the reply is tool calls run them and ask again, otherwise stop. Everything
 * that could be tested without a network already is (the tool contract, the wire
 * format, the prompt); what remains here is deliberately the thin part.
 *
 * Three behaviours worth stating, because each is a place a naive version breaks:
 *
 *  - **A missing key or model is not an error, it is a configuration.** The
 *    endpoint, model and key all come from settings and none is compiled in. With
 *    any of them blank, [configured] is false and the UI says so — the app never
 *    ships a working key, and a household's own key never leaves their device
 *    except to the endpoint they chose.
 *  - **A round limit is a limit, not a retry.** [Conversation.MAX_ROUNDS] stops a
 *    model that keeps calling tools; the caller shows an honest "I could not
 *    finish that" instead of spending the household's budget in a loop.
 *  - **Failures are sentences.** A 401, a 404, a timeout and an unreadable reply
 *    each become a short message the UI can show. None of them throws into a
 *    Compose frame.
 */
class AssistantClient(private val context: android.content.Context) {

    private val settings = SettingsStore.get(context)

    /** The endpoint, model and key, all from settings; blank means unconfigured. */
    data class Config(val endpoint: String, val model: String, val apiKey: String, val skill: String) {
        val configured: Boolean get() = endpoint.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()
    }

    suspend fun config(): Config = Config(
        endpoint = settings.assistantEndpointFlow.first(),
        model = settings.assistantModelFlow.first(),
        apiKey = settings.assistantKeyFlow.first(),
        skill = settings.assistantSkillFlow.first(),
    )

    /**
     * Answers [question], running tools as the model asks for them.
     *
     * Returns the model's final text, or an explanation of why there is none. The
     * tools are all reads except `set_setting`, which is the only one that changes
     * anything and is the reason the prompt says "read before you write".
     */
    /** One tool call the model made, with what the wall answered. */
    data class ExecutedCall(
        val name: String,
        val args: Map<String, String>,
        val result: String,
    )

    /** The final text plus the trace of what ran to get there. */
    data class Answer(val text: String, val calls: List<ExecutedCall>)

    suspend fun ask(question: String): String = askWithTrace(question).text

    /**
     * Asks and keeps the tool trace.
     *
     * The plain [ask] answers a chat line; the voice chain needs the trace
     * because a card is built from what the wall actually did (the events it
     * read, the event it created, the setting it wrote), not from the model's
     * prose about it. The loop is identical — same round limit, same refusal
     * sentences — this only remembers the steps.
     */
    suspend fun askWithTrace(question: String): Answer = withContext(Dispatchers.IO) {
        val cfg = config()
        if (!cfg.configured) {
            return@withContext Answer(unconfiguredMessage(), emptyList())
        }

        // The assistant speaks the APP's language, not the device's: a wall
        // is set once in settings and everything on it follows.
        val language = when (settings.languageFlow.first().trim().take(2).lowercase()) {
            "zh" -> "zh"
            "en" -> "en"
            else -> if (Locale.getDefault().language.startsWith("zh")) "zh" else "en"
        }
        val brief = runCatching { loadFeatureBrief(language) }.getOrDefault("")
        val prompt = Conversation.systemPrompt(brief, cfg.skill, language)
        var messages = Conversation.start(prompt, question)
        val executor = WallToolExecutor(context)
        val executed = ArrayList<ExecutedCall>()

        repeat(Conversation.MAX_ROUNDS) { round ->
            val body = ChatWire.requestBody(cfg.model, messages, Tools.definitions())
            val response = post(cfg, body)
                ?: return@withContext Answer(
                    if (language == "zh") {
                        "助手服务没有响应。检查地址、模型和密钥。"
                    } else {
                        "The assistant service did not answer. Check the endpoint, model and key."
                    },
                    executed,
                )
            val reply = ChatWire.parseReply(response)
                ?: return@withContext Answer(
                    if (language == "zh") {
                        "助手返回了无法识别的内容。"
                    } else {
                        "The assistant sent something I could not read."
                    },
                    executed,
                )
            if (reply.isFinal) return@withContext Answer(
                reply.text.ifBlank {
                    if (language == "zh") "（没有回答）" else "(no answer)"
                },
                executed,
            )
            // Run every tool this turn asked for, then feed the results back.
            val results = ArrayList<Pair<String, String>>()
            for (call in reply.calls) {
                // remove_event is the one tool the loop never runs: deletion
                // is a HARD-tier action, the person confirms on the card, and
                // the pending id travels out via the trace to the card mapper.
                val text = if (call.name == "remove_event") {
                    "Waiting for the person to confirm or cancel the deletion."
                } else when (val parsed = Tools.parse(call.name, call.args)) {
                    is Tools.Parsed.Unknown -> "Unknown tool ${call.name}."
                    is Tools.Parsed.Bad -> parsed.reason
                    is Tools.Parsed.Ok -> Tools.execute(parsed.call, executor)
                }
                executed.add(
                    ExecutedCall(
                        name = call.name,
                        args = call.args.mapValues { it.value.toString() },
                        result = text,
                    ),
                )
                results.add(call.id to text)
            }
            messages = Conversation.withToolResults(messages, results)
            // The assistant's own tool-call message must be in the history too,
            // or a provider sees results with no request that produced them and
            // rejects the next turn.
            messages = messages + Conversation.Message(
                Conversation.Role.ASSISTANT,
                reply.calls.joinToString("; ") { "${it.name}(${it.args})" },
            )
            if (round == Conversation.MAX_ROUNDS - 1) {
                return@withContext Answer(Conversation.exhausted(language), executed)
            }
        }
        Answer(Conversation.exhausted(language), executed)
    }

    /**
     * One POST to the chat endpoint.
     *
     * `Authorization: Bearer` is the convention every OpenAI-compatible service
     * uses; a provider that wants a different header is a change here, not in the
     * assistant. Returns the body text on 2xx, null otherwise — and logs the
     * status and error body, because "the assistant is broken" is almost always
     * a 401 or a 404 and the reason is in the response.
     */
    private fun post(cfg: Config, body: String): String? {
                val url = runCatching {
            val base = cfg.endpoint.trimEnd('/')
            // Accept either the full path or a base URL: a person pasting
            // "https://host/v1" should not have to know the endpoint name.
            if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }.getOrNull() ?: return null
        return runCatching {
            val request = okhttp3.Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer ${cfg.apiKey}")
                .addHeader("Content-Type", "application/json")
                .post(body.toByteArray(Charsets.UTF_8).toRequestBody(JSON_BODY))
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    android.util.Log.w("MonthbirdAgent", "chat HTTP ${response.code}: $text")
                    null
                } else {
                    text
                }
            }
        }.getOrElse {
            android.util.Log.w("MonthbirdAgent", "chat request failed", it)
            null
        }
    }

    /**
     * The feature brief, from the catalog asset.
     *
     * Copied from `docs/features.json` at build time (see the Gradle task) rather
     * than parsed from a resource at runtime: the catalog is a build input, and
     * reading it once per question would be work for no benefit.
     */
    private fun loadFeatureBrief(language: String): String {
        val json = context.assets.open("features.json").bufferedReader().use { it.readText() }
        val features = FeatureBrief.parseCatalog(json, language)
        return FeatureBrief.render(FeatureBrief.lines(features, language), language)
    }

    private fun unconfiguredMessage(): String =
        if (Locale.getDefault().language.startsWith("zh")) {
            "还没有配置助手。在设置里填写地址、模型和密钥后即可使用。"
        } else {
            "The assistant is not set up. Fill in an endpoint, model and key in Settings."
        }

    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // Generous: a reasoning model may take tens of seconds, and a wall has
        // nothing else to do with the connection.
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private companion object {
        val JSON_BODY: okhttp3.MediaType =
            "application/json; charset=utf-8".toMediaType()
    }
}
