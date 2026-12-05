package com.monthbird.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * What the wall will say, asserted as text.
 *
 * The reason this is worth testing at all is that the failure mode is audible
 * and one-shot: a briefing plays at 7 a.m., nobody is looking at a screen, and
 * by the time it sounds wrong it has already been heard. A sentence that reads
 * correctly here is the only cheap check available — the engine cannot be tested
 * without a device and a language pack.
 */
class VoiceBriefingTest {

    private val zh = Locale.SIMPLIFIED_CHINESE
    private val en = Locale.US
    private val saturday = LocalDate.of(2026, 12, 5)

    @Test
    fun silentOnAnEmptyDay() {
        // "Good morning, you have nothing to do" is worse than saying nothing:
        // the absence of a briefing is itself the message.
        assertEquals("", VoiceBriefing.morning(saturday, emptyList(), zh))
        assertEquals("", VoiceBriefing.morning(saturday, emptyList(), en))
    }

    @Test
    fun chineseGreetsWithTheDateAndWeekday() {
        val said = VoiceBriefing.morning(
            saturday,
            listOf(VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false)),
            zh,
        )
        assertTrue(said, said.startsWith("早上好。"))
        assertTrue(said, said.contains("12 月 5 日"))
        assertTrue(said, said.contains("星期六"))
        assertTrue(said, said.contains("上午 9 点"))
        assertTrue(said, said.contains("开会"))
    }

    @Test
    fun englishGreetsWithTheDateAndWeekday() {
        val said = VoiceBriefing.morning(
            saturday,
            listOf(VoiceBriefing.Entry("Dentist", LocalTime.of(9, 0), allDay = false)),
            en,
        )
        assertTrue(said, said.contains("Good morning"))
        assertTrue(said, said.contains("December 5"))
        assertTrue(said, said.contains("Saturday"))
        assertTrue(said, said.contains("9 AM"))
        assertTrue(said, said.contains("Dentist"))
    }

    @Test
    fun roundHoursDropTheMinutes() {
        // "九点零分" is noise; the sentence is shorter and no less precise.
        assertEquals("上午 9 点", VoiceBriefing.timeSentence(LocalTime.of(9, 0), zh))
        assertEquals("9 AM", VoiceBriefing.timeSentence(LocalTime.of(9, 0), en))
    }

    @Test
    fun oddMinutesAreSpoken() {
        assertEquals("上午 9 点 05 分", VoiceBriefing.timeSentence(LocalTime.of(9, 5), zh))
        // English says "oh five", not "zero five": an engine reading "zero"
        // inserts a pause that makes the time sound like two numbers.
        assertEquals("9 oh 5 AM", VoiceBriefing.timeSentence(LocalTime.of(9, 5), en))
        assertEquals("下午 3 点 30 分", VoiceBriefing.timeSentence(LocalTime.of(15, 30), zh))
        assertEquals("3 30 PM", VoiceBriefing.timeSentence(LocalTime.of(15, 30), en))
    }

    @Test
    fun partOfDayCoversTheWholeClock() {
        // Every hour must land in a period; a gap would be spoken as a wrong
        // time rather than as a missing word.
        val expected = mapOf(
            0 to "凌晨", 4 to "凌晨", 5 to "早上", 8 to "早上",
            9 to "上午", 11 to "上午", 12 to "中午", 13 to "下午",
            17 to "下午", 18 to "晚上", 23 to "晚上",
        )
        for ((hour, period) in expected) {
            val said = VoiceBriefing.timeSentence(LocalTime.of(hour, 0), zh)
            assertTrue("$hour:00 said '$said', expected '$period'", said.startsWith(period))
        }
    }

    @Test
    fun noonAndMidnightAreTwelveNotZero() {
        assertEquals("中午 12 点", VoiceBriefing.timeSentence(LocalTime.of(12, 0), zh))
        assertEquals("凌晨 12 点", VoiceBriefing.timeSentence(LocalTime.of(0, 0), zh))
        assertEquals("12 PM", VoiceBriefing.timeSentence(LocalTime.of(12, 0), en))
        assertEquals("12 AM", VoiceBriefing.timeSentence(LocalTime.of(0, 0), en))
    }

    @Test
    fun allDayItemsComeFirstAndAreMerged() {
        val said = VoiceBriefing.morning(
            saturday,
            listOf(
                VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false),
                VoiceBriefing.Entry("妈妈", null, allDay = true, qualifier = "生日"),
                VoiceBriefing.Entry("换滤芯", null, allDay = true),
            ),
            zh,
        )
        val allDayAt = said.indexOf("生日")
        val timedAt = said.indexOf("开会")
        assertTrue("all-day should be said before timed: $said", allDayAt in 0 until timedAt)
        // Merged into one clause rather than repeating "全天" per item.
        assertEquals(said, 1, Regex("全天").findAll(said).count())
        assertTrue(said, said.contains("换滤芯"))
    }

    @Test
    fun timedItemsAreSortedByClock() {
        val said = VoiceBriefing.morning(
            saturday,
            listOf(
                VoiceBriefing.Entry("接孩子", LocalTime.of(15, 0), allDay = false),
                VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false),
            ),
            zh,
        )
        assertTrue("$said", said.indexOf("开会") < said.indexOf("接孩子"))
    }

    @Test
    fun theCountMatchesWhatWasListed() {
        val one = VoiceBriefing.morning(
            saturday,
            listOf(VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false)),
            zh,
        )
        assertTrue(one, one.contains("今天这件事"))
        val three = VoiceBriefing.morning(
            saturday,
            listOf(
                VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false),
                VoiceBriefing.Entry("取件", LocalTime.of(11, 0), allDay = false),
                VoiceBriefing.Entry("换滤芯", null, allDay = true),
            ),
            zh,
        )
        assertTrue(three, three.contains("共 3 件事"))
    }

    @Test
    fun aQualifierTravelsWithItsTitle() {
        // The budget line is a separate weight; the title is what is spoken.
        val said = VoiceBriefing.morning(
            saturday,
            listOf(VoiceBriefing.Entry("妈妈的生日", null, allDay = true, qualifier = "生日")),
            zh,
        )
        assertTrue(said, said.contains("生日：妈妈的生日"))
    }

    @Test
    fun noSentenceEndsHalfway() {
        // A briefing is one utterance; a missing terminator makes the engine
        // run into the next prompt or clip the last word.
        val said = VoiceBriefing.morning(
            saturday,
            listOf(
                VoiceBriefing.Entry("开会", LocalTime.of(9, 0), allDay = false),
                VoiceBriefing.Entry("换滤芯", null, allDay = true),
            ),
            en,
        )
        assertTrue(said, said.trimEnd().endsWith("."))
        assertFalse(said, said.contains("  "))
    }
}
