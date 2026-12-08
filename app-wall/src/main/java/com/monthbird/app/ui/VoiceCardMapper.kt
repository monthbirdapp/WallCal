package com.monthbird.app.ui

import com.monthbird.app.data.AssistantClient
import com.monthbird.app.data.WallToolExecutor
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/**
 * Turns what the wall actually did into what the wall actually shows.
 *
 * The model's prose is for the talk card and the speaker. Everything else —
 * the write card, the day list, the multi-day summary, the applied setting —
 * is built from the tool trace, because a card is a machine fact and a machine
 * fact must come from the machine. A model that says "I added it" when the
 * wall refused is a wording problem; a card that shows it as added is a lie.
 *
 * One round maps to ONE card, in a fixed priority: the most destructive thing
 * that happened wins. remove_event (pending confirmation) > add_event >
 * set_setting > read_day > read_month > talk. A round that both added and
 * listed shows the write, because the write is what needs a decision; the
 * reads fed the model, not the person.
 */
object VoiceCardMapper {

    /** The card, what the speaker says, and the ids the card's buttons act on. */
    data class Mapped(
        val card: MonthbirdViewModel.AssistantCard,
        val speakText: String,
        val addedEventId: String? = null,
        val pendingRemoveId: String? = null,
    )

    suspend fun map(
        question: String,
        answer: AssistantClient.Answer,
        who: String,
        executor: WallToolExecutor,
    ): Mapped {
        val calls = answer.calls

        // A refusal from the client layer (no endpoint, 401, dead network) is a
        // FAIL card, not a sentence pretending to be an answer.
        if (isServiceFailure(answer.text) && calls.isEmpty()) {
            return Mapped(
                card = MonthbirdViewModel.AssistantCard(
                    kind = MonthbirdViewModel.CardKind.FAIL,
                    tier = MonthbirdViewModel.CardTier.READ,
                    failMain = answer.text,
                    failEcho = question,
                    failNet = true,
                ),
                speakText = answer.text,
            )
        }

        // 1. remove_event: HARD tier, never executed by the loop — the card
        //    IS the confirmation, and the delete happens on the button press.
        val remove = calls.lastOrNull { it.name == "remove_event" }
        if (remove != null) {
            val id = remove.args["id"].orEmpty().trim()
            val event = executor.findLocal(id)
            return if (event != null) {
                Mapped(
                    card = MonthbirdViewModel.AssistantCard(
                        kind = MonthbirdViewModel.CardKind.CONFIRM,
                        tier = MonthbirdViewModel.CardTier.HARD,
                        fact = factLine(event.date, event.startMinute, event.allDay),
                        title = event.title,
                        attribution = "从 " + who + " 的日历删除",
                        confirmDesc = "这会从" + who + "的日历上删掉这件事",
                    ),
                    speakText = "要删除" + event.title + "吗？",
                    pendingRemoveId = event.id,
                )
            } else {
                Mapped(talkCard("没有找到这件事，可能已经被删了。"), "没有找到这件事。")
            }
        }

        // 2. add_event: the loop already ran it, so the card shows what is now
        //    true. Undo removes the same id the executor created.
        val add = calls.lastOrNull { it.name == "add_event" }
        if (add != null) {
            val already = add.result.startsWith("Already")
            if (add.result.startsWith("Refused") || add.result.startsWith("This wall")) {
                return Mapped(talkCard(add.result), add.result)
            }
            val date = runCatching { LocalDate.parse(add.args["date"]?.trim().orEmpty()) }
                .getOrNull() ?: LocalDate.now()
            val time = add.args["time"]?.trim().orEmpty()
            val title = add.args["title"]?.trim().orEmpty().ifEmpty { "(无标题)" }
            val card = MonthbirdViewModel.AssistantCard(
                kind = MonthbirdViewModel.CardKind.WRITE,
                tier = MonthbirdViewModel.CardTier.WRITE,
                fact = factLine(date, minutes(time), time.isEmpty()) +
                    if (time.isEmpty()) "" else "  " + time,
                title = title,
                meta = if (already) "已经加过了" else "提醒：事件当天可见",
                attribution = "加入 " + who + " 的日历",
                dedup = already,
            )
            return Mapped(
                card = card,
                speakText = if (already) title + "已经加过了。" else "已加好" + title + "。",
                addedEventId = ADDED_ID.find(add.result)?.groupValues?.getOrNull(1),
            )
        }

        // 3. set_setting: the write already happened through the catalog's own
        //    validator, so the card shows the applied form-A state directly.
        val set = calls.lastOrNull { it.name == "set_setting" }
        if (set != null) {
            if (!set.result.startsWith("Set")) {
                return Mapped(talkCard(set.result), set.result)
            }
            return Mapped(
                card = MonthbirdViewModel.AssistantCard(
                    kind = MonthbirdViewModel.CardKind.SET_VALUES,
                    tier = MonthbirdViewModel.CardTier.WRITE,
                    source = "设置",
                    setLabel = set.args["id"].orEmpty(),
                    newValue = set.args["value"].orEmpty(),
                    applied = true,
                ),
                speakText = set.result,
            )
        }

        // 4. read_day: the day list, or the honest empty state.
        val readDay = calls.lastOrNull { it.name == "read_day" }
        if (readDay != null) {
            val date = runCatching { LocalDate.parse(readDay.args["date"]?.trim().orEmpty()) }
                .getOrElse { LocalDate.now() }
            val entries = executor.readDayEntries(date)
            if (entries.isEmpty()) {
                val next = nextUp(executor, date)
                return Mapped(
                    card = MonthbirdViewModel.AssistantCard(
                        kind = MonthbirdViewModel.CardKind.EMPTY,
                        tier = MonthbirdViewModel.CardTier.READ,
                        attribution = who + "的日历",
                        scopeTap = true,
                        fact = factLine(date, null, false),
                        title = relative(date) + "没有安排",
                        nextUp = next,
                    ),
                    speakText = relative(date) + "没有安排。" + next,
                )
            }
            val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            var nextMarked = false
            val rows = entries.map { e ->
                val past = e.time != null && (minutes(e.time) ?: 0) < nowMin &&
                    date == LocalDate.now() && !e.isTask
                val next = !past && e.time != null && !nextMarked && date >= LocalDate.now()
                if (next) nextMarked = true
                MonthbirdViewModel.CardRow(
                    left = e.time ?: "全天",
                    main = e.title,
                    past = past,
                    next = next,
                )
            }
            return Mapped(
                card = MonthbirdViewModel.AssistantCard(
                    kind = MonthbirdViewModel.CardKind.DAYLIST,
                    tier = MonthbirdViewModel.CardTier.READ,
                    attribution = who + "的日历",
                    scopeTap = true,
                    fact = factLine(date, null, false),
                    rows = rows.take(6),
                    moreCount = (rows.size - 6).coerceAtLeast(0),
                ),
                speakText = dateSummary(date, entries),
            )
        }

        // 5. read_month: the multi-day summary, one row per day.
        val readMonth = calls.lastOrNull { it.name == "read_month" }
        if (readMonth != null) {
            val month = runCatching { YearMonth.parse(readMonth.args["month"]?.trim().orEmpty()) }
                .getOrElse { YearMonth.now() }
            val byDay = executor.readMonthEntries(month)
            if (byDay.isEmpty()) {
                return Mapped(
                    card = MonthbirdViewModel.AssistantCard(
                        kind = MonthbirdViewModel.CardKind.EMPTY,
                        tier = MonthbirdViewModel.CardTier.READ,
                        attribution = who + "的日历",
                        scopeTap = true,
                        fact = month.year.toString() + "-" + two(month.monthValue),
                        title = "这个月没有安排",
                    ),
                    speakText = "这个月没有安排。",
                )
            }
            val today = LocalDate.now()
            val upcoming = byDay.keys.filter { !it.isBefore(today) }.sorted()
            val shown = upcoming.take(4)
            val dayRows = shown.map { d ->
                val list = byDay[d].orEmpty()
                Triple(
                    weekday(d) + " " + d.format(DateTimeFormatter.ofPattern("MM-dd")),
                    list.size,
                    list.firstOrNull()?.let { (it.time ?: "全天") + " " + it.title } ?: "",
                )
            }
            return Mapped(
                card = MonthbirdViewModel.AssistantCard(
                    kind = MonthbirdViewModel.CardKind.MULTIDAY,
                    tier = MonthbirdViewModel.CardTier.READ,
                    attribution = who + "的日历",
                    scopeTap = true,
                    fact = "本月 · " + month.year + "-" + two(month.monthValue),
                    dayRows = dayRows,
                    dayMore = (upcoming.size - shown.size).coerceAtLeast(0),
                ),
                speakText = upcoming.size.toString() + " 天有安排，卡上都列着。",
            )
        }

        // 6. No tools, or only list_calendars / get_settings: a talk card, the
        //    model's own sentence, which the speaker reads verbatim.
        return Mapped(talkCard(answer.text), answer.text)
    }

