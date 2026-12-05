package com.monthbird.app.voice

import java.util.Locale

/**
 * Deciding whether someone woke the wall, and what they asked.
 *
 * The wall is not a smart speaker and must not pretend to be one: a wake word that
 * fires on the television is worse than no wake word. So the matching rules here
 * are deliberately strict and deliberately testable — a false accept is the
 * failure that makes a household turn the feature off, and it can only be tuned
 * against examples, which is why the examples are in the tests.
 *
 * ```
 * "月鸟，明天有什么安排"
 *    ^^^^ wake                ^^^^^^^^^^^^ request
 * ```
 *
 * Two shapes are accepted:
 *
 *  - **One utterance** — a wake phrase followed by the request, in Chinese or
 *    English. This is what a person does when they know the wall is listening.
 *  - **Two utterances** — the wake phrase alone, then the request after a beep.
 *    This is what a person does when they have been burned by a device that cut
 *    them off.
 *
 * What is never accepted: the wake word appearing in the middle of a sentence
 * ("...我说月鸟那个...") counts only if it is the first content, because otherwise
 * a wall in a living room wakes on its own name mentioned in conversation — and
 * then the conversation is streamed to a speech service.
 */
object WakeWord {

    /**
     * Default wake phrases, per language.
     *
     * Short on purpose: a long phrase is rarely said exactly, so the matcher
     * spends its tolerance on filler and starts accepting near-misses. The brand
     * name itself is the phrase in each language, which needs no explanation to
     * the household.
     */
    fun defaults(locale: Locale): List<String> = if (locale.language.startsWith("zh")) {
        listOf("月鸟", "小月鸟")
    } else {
        listOf("monthbird", "hey monthbird")
    }

    /**
     * The phrases actually in force: the language defaults plus a household's own.
     *
     * [extra] is the stored comma-separated field, split here rather than in the
     * UI so the Android listener and a headless hub accept the same input. Both
     * Chinese and ASCII commas split, because a household types whichever its
     * keyboard offers. Duplicates collapse case-insensitively; the defaults stay
     * even when an extra is given, since removing the brand name is not a thing
     * the setting means.
     */
    fun phrases(locale: Locale, extra: String): List<String> {
        val own = extra.split(',', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return (defaults(locale) + own)
            .distinctBy { it.lowercase(Locale.ROOT) }
    }

    /** What the matcher found. */
    sealed interface Match {
        /** The wake phrase followed immediately by a request. */
        data class Inline(val request: String) : Match

        /** Only the wake phrase; the caller should listen for the request next. */
        data object WakeOnly : Match

        /** Nothing woke the wall. */
        data object NoMatch : Match
    }

    /**
     * Matches [heard] against [phrases].
     *
     * Rules, each from a failure a naive contains() has:
     *
     *  - **The phrase must open the utterance.** A contains() match fires on the
     *    wall's name mentioned mid-sentence, which is both a privacy problem and
     *    the single most common false accept.
     *  - **Punctuation and spacing are ignored, case is not.** A recogniser
     *    returns "MonthBird，" with a comma; a house name typed as "MonthBird" is
     *    the same wake. Case-folding would make "month bird" wake a wall whose
     *    phrase is "MonthBird", which is fine, so it is folded.
     *  - **A phrase with nothing after it is WakeOnly, not NoMatch.** The caller
     *    distinguishes "woke and I need the request" from "did not wake".
     */
    fun match(heard: String, phrases: List<String>): Match {
        val cleaned = heard.trim()
        if (cleaned.isEmpty() || phrases.isEmpty()) return Match.NoMatch
        val folded = fold(cleaned)
        // Longest phrase first: "小月鸟" must win over "月鸟", or the request
        // after "小月鸟，明天…" starts with "鸟，明天…".
        for (phrase in phrases.filter { it.isNotBlank() }.sortedByDescending { it.length }) {
            val wake = fold(phrase)
            if (wake.isEmpty()) continue
            if (!folded.startsWith(wake)) continue
            val rest = cleaned.dropLeadingWake(phrase)
            val request = trimLeadingPunctuation(rest)
            return if (request.isBlank()) Match.WakeOnly else Match.Inline(request)
        }
        return Match.NoMatch
    }

    /**
     * Drops the phrase from the start of the original text.
     *
     * Done on the original rather than on the folded copy because the request must
     * keep its own punctuation and case; only the wake phrase's spelling is
     * forgiven.
     */
    private fun String.dropLeadingWake(phrase: String): String {
        var i = 0
        var p = 0
        val target = phrase.lowercase(Locale.ROOT)
        while (i < length && p < target.length) {
            val c = this[i]
            if (isIgnorable(c)) { i++; continue }
            if (c.lowercaseChar() != target[p]) return this
            i++
            p++
        }
        return substring(i)
    }

    private fun trimLeadingPunctuation(s: String): String =
        s.trimStart(' ', '\t', '\n', '，', ',', '。', '.', '、', '!', '！', '?', '？', ':', '：')

    private fun fold(s: String): String = buildString {
        for (c in s) {
            if (!isIgnorable(c)) append(c.lowercaseChar())
        }
    }

    /** Characters a recogniser may insert that do not change what was said. */
    private fun isIgnorable(c: Char): Boolean =
        c.isWhitespace() || c in "，,。.、!！?？:：\"'“”‘’"

    /**
     * How long to keep listening for a request after a bare wake.
     *
     * Six seconds: long enough to think of a sentence, short enough that a wall in
     * a silent room is not streaming audio for a minute because someone said its
     * name and walked away.
     */
    const val FOLLOW_UP_TIMEOUT_MS = 6_000

    /** How long a single recognition pass may take before it is abandoned. */
    const val LISTEN_TIMEOUT_MS = 10_000
}
