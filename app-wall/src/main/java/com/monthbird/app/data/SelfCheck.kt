package com.monthbird.app.data

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.monthbird.app.R

/**
 * What the wall can say about itself right now.
 *
 * This is the answer to a support question, gathered before the question is
 * asked. A wall on a shelf in someone's kitchen cannot run adb, and every
 * round trip of "what does it say under About?" costs a day and a reply. One
 * page, one copy button, and the conversation starts with facts.
 *
 * Three rules, each learned from a bad support thread:
 *
 *  - **Read, never ask.** Nothing here requests a permission or opens a
 *    dialog. A self-check that changes the device to inspect it is a second
 *    bug report.
 *  - **Separate "cannot" from "not allowed".** A missing speaker and a muted
 *    speaker look identical on screen and have opposite fixes; the value
 *    carries both so the reader does not guess.
 *  - **Every row has a stable key.** The key is what a log line, a test and a
 *    translation all agree on; the label is free to change.
 */
object SelfCheck {

    /** The groups a report is read in, in the order a person debugs. */
    enum class Group { DEVICE, DISPLAY, NETWORK, PERMISSIONS, STORAGE, RUNTIME, APP }

    /**
     * One line of the report.
     *
     * @param ok null when the row is a fact rather than a check; true/false
     *           when it answers "is this working?". Only the false rows are
     *           worth acting on, so the distinction has to survive into the UI.
     */
    data class Item(
        val group: Group,
        val key: String,
        val label: String,
        val value: String,
        val ok: Boolean? = null,
    )

