package com.monthbird.app.data

import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.lan.AndroidChecklistStore

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.monthbird.app.R
import com.monthbird.app.ics.Occurrence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Turns VALARM lead times into exact alarms + heads-up notifications for the
 * next ~48h of occurrences. Everything is re-derived from the cached ICS on
 * each (re)schedule — no reminder state to keep consistent.
 */
object ReminderScheduler {

    const val CHANNEL_ID = "reminders"
    private const val MIDNIGHT_REQUEST_CODE = 1
    private const val MAX_LEAD_DAYS = 2L // schedule today + tomorrow

    fun onAppEvent(context: Context) {
        // Called on app start, after refresh, after boot, and at midnight.
        CoroutineScope(Dispatchers.Default).launch {
            reschedule(context.applicationContext)
        }
    }

    /** Cancels everything, then schedules tomorrow's midnight refresh plus due reminders. */
    suspend fun reschedule(context: Context) {
        val settings = SettingsStore.get(context)
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.cancel(midnightPendingIntent(context))

        if (!settings.remindersFlow.first()) return

        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val repo = IcsRepository.get(context)
        val month = LocalDate.now(zone).plusDays(MAX_LEAD_DAYS).let { java.time.YearMonth.from(it) }
        // A private calendar must not ring on the shared wall: its reminders
        // would leak the title to everyone in the room.
        settings.ensureCalendarsMigrated()
        val nodes = settings.calendars()
        val onWallUrls = nodes.filter { it.isOnWall(nodes) }.mapNotNull { it.url }.toSet()
        val due = repo.occurrencesFor(month, zone, onWallUrls).filter { occ ->
            val start = occ.startInstant ?: return@filter false
            occ.reminderMinutes.isNotEmpty() &&
                start.minusSeconds((occ.reminderMinutes.max() * 60L)) > now.minus(java.time.Duration.ofHours(1))
        }
        for (occ in due) scheduleReminder(context, alarm, occ)
        scheduleChecklistReminders(context, alarm, zone, now)
        scheduleMidnightRefresh(context, alarm, zone)
        // The briefing is a separate alarm with its own hour, but it is re-armed
        // here: one place that decides "what should the wall do next" is easier
        // to keep correct than two, and a missed boot-time re-arm is how a
        // daily alarm silently stops after a reboot.
        VoiceBriefingScheduler.reschedule(context)
    }