    /** The talk card: text only, no fact line, no buttons. */
    private fun talkCard(text: String) = MonthbirdViewModel.AssistantCard(
        kind = MonthbirdViewModel.CardKind.TALK,
        tier = MonthbirdViewModel.CardTier.READ,
        talkText = text,
    )

    private fun isServiceFailure(text: String): Boolean =
        text.startsWith("助手服务没有响应") ||
            text.startsWith("The assistant service did not answer") ||
            text.startsWith("还没有配置助手") ||
            text.startsWith("The assistant is not set up")

    /** "2026-12-08 周二 · 今天" — the machine fact a query card leads with. */
    private fun factLine(date: LocalDate, startMinute: Int?, allDay: Boolean): String {
        val rel = when (date) {
            LocalDate.now() -> "今天"
            LocalDate.now().plusDays(1) -> "明天"
            LocalDate.now().plusDays(2) -> "后天"
            else -> ""
        }
        var line = date.toString() + " " + weekday(date)
        if (rel.isNotEmpty()) line += " · " + rel
        if (!allDay && startMinute != null) {
            line += " " + two(startMinute / 60) + ":" + two(startMinute % 60)
        }
        return line
    }

    private fun relative(date: LocalDate): String = when (date) {
        LocalDate.now() -> "今天"
        LocalDate.now().plusDays(1) -> "明天"
        LocalDate.now().plusDays(2) -> "后天"
        else -> date.toString() + " "
    }

