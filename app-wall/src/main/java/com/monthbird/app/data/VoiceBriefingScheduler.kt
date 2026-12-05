package com.monthbird.app.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.monthbird.app.checklist.ChecklistOccurrences
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.speech.SpeechKit
import com.monthbird.app.voice.VoiceBriefing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/**
 * Speaks a briefing once a day, at an hour the household chose.
 *
 * The scheduling half is deliberately nearly identical to [ReminderScheduler]'s
 * midnight alarm — same exact-alarm fallback, same re-arm-from-scratch model —
 * because a second, "cleverer" alarm path is a second place for the wall to stop
 * talking after a reboot. What is genuinely different is what gets said, and that
 * lives in `VoiceBriefing` in `:core`, where it can be tested without a device.
 *
 * Decisions worth stating:
 *
 *  - **The briefing is computed when it fires, not when it is armed.** A
 *    household can add an event at 06:50 and still hear it at 07:00; arming with
 *    a pre-built sentence would speak yesterday's schedule.
 *  - **Only on-wall calendars.** A private calendar read aloud in the kitchen is
 *    the same leak as ringing its reminder — the rule already exists for
 *    notifications and applies here unchanged.
 *  - **No briefing if nothing is on.** A wall that announces "nothing today"
 *    every morning trains people to ignore it, and then the one morning that
 *    matters is missed too.
 *  - **Talking is best-effort.** If no engine is configured, or the network is
 *    down for a remote provider, this logs and returns; it never blocks the
 *    calendar, which is the one thing the wall must always do.
 */
object VoiceBriefingScheduler {

    private const val REQUEST_CODE = 2
    private const val ACTION_FIRE = "com.monthbird.app.VOICE_BRIEFING"

    /** Re-arms tomorrow's briefing; called with the midnight reschedule. */
    suspend fun reschedule(context: Context) {
        val settings = SettingsStore.get(context)
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.cancel(pending(context))
        if (!settings.voiceBriefingFlow.first()) return
        applyNext(alarm, context, settings.voiceHourFlow.first())
    }

