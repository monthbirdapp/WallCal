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

    /**
     * The one notification id an alert uses.
     *
     * Fixed, not per-event: a wall shows one alert at a time, and the panel has
     * to be able to remove the shade entry when the household answers it there.
     * A per-event id would work until a second alert arrived while the first was
     * still unanswered, and then the cancel would target the wrong one.
     *
     * Public because the notification is cancelled from the alert's own dismiss
     * path in the receiver, which is a different class in the same file.
     */
    const val ALERT_NOTIFICATION_ID = 0x4D42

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

    /**
     * Shows the full-screen alert, when the household asked for one.
     *
     * Returns the alert's key when an alert is now ringing, so the caller can
     * attach a full-screen intent to the same notification. Null means "no
     * takeover", and the notification alone is posted.
     *
     * Read synchronously here because this runs in a broadcast receiver, which
     * cannot suspend. That is acceptable only because the setting is one boolean
     * in a preferences map the app already holds in memory; a `goAsync` for one
     * flag would cost more than it saves.
     *
     * The alert is *in addition to* the notification, never instead of it: a
     * panel with notifications turned off still has a screen, and a phone paired
     * to a wall that is currently showing settings still deserves the shade.
     */
    fun ringIfFullscreen(context: Context, intent: Intent, title: String, isTask: Boolean): String? {
        val store = SettingsStore.get(context)
        // Wall only. The same APK runs as a phone controller, and covering a
        // phone's screen while its owner is doing something else is not a
        // reminder — that is the notification's job.
        val wall = runCatching {
            kotlinx.coroutines.runBlocking { store.roleFlow.first() } ==
                com.monthbird.app.MonthbirdApp.ROLE_WALL
        }.getOrDefault(false)
        if (!wall) return null
        if (!runCatching { kotlinx.coroutines.runBlocking { store.fullscreenAlarmFlow.first() } }
                .getOrDefault(false)
        ) return null

        val startAt = intent.getLongExtra("start_at", 0L)
        val source = if (isTask) "task" else "event"
        val start = Instant.ofEpochMilli(startAt)
        val key = intent.getStringExtra("key")?.takeIf { it.isNotBlank() }
            ?: com.monthbird.app.alarm.AlertSequence.key(title, start, source)

        val ring = com.monthbird.app.alarm.AlertSequence.Ring(
            key = key,
            title = title,
            at = Instant.now(),
            repeat = intent.getIntExtra("repeat", 0),
        )
        AlertCenter.ring(ring)
        armRepeat(context, ring, title, repeatMinutes(context), isTask)
        return key
    }

    /**
     * The repeat interval in minutes, read synchronously.
     *
     * A receiver cannot suspend, and this is one integer from a preferences map
     * the app already holds; a `goAsync` for it would cost more than it saves.
     * Zero is a legitimate value and means "ring once".
     */
    private fun repeatMinutes(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            SettingsStore.get(context).alarmRepeatMinFlow.first()
        }
    }.getOrDefault(0)

    /**
     * Arms the next ring of an alert nobody has acknowledged.
     *
     * Cancelled implicitly rather than explicitly: the repeat checks
     * [AlertCenter.isActive] when it fires, so a dismissal between now and then
     * makes it a no-op without needing the original PendingIntent to cancel.
     */
    fun armRepeat(
        context: Context,
        ring: com.monthbird.app.alarm.AlertSequence.Ring,
        title: String,
        minutes: Int,
        isTask: Boolean,
    ) {
        val next = com.monthbird.app.alarm.AlertSequence.nextRepeat(ring, minutes) ?: return
        armAt(context, ring, title, isTask, next, repeat = ring.repeat + 1)
    }

    /**
     * Snoozes the ringing alert: closes the overlay and arms one ring at
     * [minutes] from now.
     *
     * The snoozed ring is a *ring*, not a repeat — it fires once at its time and
     * then its own repeats start counting from zero. That is what a person means
     * by "ten more minutes", and it keeps the repeat cap meaning "how many times
     * this one alert insisted" rather than "how many times in total".
     */
    fun snooze(context: Context, minutes: Int) {
        val current = AlertCenter.active.value ?: return
        val ring = AlertCenter.snooze(Instant.now(), minutes) ?: return
        // The shade entry belongs to the alert that was just answered; the next
        // ring posts its own. Leaving it up for the snooze interval would show
        // an alert the wall is no longer ringing.
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(context)
                .cancel(ALERT_NOTIFICATION_ID)
        }
        armAt(context, ring, current.title, AlertCenter.isTask(current.key), ring.at, repeat = 0)
    }

    /**
     * Arms one ring at an absolute time.
     *
     * `repeat` travels in the intent so the fired ring knows its place in the
     * sequence: a snoozed ring arrives as repeat 0 and may repeat, a fifth
     * repeat arrives as 5 and stops.
     */
    private fun armAt(
        context: Context,
        ring: com.monthbird.app.alarm.AlertSequence.Ring,
        title: String,
        isTask: Boolean,
        at: Instant,
        repeat: Int,
    ) {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = "com.monthbird.app.ALERT_REPEAT"
            putExtra("key", ring.key)
            putExtra("title", title)
            putExtra("repeat", repeat)
            putExtra("is_task", isTask)
            // Carried so the fired alert reboots the same key: a snoozed ring
            // must still be droppable by a dismissal.
            putExtra("start_at", ring.at.toEpochMilli())
        }
        val pending = PendingIntent.getBroadcast(
            context,
            // Unique per ring, so successive repeats do not overwrite each other
            // while the previous one is still pending.
            ("ring|${ring.key}|$repeat|${at.epochSecond}").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
            } else {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
            }
        }.onFailure { android.util.Log.w("Monthbird", "alert ring rejected", it) }
    }

    /**
     * Answers the ringing alert: stops it and removes its notification.
     *
     * One entry point rather than two calls from the UI, because the two halves
     * must not drift — an alert cleared from `AlertCenter` but whose notification
     * stays posted reads, from the couch, as a reminder the wall is ignoring.
     */
    fun dismiss(context: Context) {
        if (AlertCenter.active.value == null) return
        AlertCenter.dismiss()
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(context)
                .cancel(ALERT_NOTIFICATION_ID)
        }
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
            // A repeat armed by the full-screen alert. If the alert was
            // dismissed while this was in flight, its key is no longer active
            // and the ring is dropped — which is why dismiss needs no alarm
            // cancellation to be correct.
            "com.monthbird.app.ALERT_REPEAT" -> {
                val key = intent.getStringExtra("key") ?: return
                if (!AlertCenter.isActive(key)) return
                post(context, intent, isTask = intent.getBooleanExtra("is_task", false))
                return
            }
        }
        post(context, intent, isTask = false)
    }

    private fun post(context: Context, intent: Intent, isTask: Boolean) {
        val title = intent.getStringExtra("title") ?: return
        // The full-screen alert and the notification answer different rooms:
        // the panel shows the event to whoever walks past, and the notification
        // exists for a phone paired to the same wall. Posting both is not
        // duplication — a wall with notifications switched off must still ring.
        val alertKey = ReminderScheduler.ringIfFullscreen(context, intent, title, isTask)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        ReminderScheduler.ensureChannel(context)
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
        // Tapping either the notification or the alert opens the wall. The
        // composition shows the reminder because `AlertCenter` still holds it —
        // and when the process was killed, this same receiver has just rung it
        // again before the notification was posted, so the fresh process has it
        // too. Nothing has to travel in the intent; carrying the alert in extras
        // would let a tap on an old shade entry resurrect a reminder that was
        // already answered.
        val openApp = android.app.PendingIntent.getActivity(
            context,
            startAt.toInt(),
            android.content.Intent()
                .setClassName(context, "com.monthbird.app.MainActivity")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_event)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // An alert that rings until someone answers must not be swiped away
            // by a passing finger: the shade entry is the phone's copy of the
            // same reminder, and clearing it silently would leave the wall
            // insisting with nothing to cancel it from. A plain notification
            // (no takeover) is still auto-cancelled — it is informational.
            .setAutoCancel(alertKey == null)
            .setOngoing(alertKey != null)
        if (alertKey != null) {
            // The sanctioned way to reach the foreground from a background
            // broadcast. `startActivity` from a receiver is blocked from Android
            // 10 and, more importantly, is the wrong mechanism: a full-screen
            // intent is a *notification* that the system is allowed to escalate
            // while the device is locked or the screen is off, which is exactly
            // an alarm.
            builder.setFullScreenIntent(openApp, true)
        }
        val notification = builder.build()
        // notify is wrapped because a revoked permission on a vendor ROM
        // throws rather than returning quietly, and a reminder failing to post
        // is not a reason to kill the receiver.
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(context)
                .notify(
                    // An alert gets one fixed id, because only one can be up at
                    // a time and the wall must be able to cancel it when the
                    // household answers on the panel. A plain notification keeps
                    // a per-event id so several can coexist.
                    if (alertKey != null) ReminderScheduler.ALERT_NOTIFICATION_ID
                    else startAt.toInt(),
                    notification,
                )
        }.onFailure { android.util.Log.w("Monthbird", "reminder notify failed", it) }
    }
}
