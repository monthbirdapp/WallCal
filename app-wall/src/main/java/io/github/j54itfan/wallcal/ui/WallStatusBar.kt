package io.github.monthbirdapp.wallcal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.ViewMode
import io.github.monthbirdapp.wallcal.data.WeatherStore
import io.github.monthbirdapp.wallcal.ui.theme.AppType
import io.github.monthbirdapp.wallcal.ui.theme.LocalFontScale
import io.github.monthbirdapp.wallcal.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * The wall calendar's custom status bar — replaces the old bottom-tab
 * chrome. Left: live date + time (display timezone, 12/24h aware). Middle:
 * current weather glyph + temperature. Right: month/week toggle and the
 * settings entry. Everything here is display-only state from the same
 * DisplayPrefs path the rest of the app uses.
 */
@Composable
fun WallStatusBar(
    vm: WallCalViewModel,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val prefs by vm.displayPrefs.collectAsState()
    val viewMode by vm.viewMode.collectAsState()
    val fontScale = LocalFontScale.current
    val context = LocalContext.current
    val weather = remember(context) { WeatherStore.get(context) }
    val currentWeather by weather.current.collectAsState()

    var now by remember { mutableStateOf(LocalDateTime.now(prefs.zone)) }
    LaunchedEffect(prefs) {
        weather.refreshIfNeeded()
        while (true) {
            now = LocalDateTime.now(prefs.zone)
            delay(15_000)
        }
    }

    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = Spacing.l, vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Live date + time, e.g. "2026/12/1 星期一  14:32" (locale-aware).
        val dateText = now.toLocalDate().format(
            DateTimeFormatter.ofPattern("yyyy/M/d (EEEE)", Locale.getDefault())
        )
        Text(
            "$dateText  ${prefs.timeText(now)}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            fontSize = (AppType.HEAD * fontScale).sp,
            modifier = Modifier.weight(1f),
        )

        currentWeather?.let { w ->
            Text(
                "${w.glyph} ${prefs.tempText(w.temperature)}",
                fontSize = (AppType.DISPLAY * fontScale).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(Spacing.l))
        }

        // Month/week toggle — the same setting the LAN protocol can change.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(Spacing.chipRadius))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            listOf(
                ViewMode.MONTH to R.string.view_month,
                ViewMode.WEEK to R.string.view_week,
            ).forEach { (mode, labelRes) ->
                val active = mode == viewMode
                Text(
                    stringResource(labelRes),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable { vm.setViewMode(mode) }
                        .padding(horizontal = Spacing.m, vertical = Spacing.xs),
                )
            }
        }

        IconButton(onClick = onOpenSettings) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = stringResource(R.string.settings_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