    /**
     * Reminders for checklisted tasks.
     *
     * A task's reminder is an absolute wall-clock time on its due day ("08:00
     * remind me to put the bins out"), not a lead before a slot — which is why
     * it comes from the checklist store rather than from an occurrence. It is
     * the same alarm plumbing; only the source of "when" differs.
     *
     * Which ones to arm, and the rules behind that, live in
     * [com.monthbird.app.checklist.ChecklistReminders] so they can be tested
     * without an AlarmManager.
     */
    private suspend fun scheduleChecklistReminders(
        context: Context,
        alarm: AlarmManager,
        zone: ZoneId,
        now: Instant,
    ) {
        val lists = runCatching {
            AndroidChecklistStore.get(context).lists()
        }.getOrDefault(emptyList())

        for (due in com.monthbird.app.checklist.ChecklistReminders.due(
            lists, now, zone, MAX_LEAD_DAYS,
        )) {
            val intent = Intent(context, ReminderReceiver::class.java).apply {
                action = "com.monthbird.app.TASK_REMINDER"
                putExtra("title", due.title)
                putExtra("start_at", due.fireAt.toEpochMilli())
                // How many lines are still unticked, so the notification
                // answers "how much is left" without opening the wall.
                putExtra("left", due.remaining)
                putExtra("key", due.key)
            }
            val pending = PendingIntent.getBroadcast(
                context, due.key.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
            runCatching {
                if (canExact) {
                    alarm.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, due.fireAt.toEpochMilli(), pending,
                    )
                } else {
                    alarm.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, due.fireAt.toEpochMilli(), pending,
                    )
                }
            }.onFailure {
                android.util.Log.w("Monthbird", "task reminder rejected", it)
            }
        }
    }

    /** One alarm per VALARM lead — multiple reminders per event are supported. */
    private fun scheduleReminder(context: Context, alarm: AlarmManager, occ: Occurrence) {
        val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
        for (lead in occ.reminderMinutes) {
            val fireAt = occ.startInstant!!.minusSeconds(lead * 60L)
            if (fireAt <= Instant.now()) continue
            val pending = reminderPendingIntent(context, occ, fireAt, lead)
            runCatching {
                if (canExact) {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt.toEpochMilli(), pending)
                } else {
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt.toEpochMilli(), pending)
                }
            }.onFailure {
                android.util.Log.w("Monthbird", "reminder alarm rejected", it)
            }
        }
    }

    private fun scheduleMidnightRefresh(context: Context, alarm: AlarmManager, zone: ZoneId) {
        val nextMidnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant()
        val pending = midnightPendingIntent(context)
        // SCHEDULE_EXACT_ALARM is a special grant on API 31+; degrade to inexact
        // (in-window) instead of crashing when the user hasn't allowed it.
        val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, nextMidnight.toEpochMilli(), pending,
                )
            } else {
                alarm.setWindow(
                    AlarmManager.RTC_WAKEUP, nextMidnight.toEpochMilli(), 10 * 60 * 1000L, pending,
                )
            }
        }.onFailure { android.util.Log.w("Monthbird", "midnight alarm rejected", it) }
    }

    private fun reminderPendingIntent(context: Context, occ: Occurrence, fireAt: Instant, lead: Int): PendingIntent {
        val start = occ.startInstant!!
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = "com.monthbird.app.REMINDER"
            putExtra("title", occ.title)
            putExtra("start_at", start.toEpochMilli())
            putExtra("lead", lead)
            putExtra("key", "$lead|${occ.uid}|${occ.day}|${start.epochSecond}")
        }
        val requestCode = (lead.toString() + occ.uid + occ.day + start.epochSecond).hashCode()
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun midnightPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = "com.monthbird.app.RESCHEDULE"
        }
        return PendingIntent.getBroadcast(
            context, MIDNIGHT_REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun ensureChannel(context: Context) {
        // Channels arrived in API 26. Below that the compat builder posts on
        // the default channel and there is nothing to create.
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        manager.createNotificationChannel(channel)
    }
}

/** Fires the heads-up notification, and re-schedules at midnight. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "com.monthbird.app.RESCHEDULE" -> {
                ReminderScheduler.onAppEvent(context)
                return
            }
            // A checklisted task, not a calendar event: the same notification,
            // different text. A task is a thing to do rather than attend, so it
            // says what is left rather than when it starts.
            "com.monthbird.app.TASK_REMINDER" -> {
                post(context, intent, isTask = true)
                return
            }
        }
        post(context, intent, isTask = false)
    }

    private fun post(context: Context, intent: Intent, isTask: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        ReminderScheduler.ensureChannel(context)
        val title = intent.getStringExtra("title") ?: return
        val startAt = intent.getLongExtra("start_at", 0L)
        val lead = intent.getIntExtra("lead", 0)
        val time = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            .format(LocalDateTime.ofInstant(Instant.ofEpochMilli(startAt), ZoneId.systemDefault()))
        val text = when {
            isTask -> {
                // "3 left" is more useful on a notification than the title
                // repeated: it is the one thing the wall knows and the phone
                // does not.
                val left = intent.getIntExtra("left", -1)
                if (left > 0) {
                    context.getString(R.string.reminder_task_text, left)
                } else {
                    time
                }
            }
            lead > 0 -> context.getString(R.string.reminder_text_min, time, lead)
            else -> time
        }
        // Tapping the notification opens the app on the wall unit.
        val openApp = android.app.PendingIntent.getActivity(
            context,
            startAt.toInt(),
            android.content.Intent()
                .setClassName(context, "com.monthbird.app.MainActivity")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_event)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        // notify is wrapped because a revoked permission on a vendor ROM
        // throws rather than returning quietly, and a reminder failing to post
        // is not a reason to kill the receiver.
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(context)
                .notify(startAt.toInt(), notification)
        }.onFailure { android.util.Log.w("Monthbird", "reminder notify failed", it) }
    }
}
