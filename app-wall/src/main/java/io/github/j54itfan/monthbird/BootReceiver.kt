package io.github.monthbirdapp.monthbird

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Power-on autostart: the wall unit comes up as the calendar after boot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        // AlarmManager registrations do not survive power-off.
        io.github.monthbirdapp.monthbird.data.ReminderScheduler.onAppEvent(context)
    }
}