    private fun weekday(date: LocalDate): String {
        val names = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        return names[date.dayOfWeek.value - 1]
    }

    private fun minutes(hhmm: String): Int? = runCatching {
        val p = hhmm.split(":")
        p[0].toInt() * 60 + p[1].toInt()
    }.getOrNull()

    private fun two(n: Int) = n.toString().padStart(2, '0')

    /** The next event after an empty day, phrased as the empty card's hint. */
    private suspend fun nextUp(executor: WallToolExecutor, after: LocalDate): String {
        val month = executor.readMonthEntries(YearMonth.from(after))
        val nextMonth = executor.readMonthEntries(YearMonth.from(after).plusMonths(1))
        val candidate = (month.entries + nextMonth.entries)
            .filter { it.key.isAfter(after) }
            .sortedBy { it.key }
            .firstOrNull() ?: return ""
        val first = candidate.value.firstOrNull() ?: return ""
        val when_ = if (candidate.key == after.plusDays(1)) "明天" else weekday(candidate.key)
        return "下一次是" + when_ + " " + (first.time ?: "全天") + " " + first.title
    }

    private fun dateSummary(date: LocalDate, entries: List<WallToolExecutor.DayEntry>): String {
        val count = entries.size
        val first = entries.firstOrNull { it.time != null } ?: entries.firstOrNull()
        return relative(date) + "有 " + count + " 件" +
            (first?.let { "，最近的是 " + (it.time?.let { t -> "$t " } ?: "") + it.title } ?: "") + "。"
    }

    private val ADDED_ID = Regex("""\(id ([0-9a-fA-F-]{8,})\)""")
}