    /**
     * Arms the next occurrence of [hour], always in the future.
     *
     * A wall that was asleep at 07:00 must not fire the alarm the moment it wakes
     * and then again at 07:00; "tomorrow at the same time" is the only sensible
     * interpretation, and `atZone` handles a DST jump properly where a +86400000
     * millisecond offset would not.
     */
    private fun applyNext(alarm: AlarmManager, context: Context, hour: Int) {
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        var fire = LocalDate.now(zone).atTime(LocalTime.of(hour, 0)).atZone(zone).toInstant()
        if (!fire.isAfter(now)) fire = fire.plusSeconds(86_400)
        val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, fire.toEpochMilli(), pending(context),
                )
            } else {
                // Inexact by up to ten minutes: a spoken briefing does not need
                // second accuracy, and the special grant is not worth asking for
                // on a panel that may refuse it.
                alarm.setWindow(
                    AlarmManager.RTC_WAKEUP, fire.toEpochMilli(), 10 * 60 * 1000L, pending(context),
                )
            }
        }.onFailure { android.util.Log.w("Monthbird", "voice briefing alarm rejected", it) }
    }

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, VoiceBriefingReceiver::class.java).setAction(ACTION_FIRE)
        return PendingIntent.getBroadcast(
            context, REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Composes and speaks today's briefing.
     *
     * [preview] is the settings page's "hear it now": it builds the same sentence
     * from the same entries, so what a person checks is what they will get. The
     * only difference is that a preview speaks even on an empty day, with a
     * sample entry, because the point of the button is to test the *voice*.
     */
    suspend fun speakNow(context: Context, preview: Boolean = false) {
        val settings = SettingsStore.get(context)
        if (!preview && !settings.voiceBriefingFlow.first()) return

        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val locale = Locale.getDefault()
        val includeTasks = settings.voiceIncludeTasksFlow.first()

        val entries = withContext(Dispatchers.IO) {
            collectEntries(context, settings, today, zone, includeTasks)
        }
        val text = if (preview && entries.isEmpty()) {
            // The sample is deliberately a sentence with a time and a title, so
            // it exercises the pacing, the number reading and the punctuation
            // rather than testing the voice on "早上好" alone.
            VoiceBriefing.morning(
                today,
                listOf(
                    VoiceBriefing.Entry("这是一段试听", LocalTime.of(9, 0), allDay = false),
                    VoiceBriefing.Entry("今天的安排", null, allDay = true),
                ),
                locale,
            )
        } else {
            VoiceBriefing.morning(today, entries, locale)
        }
        if (text.isBlank()) return

        val kit = SpeechKit(
            context = context,
            preference = SpeechKit.preferenceOf(settings.voiceProviderFlow.first()),
            remoteEndpoint = settings.voiceRemoteEndpointFlow.first(),
            remoteKey = settings.voiceRemoteKeyFlow.first(),
        )
        try {
            kit.prepare(locale)
            kit.speak(text, locale)
            // Give the engine a moment to start before tearing the player down.
            // The alternative — holding the kit alive until completion — would
            // mean a wall that keeps a speech engine bound all day for one
            // sentence in the morning.
            if (kit.activeProvider() == SpeechKit.Preference.REMOTE) {
                kotlinx.coroutines.delay(20_000)
            }
        } finally {
            kit.shutdown()
        }
    }

    /**
     * Today's events and (optionally) tasks, reduced to what speech needs.
     *
     * Visibility is filtered exactly as `ReminderScheduler` filters it: a private
     * calendar must not be read aloud in a shared room.
     */
    private suspend fun collectEntries(
        context: Context,
        settings: SettingsStore,
        today: LocalDate,
        zone: ZoneId,
        includeTasks: Boolean,
    ): List<VoiceBriefing.Entry> {
        val out = ArrayList<VoiceBriefing.Entry>()

        runCatching {
            settings.ensureCalendarsMigrated()
            val nodes = settings.calendars()
            val onWallUrls = nodes.filter { it.isOnWall(nodes) }.mapNotNull { it.url }.toSet()
            val repo = IcsRepository.get(context)
            val occurrences = repo.occurrencesFor(YearMonth.from(today), zone, onWallUrls)
            occurrences.filter { it.day == today }.forEach { occ ->
                out.add(occ.toVoiceEntry(zone))
            }
        }.onFailure {
            android.util.Log.w("Monthbird", "voice: events unavailable", it)
        }

        if (includeTasks) {
            runCatching {
                val lists = com.monthbird.app.lan.AndroidChecklistStore.get(context).lists()
                // A list counts as a task only when it has a due day; a plain
                // checklist has nothing to announce at 7 a.m.
                val tasks = ChecklistOccurrences.occurrencesFor(
                    lists, YearMonth.from(today), zone,
                )
                tasks.filter { it.day == today }.forEach { occ ->
                    out.add(occ.toVoiceEntry(zone))
                }
            }.onFailure {
                android.util.Log.w("Monthbird", "voice: tasks unavailable", it)
            }
        }
        return out
    }

    /**
     * One occurrence as a spoken entry.
     *
     * All-day is decided by the occurrence's own flag rather than by a null
     * instant: a task with a due day but no slot is all-day even though its
     * occurrence carries a start.
     */
    private fun Occurrence.toVoiceEntry(zone: ZoneId): VoiceBriefing.Entry {
        val at = startInstant?.atZone(zone)?.toLocalTime()
        val allDay = allDay || at == null
        return VoiceBriefing.Entry(
            title = title,
            at = if (allDay) null else at,
            allDay = allDay,
            qualifier = when (localKind) {
                "birthday" -> "生日"
                "anniversary" -> "纪念日"
                "task" -> "任务"
                else -> null
            },
        )
    }
}

/** Fires the briefing, then re-arms tomorrow's. */
class VoiceBriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.monthbird.app.VOICE_BRIEFING") return
        val app = context.applicationContext
        // A broadcast receiver must return quickly; speech and the two ICS reads
        // behind it are neither quick nor something to hold the main thread for.
        // `goAsync` keeps the process alive until the work finishes.
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try {
                VoiceBriefingScheduler.speakNow(app)
            } finally {
                // Re-arm for tomorrow regardless of whether speech worked: a
                // missing engine today must not cancel the briefing for good.
                runCatching { VoiceBriefingScheduler.reschedule(app) }
                pending.finish()
            }
        }
    }
}