    /**
     * Everything the wall knows about itself.
     *
     * @param role the current role string; a wall and a phone report the same
     *             hardware but answer different questions about it.
     */
    fun report(context: Context, role: String?, displayZoneId: String = ""): List<Item> {
        val app = context.applicationContext
        val out = mutableListOf<Item>()

        // ---- device ---------------------------------------------------------
        val tier = DeviceProfile.tier(app)
        out += Item(
            Group.DEVICE, "model",
            app.getString(R.string.selfcheck_model),
            "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        )
        out += Item(
            Group.DEVICE, "android",
            app.getString(R.string.selfcheck_android),
            "${Build.VERSION.RELEASE ?: "?"} (SDK ${Build.VERSION.SDK_INT})",
        )
        out += Item(
            Group.DEVICE, "cpu",
            app.getString(R.string.selfcheck_cpu),
            app.getString(
                R.string.selfcheck_cpu_value,
                Runtime.getRuntime().availableProcessors(),
                Build.SUPPORTED_ABIS.firstOrNull() ?: "?",
            ),
        )
        out += Item(
            Group.DEVICE, "ram",
            app.getString(R.string.selfcheck_ram),
            app.getString(R.string.selfcheck_ram_value, totalRamMb(app)),
        )
        out += Item(
            Group.DEVICE, "tier",
            app.getString(R.string.selfcheck_tier),
            tier.name,
        )

        // ---- display --------------------------------------------------------
        val config = app.resources.configuration
        out += Item(
            Group.DISPLAY, "screen",
            app.getString(R.string.selfcheck_screen),
            app.getString(
                R.string.selfcheck_screen_value,
                config.screenWidthDp,
                config.screenHeightDp,
                config.densityDpi,
            ),
        )
        out += Item(
            Group.DISPLAY, "orientation",
            app.getString(R.string.selfcheck_orientation),
            app.getString(R.string.selfcheck_orientation_value, config.orientation),
        )

        // ---- network --------------------------------------------------------
        // Queried live rather than read from the observed state: the observer
        // only starts when the status bar composes, and this page can be the
        // first thing opened after a reinstall. Reading the cache there said
        // "offline" about a panel with a working connection.
        val net = Connectivity.readNow(app)
        out += Item(
            Group.NETWORK, "online",
            app.getString(R.string.selfcheck_online),
            app.getString(if (net.online) R.string.yes else R.string.no),
            ok = net.online,
        )
        if (net.online) {
            out += Item(
                Group.NETWORK, "wifi",
                app.getString(R.string.selfcheck_wifi),
                app.getString(if (net.wifi) R.string.yes else R.string.no),
            )
        }
        val address = runCatching {
            com.monthbird.app.control.localLanAddress()
        }.getOrNull()
        out += Item(
            Group.NETWORK, "lan_address",
            app.getString(R.string.selfcheck_lan_address),
            address ?: app.getString(R.string.selfcheck_none),
            ok = address != null,
        )

        // ---- permissions ----------------------------------------------------
        // A wall that reminds nobody because a permission was never granted is
        // indistinguishable, from the couch, from a wall with no reminders.
        out += Item(
            Group.PERMISSIONS, "notifications",
            app.getString(R.string.selfcheck_notifications),
            permissionText(app) {
                NotificationManagerCompat.from(app).areNotificationsEnabled()
            },
            ok = NotificationManagerCompat.from(app).areNotificationsEnabled(),
        )
        out += Item(
            Group.PERMISSIONS, "exact_alarm",
            app.getString(R.string.selfcheck_exact_alarm),
            exactAlarmText(app),
            ok = canScheduleExactAlarms(app),
        )
        // API 34 restricts USE_FULL_SCREEN_INTENT to alarm and call apps by
        // default. Without the grant the alert still posts, but it cannot take
        // the screen from a background process — which on a dark wall means the
        // reminder is invisible. Reported here because that failure is silent.
        out += Item(
            Group.PERMISSIONS, "fullscreen_intent",
            app.getString(R.string.selfcheck_fullscreen_intent),
            fullScreenIntentText(app),
            ok = canUseFullScreenIntent(app),
        )

        // ---- storage --------------------------------------------------------
        val files = app.filesDir
        out += Item(
            Group.STORAGE, "free_space",
            app.getString(R.string.selfcheck_free_space),
            app.getString(
                R.string.selfcheck_free_space_value,
                files.usableSpace / (1024L * 1024L),
                files.totalSpace / (1024L * 1024L),
            ),
            // Photo screensavers fill this quietly; a megabyte of headroom is
            // already a wall that will lose a photo write.
            ok = files.usableSpace > 16L * 1024 * 1024,
        )

        // ---- runtime --------------------------------------------------------
        val rt = Runtime.getRuntime()
        val heapUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val heapMaxMb = rt.maxMemory() / (1024 * 1024)
        out += Item(
            Group.RUNTIME, "heap",
            app.getString(R.string.selfcheck_heap),
            app.getString(R.string.selfcheck_heap_value, heapUsedMb, heapMaxMb),
        )
        out += Item(
            Group.RUNTIME, "uptime",
            app.getString(R.string.selfcheck_uptime),
            uptimeText(SystemClock.elapsedRealtime()),
        )
        val crash = runCatching { com.monthbird.app.data.CrashReporter.latest(app) }.getOrNull()
        out += Item(
            Group.RUNTIME, "last_crash",
            app.getString(R.string.selfcheck_last_crash),
            if (crash != null) app.getString(R.string.yes) else app.getString(R.string.no),
            // Not a failure: a crash that was recorded is a crash the app
            // survived and can report.
            ok = null,
        )

        // ---- app ------------------------------------------------------------
        val (name, code) = version(app)
        out += Item(
            Group.APP, "version",
            app.getString(R.string.selfcheck_version),
            "$name ($code)",
        )
        out += Item(
            Group.APP, "role",
            app.getString(R.string.selfcheck_role),
            role ?: app.getString(R.string.selfcheck_unset),
        )
        out += Item(
            Group.APP, "locale",
            app.getString(R.string.selfcheck_locale),
            java.util.Locale.getDefault().toLanguageTag(),
        )
        out += Item(
            Group.APP, "timezone",
            app.getString(R.string.selfcheck_timezone),
            // The display zone, not the device zone: a wall whose clock was set
            // by hand or by the network is showing that zone, and reporting the
            // system's instead makes the page contradict the clock at the top of
            // the wall — the one thing a diagnostic must never do. The caller
            // passes the zone it is actually drawing; blank means the wall
            // follows the device.
            displayZoneId.trim().ifEmpty { java.time.ZoneId.systemDefault().id },
        )
        return out
    }

    /**
     * The report as plain text for a clipboard.
     *
     * Grouped and labelled in the same order as the page, because the person
     * pasting it into an email is often reading the page at the same time, and
     * two different orders makes them hunt for the line they meant.
     */
    fun toText(context: Context, items: List<Item>): String {
        val header = context.getString(R.string.selfcheck_copy_header)
        val body = grouped(items).joinToString("\n\n") { (group, rows) ->
            groupTitle(context, group) + "\n" + rows.joinToString("\n") { "  ${it.label}: ${it.value}" }
        }
        return header + "\n\n" + body
    }

    /**
     * The rows bucketed by group, in [Group]'s declaration order, with empty
     * groups dropped.
     *
     * Pure and separate from [toText] because the ordering is a promise: the
     * page and the copied report must read the same way round, and the only way
     * to keep two renderings agreeing is to have one function decide the order.
     */
    internal fun grouped(items: List<Item>): List<Pair<Group, List<Item>>> =
        Group.entries.mapNotNull { group ->
            val rows = items.filter { it.group == group }
            if (rows.isEmpty()) null else group to rows
        }

    private fun groupTitle(context: Context, group: Group): String = context.getString(
        when (group) {
            Group.DEVICE -> R.string.selfcheck_group_device
            Group.DISPLAY -> R.string.selfcheck_group_display
            Group.NETWORK -> R.string.selfcheck_group_network
            Group.PERMISSIONS -> R.string.selfcheck_group_permissions
            Group.STORAGE -> R.string.selfcheck_group_storage
            Group.RUNTIME -> R.string.selfcheck_group_runtime
            Group.APP -> R.string.selfcheck_group_app
        }
    )

    // ---- probes -------------------------------------------------------------

    /** Version name and code, matching what the About page prints. */
    fun version(context: Context): Pair<String, Long> = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        val name = info.versionName ?: ""
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
        name to code
    }.getOrDefault("" to 0L)

