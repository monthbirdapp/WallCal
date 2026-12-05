package com.monthbird.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The wake matcher, including the false accepts it exists to prevent.
 *
 * A wake word that fires on conversation is not a bug in the happy path — it is
 * the failure that makes a household switch the feature off after one evening,
 * and the one that sends a living-room conversation to a speech service. Every
 * `NoMatch` case below is a real sentence that a `contains()` match would have
 * woken on.
 */
class WakeWordTest {

    private val zh = Locale.SIMPLIFIED_CHINESE
    private val en = Locale.US
    private val zhPhrases = WakeWord.defaults(zh)

    @Test
    fun aWakePhraseAloneAsksForMore() {
        assertEquals(WakeWord.Match.WakeOnly, WakeWord.match("月鸟", zhPhrases))
        assertEquals(WakeWord.Match.WakeOnly, WakeWord.match("月鸟。", zhPhrases))
        assertEquals(WakeWord.Match.WakeOnly, WakeWord.match("  月鸟  ", zhPhrases))
    }

    @Test
    fun aWakePhraseFollowedByARequestIsInline() {
        val m = WakeWord.match("月鸟，明天有什么安排", zhPhrases)
        assertTrue(m is WakeWord.Match.Inline)
        assertEquals("明天有什么安排", (m as WakeWord.Match.Inline).request)
    }

    @Test
    fun theLongerPhraseWins() {
        // "小月鸟，明天…" must not leave "鸟，明天…" as the request.
        val m = WakeWord.match("小月鸟，明天有什么", zhPhrases)
        assertTrue(m is WakeWord.Match.Inline)
        assertEquals("明天有什么", (m as WakeWord.Match.Inline).request)
    }

    @Test
    fun aWakeWordMidSentenceDoesNotWake() {
        // The single most important case: a contains()-based matcher wakes on
        // its own name mentioned in conversation, and then streams the room.
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("我刚才说月鸟是只鸟", zhPhrases))
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("他说月鸟明天很忙", zhPhrases))
    }

    @Test
    fun unrelatedSpeechDoesNotWake() {
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("今天天气不错", zhPhrases))
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("", zhPhrases))
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("   ", zhPhrases))
    }

    @Test
    fun caseAndSpacingAreForgiven() {
        val phrases = WakeWord.defaults(en)
        val m = WakeWord.match("MonthBird, what's on Thursday?", phrases)
        assertTrue(m is WakeWord.Match.Inline)
        assertEquals("what's on Thursday?", (m as WakeWord.Match.Inline).request)

        assertEquals(
            WakeWord.Match.WakeOnly,
            WakeWord.match("  monthbird  ", phrases),
        )
    }

    @Test
    fun theDefaultPhrasesMatchTheLanguage() {
        assertTrue(WakeWord.defaults(zh).contains("月鸟"))
        assertTrue(WakeWord.defaults(en).contains("monthbird"))
    }

    @Test
    fun aPhraseWithNoContentIsIgnored() {
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("月鸟", listOf("", "  ")))
        assertEquals(WakeWord.Match.NoMatch, WakeWord.match("月鸟", emptyList()))
    }

    @Test
    fun punctuationAfterTheWakeIsStripped() {
        // Chinese recognisers return full-width punctuation; leaving it would
        // make the request start with "，" and confuse the assistant.
        for (prefix in listOf("，", "。", ",", "：", " ", "、")) {
            val m = WakeWord.match("月鸟${prefix}现在几点", zhPhrases)
            assertTrue("prefix '$prefix' gave $m", m is WakeWord.Match.Inline)
            assertEquals("现在几点", (m as WakeWord.Match.Inline).request)
        }
    }

    @Test
    fun aHouseholdsOwnPhrasesAreAddedNotSubstituted() {
        // The brand name is not something the setting removes: it is the phrase
        // that needs no explanation, so it must survive whatever is typed.
        val phrases = WakeWord.phrases(zh, "阿历，小历")
        assertTrue(phrases.containsAll(listOf("月鸟", "小月鸟", "阿历", "小历")))
        val m = WakeWord.match("阿历，明天有什么", phrases)
        assertTrue(m is WakeWord.Match.Inline)
        assertEquals("明天有什么", (m as WakeWord.Match.Inline).request)
    }

    @Test
    fun bothCommaStylesSplitAndDuplicatesCollapse() {
        // A household types whichever comma its keyboard offers.
        assertEquals(
            WakeWord.phrases(zh, ""),
            WakeWord.phrases(zh, " ,  ，  "),
        )
        // Repeating a default must not produce a second entry; a duplicated
        // phrase would not break matching, but it makes the settings echo look
        // like the wall stores something different from what was typed.
        assertEquals(
            WakeWord.phrases(zh, ""),
            WakeWord.phrases(zh, "月鸟"),
        )
    }
}
