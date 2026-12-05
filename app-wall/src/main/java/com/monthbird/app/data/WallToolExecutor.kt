package com.monthbird.app.data

import android.content.Context
import com.monthbird.app.assistant.Tools
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.ics.Occurrence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What an assistant actually reads and changes on this wall.
 *
 * The tool layer in `:core` is pure and takes this interface; everything Android
 * — the ICS repository, the settings store, the zone — is here. That split is why
 * the tool contract can be tested on a JVM and why a future host (a headless hub
 * serving an assistant) implements the same interface with the same behaviour.
 *
 * Two rules that matter more than the code:
 *
 *  - **Reads return text, formatted for a model.** A month is a short list; a
 *    minute-by-minute dump is tokens nobody reads. The formatting is stable so a
 *    model does not have to guess the shape from turn to turn.
 *  - **Writes go through [SettingsStore.setSetting], which applies the catalog's
 *    own `accepts` rule.** The assistant cannot store a value the settings page
 *    would reject, because it uses the settings page's writer. A refusal is
 *    returned as text so the model can relay the reason.
 */
class WallToolExecutor(private val context: Context) : Tools.Executor {

    private val settings = SettingsStore.get(context)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    override suspend fun listCalendars(): String = withContext(Dispatchers.IO) {
        settings.ensureCalendarsMigrated()
        val nodes = settings.calendars()
        if (nodes.isEmpty()) return@withContext "No calendars on this wall."
        buildString {
            appendLine("Calendars:")
            for (node in nodes) {
                append("- ")
                append(node.name)
                append(" (id ")
                append(node.id)
                append(if (node.onWall) ", shown on the wall" else ", not on the wall")
                appendLine(")")
            }
        }.trim()
    }

    override suspend fun readMonth(month: String?): String = withContext(Dispatchers.IO) {
        val target = parseMonth(month)
            ?: return@withContext "Could not read '$month'; give a month as YYYY-MM."
        val all = combine(target).filter { YearMonth.from(it.day) == target }
        if (all.isEmpty()) {
            return@withContext "No events in ${target.year}-${two(target.monthValue)}."
        }
        render(all)
    }

    override suspend fun readDay(date: String?): String = withContext(Dispatchers.IO) {
        val day = parseDay(date)
            ?: return@withContext "Could not read '$date'; give a day as YYYY-MM-DD."
        val all = combine(YearMonth.from(day)).filter { it.day == day }
        if (all.isEmpty()) return@withContext "Nothing on $day."
        buildString {
            appendLine("$day:")
            for (occ in all.sortedWith(compareBy({ it.allDay.not() }, { it.startInstant }))) {
                appendLine(line(occ))
            }
        }.trim()
    }

    override suspend fun settings(): String = withContext(Dispatchers.IO) {
        val values = settings.settingsFlow.first()
        // Only what a household would recognise: not `last_month`, not the
        // credentials. A model given the whole map will read a key back.
        val shown = listOf(
            "brightness" to "brightness (1-100)",
            "keep_screen_on" to "keep screen on (true/false)",
            "view_mode" to "view mode (month/week/timeline/table)",
            "skin" to "skin (classic/paper)",
            "reminders" to "reminders (true/false)",
            "screensaver" to "screensaver (true/false)",
            "screensaver_idle_min" to "screensaver idle minutes",
            "sleep_enabled" to "sleep (true/false)",
            "sleep_after_min" to "sleep after minutes",
            "language" to "language (zh/en)",
            "font_scale" to "font scale",
            "clock_24" to "24-hour clock (true/false)",
            "rotation" to "rotation (auto/0/90/180/270)",
        )
        buildString {
            appendLine("Settings:")
            for ((id, label) in shown) {
                append("- ")
                append(label)
                append(": ")
                appendLine(values[id] ?: "(default)")
            }
        }.trim()
    }

    override suspend fun setSetting(id: String, value: String): String = withContext(Dispatchers.IO) {
        // The store applies the catalog's own rule and throws when it refuses;
        // catching here turns that into a sentence the model can relay instead of
        // a failed conversation.
        try {
            settings.setSetting(id, value)
            "Set $id to \"$value\"."
        } catch (e: Exception) {
            "Refused: ${e.message ?: "the wall does not accept that value"}"
        }
    }

    /** Calendar events (on-wall only) plus scheduled tasks, for one month. */
    private suspend fun combine(month: YearMonth): List<Occurrence> {
        val visible = onWallUrls()
        val events = try {
            IcsRepository.get(context).occurrencesFor(month, zone, visible)
        } catch (e: Exception) {
            // A feed that failed to parse must not make the whole month
            // unreadable: the assistant reports what it has, and an empty month
            // is a worse answer than a partial one.
            android.util.Log.w("MonthbirdAgent", "month read failed", e)
            emptyList()
        }
        val tasks = runCatching {
            com.monthbird.app.checklist.ChecklistOccurrences.occurrencesFor(
                com.monthbird.app.lan.AndroidChecklistStore.get(context).lists(), month, zone,
            )
        }.getOrDefault(emptyList())
        return (events + tasks).sortedWith(compareBy({ it.day }, { it.startInstant }))
    }

    private fun render(all: List<Occurrence>): String = buildString {
        for (occ in all) appendLine(line(occ))
    }.trim()

    private suspend fun onWallUrls(): Set<String> {
        settings.ensureCalendarsMigrated()
        val nodes = settings.calendars()
        return nodes.filter { it.isOnWall(nodes) }.mapNotNull { it.url }.toSet()
    }

    /** One line: time (or "all day"), title, and the calendar it came from. */
    private fun line(occ: Occurrence): String = buildString {
        append("- ")
        val at = occ.startInstant?.atZone(zone)
        if (occ.allDay || at == null) {
            append("all day")
        } else {
            append(two(at.hour)).append(':').append(two(at.minute))
        }
        append("  ")
        append(occ.title)
        val kind = occ.localKind?.let { " ($it)" }.orEmpty()
        append(kind)
    }

    private fun parseMonth(raw: String?): YearMonth? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return YearMonth.now(zone)
        return runCatching { YearMonth.parse(text) }.getOrNull()
    }

    private fun parseDay(raw: String?): LocalDate? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return LocalDate.now(zone)
        return runCatching { LocalDate.parse(text) }.getOrNull()
    }

    private fun two(n: Int) = n.toString().padStart(2, '0')
}