    /**
     * Whether exact alarms are permitted.
     *
     * Below 31 there is no restriction; from 31 it is a special access the user
     * can withdraw, and a reminder that silently becomes inexact is exactly the
     * kind of bug that only shows up as "it rings late sometimes".
     */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        return runCatching { alarm.canScheduleExactAlarms() }.getOrDefault(false)
    }

    private fun exactAlarmText(context: Context): String {
        if (Build.VERSION.SDK_INT < 31) return context.getString(R.string.selfcheck_not_required)
        return context.getString(
            if (canScheduleExactAlarms(context)) R.string.selfcheck_granted
            else R.string.selfcheck_denied
        )
    }

    /**
     * POST_NOTIFICATIONS, which is a runtime grant from 33.
     *
     * Reported separately from "are notifications enabled" because a revoked
     * permission and a muted channel both stop a reminder and are fixed in
     * different screens.
     */
    private fun permissionText(context: Context, enabled: () -> Boolean): String {
        if (Build.VERSION.SDK_INT < 33) {
            return if (enabled()) context.getString(R.string.selfcheck_granted)
            else context.getString(R.string.selfcheck_denied)
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        return context.getString(
            if (granted) R.string.selfcheck_granted else R.string.selfcheck_denied
        )
    }

    /**
     * Whether a notification may still bring the wall to the front.
     *
     * True below API 34 without asking: the restriction is new there. From 34 it
     * is a per-app toggle the household grants in system settings, and the
     * default is "no" for anything that is not an alarm or calling app — which a
     * calendar claiming to be neither is, whatever it actually behaves like.
     */
    private fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
            ?: return false
        return runCatching { manager.canUseFullScreenIntent() }.getOrDefault(false)
    }

    private fun fullScreenIntentText(context: Context): String = context.getString(
        if (canUseFullScreenIntent(context)) R.string.selfcheck_granted
        else R.string.selfcheck_denied
    )

    private fun totalRamMb(context: Context): Int = runCatching {
        java.io.File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemTotal:") }
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.getOrNull(1)
                ?.toLong()
                ?.div(1024)
                ?.toInt()
        }
    }.getOrNull() ?: 0

    /**
     * Uptime as days and hours.
     *
     * A wall that has been up for minutes has just rebooted, which explains a
     * surprising number of "it forgot my pairing" reports — so the number is
     * worth reading rather than rounding to "a while".
     *
     * Internal, not private, so a unit test can pin the unit boundaries without
     * a device whose uptime happens to land on one.
     */
    internal fun uptimeText(millis: Long): String {
        val seconds = millis / 1000
        val days = seconds / 86_400
        val hours = (seconds % 86_400) / 3_600
        val minutes = (seconds % 3_600) / 60
        return when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${minutes}m"
            else -> "${minutes}m"
        }
    }
}
