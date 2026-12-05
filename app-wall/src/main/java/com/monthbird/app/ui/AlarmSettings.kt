package com.monthbird.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.monthbird.app.R
import com.monthbird.app.ui.icons.WallIcons

/**
 * How a reminder behaves on the wall.
 *
 * Three controls and one piece of reasoning: the panel is always on and nobody
 * watches the notification shade, so a reminder that only posts a notification
 * is not a reminder. Full screen is therefore the default — and repeat is not,
 * because a wall that rings five times in a bedroom at 06:00 is the complaint
 * that gets the whole feature switched off.
 *
 * The repeat chip row offers zero explicitly, labelled "once", rather than
 * hiding the switch: "one alert" is a decision a person can want, and a disabled
 * control reads as a missing build.
 */
@Composable
fun AlarmCard(vm: MonthbirdViewModel) {
    val fullscreen by vm.fullscreenAlarm.collectAsState()
    val repeatMin by vm.alarmRepeatMin.collectAsState()
    val snoozeMin by vm.alarmSnoozeMin.collectAsState()

    SettingsSection(
        title = stringResource(R.string.alarm_section),
        icon = WallIcons.Bell,
    ) {
        SettingSwitchRow(
            title = stringResource(R.string.alarm_fullscreen),
            checked = fullscreen,
            onChange = { vm.setFullscreenAlarm(it) },
            description = stringResource(R.string.alarm_fullscreen_desc),
        )
        if (fullscreen) {
            SettingLabel(stringResource(R.string.alarm_repeat))
            SettingChipRow(
                options = listOf(0, 5, 10, 15, 30).map { minutes ->
                    ChipOption(
                        minutes,
                        if (minutes == 0) stringResource(R.string.alarm_repeat_never)
                        else minutesLabel(minutes),
                    )
                },
                selected = repeatMin,
                onSelect = { vm.setAlarmRepeatMin(it) },
            )

            SettingLabel(stringResource(R.string.alarm_snooze))
            SettingChipRow(
                options = listOf(5, 10, 15, 30).map { minutes ->
                    ChipOption(minutes, minutesLabel(minutes))
                },
                selected = snoozeMin,
                onSelect = { vm.setAlarmSnoozeMin(it) },
            )
        } else if (repeatMin == 0) {
            // Nothing wrong, but worth saying: with both off, a reminder is a
            // notification only, which on a wall is easy to miss entirely.
            Text(
                stringResource(R.string.alarm_notification_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
