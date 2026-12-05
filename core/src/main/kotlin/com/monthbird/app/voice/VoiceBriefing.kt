package com.monthbird.app.voice

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the wall says out loud, composed as text before any engine sees it.
 *
 * Text-to-speech is the one output where a mistake is not a rendering glitch but
 * a sentence a person hears in their kitchen, so the wording lives here as a
 * pure function rather than inside an Android `TextToSpeech` call. Three things
 * that buys:
 *
 *  - **It can be tested.** A real engine needs a device, a language pack and a
 *    speaker; the string a wall will say does not. Every rule below has a unit
 *    test, including the ones that only fire on an empty day.
 *  - **The engine is replaceable.** `TextToSpeech` on a low-end frame may have
 *    no Chinese voice installed, or none at all. The same sentences can then be
 *    spoken by a different engine, or shown as a card, without rewriting what
 *    is said.
 *  - **Numbers are spelled for speech, not for reading.** "9:05" read aloud is
 *    "nine oh five", not "nine colon zero five"; a formatter that serves a
 *    screen is the wrong formatter here.
 *
 * The briefing has a fixed shape, because a morning message that changes shape
 * every day is harder to listen to than one you can tune out:
 *
 * ```
 * 早上好。今天是 12 月 5 日，星期六。
 * 上午 9 点开会。下午 3 点接孩子，共两件事。
 * ```
 *
 * Deliberately absent: the weather. Weather is a number that changes hourly and
 * a sentence cannot be cut short when it is wrong; it is better glanced at than
 * heard.
 */
object VoiceBriefing {

    /** One thing worth saying, already reduced to what speech needs. */
    data class Entry(
        val title: String,
        /** Null for an all-day item: it has no clock time to say. */
        val at: LocalTime?,
        val allDay: Boolean,
        /** "生日" / "任务" etc.; null for an ordinary event. */
        val qualifier: String? = null,
    )

    /**
     * The sentence a wall speaks on [date], given [entries] for that day.
     *
     * Returns an empty string when there is nothing to say, which the caller
     * treats as "stay silent" rather than "speak the greeting only" — a wall
     * that announces there is nothing to announce is worse than a quiet one.
     */
    fun morning(
        date: LocalDate,
        entries: List<Entry>,
        locale: Locale,
        /** "早上好" by default; callers may pass an evening greeting. */
        greeting: String? = null,
    ): String {
        if (entries.isEmpty()) return ""
        val zh = locale.language.startsWith("zh")
        val sb = StringBuilder()
        sb.append(greeting ?: if (zh) "早上好。" else "Good morning. ")
        sb.append(daySentence(date, locale))

        // All-day items first and merged: a wall does not need to name each one
        // separately at the start of the day, but it must not drop them either.
        val allDay = entries.filter { it.allDay }
        val timed = entries.filter { !it.allDay }.sortedBy { it.at ?: LocalTime.MIDNIGHT }

        if (allDay.isNotEmpty()) {
            sb.append(
                if (zh) {
                    allDay.joinToString("、") { it.qualifiedTitle(zh) } + "，全天。"
                } else {
                    "All day: " + allDay.joinToString(", ") { it.qualifiedTitle(zh) } + ". "
                },
            )
        }
        for (entry in timed) {
            sb.append(entrySentence(entry, locale))
        }
        sb.append(countSentence(entries.size, locale))
        return sb.toString().trim()
    }

    /** "今天是 12 月 5 日，星期六。" / "Today is Saturday, December 5." */
    fun daySentence(date: LocalDate, locale: Locale): String {
        val zh = locale.language.startsWith("zh")
        // FULL, not SHORT: "星期六" is what is spoken; a wall label may
        // abbreviate to "周六", but an engine reading "六" alone sounds clipped.
        val weekday = date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, locale)
        return if (zh) {
            "今天是 ${date.monthValue} 月 ${date.dayOfMonth} 日，$weekday。"
        } else {
            "Today is $weekday, ${monthName(date, locale)} ${date.dayOfMonth}. "
        }
    }

    /**
     * How a clock time is spoken.
     *
     * Round hours drop the minutes ("上午 9 点", not "上午 9 点 0 分"), because the
     * extra word is pure noise at eight in the morning. Minutes below ten are
     * spoken as a unit ("9 点 05 分") so an engine cannot read "05" as "five" in
     * a way that pauses oddly, and English uses the conventional "nine oh five"
     * rather than "nine zero five".
     */
    fun timeSentence(at: LocalTime, locale: Locale): String {
        val zh = locale.language.startsWith("zh")
        val hour24 = at.hour
        val minute = at.minute
        if (zh) {
            val period = when (hour24) {
                in 0..4 -> "凌晨"
                in 5..8 -> "早上"
                in 9..11 -> "上午"
                12 -> "中午"
                in 13..17 -> "下午"
                else -> "晚上"
            }
            val hour12 = when {
                hour24 == 0 -> 12
                hour24 <= 12 -> hour24
                else -> hour24 - 12
            }
            return if (minute == 0) {
                "$period $hour12 点"
            } else {
                "$period $hour12 点 ${minute.toString().padStart(2, '0')} 分"
            }
        }
        // 12-hour English with a spoken "oh" for the single-digit minute.
        val period = when (hour24) {
            in 0..11 -> "AM"
            else -> "PM"
        }
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 <= 12 -> hour24
            else -> hour24 - 12
        }
        return if (minute == 0) {
            "$hour12 $period"
        } else if (minute < 10) {
            "$hour12 oh $minute $period"
        } else {
            "$hour12 $minute $period"
        }
    }

    private fun countSentence(count: Int, locale: Locale): String {
        val zh = locale.language.startsWith("zh")
        return if (zh) {
            when (count) {
                1 -> "今天这件事。"
                else -> "共 $count 件事。"
            }
        } else {
            if (count == 1) "One thing today. " else "$count things today. "
        }
    }

    /**
     * An entry's title with its kind appended, for the all-day clause.
     *
     * All-day items are listed in one breath, so the qualifier has to travel with
     * the title rather than open a sentence of its own: "生日：妈妈的生日" reads
     * as one item, while four separate sentences make a morning message that is
     * mostly punctuation.
     */
    private fun Entry.qualifiedTitle(zh: Boolean): String {
        val qualifier = qualifier?.takeIf { it.isNotBlank() } ?: return title
        return if (zh) "$qualifier：$title" else "$title ($qualifier)"
    }

    /**
     * One entry as a spoken sentence, with its article.
     *
     * Kept as a method rather than inlined so the "all-day versus timed" split
     * appears once, and so a future qualifier ("生日") can be added to both
     * branches in one place.
     */
    private fun entrySentence(entry: Entry, locale: Locale): String {
        val zh = locale.language.startsWith("zh")
        val time = entry.at?.let { timeSentence(it, locale) }.orEmpty()
        val qualifier = entry.qualifier?.takeIf { it.isNotBlank() }
            ?.let { if (zh) it else "($it) " }.orEmpty()
        return if (zh) {
            "$time，$qualifier${entry.title}。"
        } else {
            "$time ${qualifier}${entry.title}. "
        }
    }

    private fun monthName(date: LocalDate, locale: Locale): String =
        date.month.getDisplayName(java.time.format.TextStyle.FULL, locale)
}
