package com.monthbird.app

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.monthbird.app.control.ControlScreen
import com.monthbird.app.control.ControlViewModel
import com.monthbird.app.control.PairInfo
import com.monthbird.app.control.localLanAddress
import com.monthbird.app.control.qrBitmap
import com.monthbird.app.lan.ControlServer
import com.monthbird.app.ui.CalendarScreen
import com.monthbird.app.ui.AboutSettings
import com.monthbird.app.ui.DeviceSection
import com.monthbird.app.ui.SettingsHeader
import com.monthbird.app.ui.SettingsSection
import com.monthbird.app.ui.SettingsNavRow
import com.monthbird.app.ui.Hairline
import com.monthbird.app.ui.SettingSwitchRow
import com.monthbird.app.ui.CrashCard
import com.monthbird.app.ui.DisplaySettings
import com.monthbird.app.ui.MessagesSection
import com.monthbird.app.ui.ScreensaverCard
import com.monthbird.app.ui.ScreensaverScreen
import com.monthbird.app.ui.WeatherCard
import com.monthbird.app.ui.FeedsScreen
import com.monthbird.app.ui.MonthbirdViewModel
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.Skin
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.MonthbirdTheme
import com.monthbird.app.ui.icons.WallIcons

class MainActivity : androidx.appcompat.app.AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Re-assert the stored per-app language before the first frame; on
        // API 33+ this only sticks when called from an activity context.
        val storedLanguage = runCatching {
            kotlinx.coroutines.runBlocking {
                com.monthbird.app.data.SettingsStore.get(this@MainActivity).languageFlow.first()
            }
        }.getOrNull().orEmpty()
        if (storedLanguage.isNotEmpty()) {
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags(storedLanguage)
            )
        }
        // Edge-to-edge first: as the default HOME the window otherwise keeps
        // the status-bar strip even after the bars are hidden, leaving a blank
        // 24dp band above the calendar.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        setContent {
            MonthbirdScreen()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** Kiosk mode: immersive sticky, status + navigation bars hidden. */
    private fun hideSystemBars() {
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        // When this app is the default HOME, SystemUI re-shows the status bar
        // on the home task after the insets-controller hide has been applied.
        // The legacy flags are what kiosk devices set as HOME use; both paths
        // together keep the wall edge-to-edge across a reboot.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }
}

@Composable
private fun MonthbirdScreen(vm: MonthbirdViewModel = viewModel()) {
    val skin by vm.skin.collectAsState()
    val role by vm.role.collectAsState()
        val fontScale by vm.fontScale.collectAsState()
        val uiScale by vm.uiScale.collectAsState()
        MonthbirdTheme(
            skin = Skin.from(skin),
            fontScale = AppType.normalize(fontScale),
            uiScale = com.monthbird.app.data.DisplayScale.parseScale(uiScale),
        ) {
        when (role) {
            MonthbirdApp.ROLE_WALL -> {
                val wizardDone by vm.wizardDone.collectAsState()
                val feeds by vm.feeds.collectAsState()
                if (!wizardDone && feeds.isEmpty()) {
                    FirstRunWizard(vm)
                } else {
                    WallRoleScreen(vm)
                }
            }
            MonthbirdApp.ROLE_CONTROL -> {
                val controlVm: ControlViewModel = viewModel()
                ControlScreen(controlVm)
            }
            else -> OnboardingScreen(vm)
        }
    }
}

/** First run: pick this device's role. Persisted; re-purposable from Settings later. */
@Composable
private fun OnboardingScreen(vm: MonthbirdViewModel) {
    // A first-run choice, not a dashboard: one centred column, readable
    // measure, no full-width cards stretched across a 1280dp tablet.
    Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp)) {
            Text(
                stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(Spacing.s))
            Text(
                stringResource(R.string.which_device),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Spacing.xl))
            RoleCard(
                title = stringResource(R.string.role_wall_title),
                body = stringResource(R.string.role_wall_body),
                onClick = { vm.setRole(MonthbirdApp.ROLE_WALL) },
            )
            Spacer(Modifier.height(Spacing.m))
            RoleCard(
                title = stringResource(R.string.role_control_title),
                body = stringResource(R.string.role_control_body),
                onClick = { vm.setRole(MonthbirdApp.ROLE_CONTROL) },
            )
        }
    }
}

@Composable
private fun RoleCard(title: String, body: String, onClick: () -> Unit) {
    // Editorial surface, not a tonal M3 card: the role picker is the first
    // screen a user sees, it must match the rest of the product.
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(Spacing.l)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(Spacing.s))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Wall role, first run: paste a calendar link to get content on the wall.
 *  Skippable — the calendar is usable without any feed. */
@Composable
private fun FirstRunWizard(vm: MonthbirdViewModel) {
    var url by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    // Reminders need the notification permission; ask during onboarding so a
    // freshly set-up wall unit can fire VALARMs without a second visit.
    val wizardContext = LocalContext.current
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { }
        LaunchedEffect(Unit) {
            val ctx = wizardContext as? android.app.Activity ?: return@LaunchedEffect
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    ctx, android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(Spacing.xl).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.wizard_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.wizard_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it; error = null },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.ics_url_label)) },
            isError = error != null,
            supportingText = { error?.let { Text(it) } },
        )
        Row {
            androidx.compose.material3.Button(
                onClick = {
                    val trimmed = url.trim()
                    if (trimmed.isEmpty() || !trimmed.startsWith("http")) {
                        error = wizardContext.getString(R.string.wizard_error_ics_link)
                    } else {
                        vm.addFeed(trimmed)
                        vm.completeWizard()
                    }
                },
            ) { Text(stringResource(R.string.add_calendar)) }
            Spacer(Modifier.width(Spacing.m))
            TextButton(onClick = { vm.completeWizard() }) { Text(stringResource(R.string.skip_for_now)) }
        }
    }
}

/** Wall-unit role: kiosk flags + calendar tabs. */
@Composable
private fun WallRoleScreen(vm: MonthbirdViewModel) {
    val keepScreenOn by vm.keepScreenOn.collectAsState()
    val brightness by vm.brightness.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(keepScreenOn) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    // Brightness is app-level (window attribute): no system permission needed,
    // and the LAN protocol / on-device settings both drive it through the ViewModel.
    LaunchedEffect(brightness) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        window.attributes = window.attributes.apply {
            screenBrightness = brightness / 100f
        }
    }

    // API 33+: notifications are opt-in at runtime; ask once when the wall UI starts.
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { }
        LaunchedEffect(Unit) {
            val ctx = context as? android.app.Activity ?: return@LaunchedEffect
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    ctx, android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val screensaverOn by vm.screensaver.collectAsState()

    // Kiosk home: custom status bar on top (date/time, weather, month/week
    // toggle, settings entry); no bottom chrome. Settings is a full screen.
    // The screensaver is a real screensaver: the switch in Settings only
    // ENABLES it; it takes over after ssIdleMin minutes without any
    // interaction. Exiting returns to the calendar, feature still enabled.
    var screen by rememberSaveable { mutableStateOf("home") }
    val ssIdleMin by vm.ssIdleMin.collectAsState()
    var lastInteraction by remember { mutableStateOf(System.currentTimeMillis()) }
    var screensaverShowing by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(screensaverOn, ssIdleMin, screen) {
        if (!screensaverOn || screen != "home") {
            screensaverShowing = false
            return@LaunchedEffect
        }
        while (true) {
            delay(5_000)
            val idleMs = System.currentTimeMillis() - lastInteraction
            if (idleMs >= ssIdleMin * 60_000L) screensaverShowing = true
        }
    }

    if (screensaverOn && screensaverShowing) {
        val weather = remember { com.monthbird.app.data.WeatherStore.get(context) }
        val prefs by vm.displayPrefs.collectAsState()
        val ssInterval by vm.ssInterval.collectAsState()
        val ssMode by vm.ssMode.collectAsState()
        com.monthbird.app.ui.ScreensaverScreen(
            onExit = {
                screensaverShowing = false
                lastInteraction = System.currentTimeMillis()
                // Leaving the screensaver is a natural moment for fresh data.
                vm.refreshIfStale()
            },
            weather = weather,
            prefs = prefs,
            intervalMs = ssInterval * 1000L,
            shuffle = ssMode == "shuffle",
        )
        return
    }

    // Returning to the wall (from settings or a cold start) picks up new events.
    LaunchedEffect(screen) {
        if (screen == "home") vm.refreshIfStale()
    }

    androidx.compose.foundation.layout.Column(
        Modifier
            .fillMaxSize()
            // Any interaction on the home screen postpones the screensaver.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        lastInteraction = System.currentTimeMillis()
                    }
                }
            }
    ) {
        if (screen == "home") {
            // Kiosk: BACK must not drop the wall out to the launcher.
            androidx.activity.compose.BackHandler { }
            com.monthbird.app.ui.WallStatusBar(vm, onOpenSettings = { screen = "settings" })
            Spacer(Modifier.height(Spacing.s))
            CalendarScreen(
                vm,
                Modifier.weight(1f),
                // The empty state jumps straight to subscriptions — the
                // setup card is the onboarding, no dead-end index page.
                onOpenSettings = { screen = "settings:calendar" },
            )
        } else {
            SettingsScreen(
                vm,
                onBack = { screen = "home" },
                initialPage = if (screen == "settings:calendar") "calendar" else null,
            )
        }
    }
}

/** Settings.
 *  Wide landscape (≥960dp): two scrolling columns, every section visible at
 *  once — there is room, so hiding things behind sub-pages would just add
 *  taps. Narrow (portrait/phone): an index plus one section per page. */
@Composable
private fun SettingsScreen(
    vm: MonthbirdViewModel,
    onBack: () -> Unit,
    initialPage: String? = null,
) {
    val role by vm.role.collectAsState()
    val reminders by vm.reminders.collectAsState()
    val wide = com.monthbird.app.ui.theme.uiScreenWidthDp() >= 960
    var page by remember { mutableStateOf(initialPage) }
    val goBack: () -> Unit = { if (page == null) onBack() else page = null }
    androidx.activity.compose.BackHandler(onBack = goBack)

    if (wide) {
        Column(Modifier.fillMaxSize()) {
            SettingsHeader(stringResource(R.string.settings_title), onBack = onBack)
            // One scroll for both columns: independent columns meant the page
            // could look stuck (left at its end, right still at the top).
            Column(
                Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState())
            ) {
                // Cap the pair on TV-class widths (1920dp+): two 960dp columns
                // stretched every row across the room instead of reading as a
                // settings page. Below the cap this Box changes nothing.
                Box(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier
                            .widthIn(max = 1400.dp)
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                    ) {
                        Column(Modifier.weight(1f)) {
                            FeedsScreen(vm)
                            DisplaySettings(vm)
                            RemindersSwitch(reminders) { vm.setReminders(it) }
                            ScreensaverCard(vm)
                            Spacer(Modifier.height(Spacing.l))
                        }
                        Column(Modifier.weight(1f)) {
                            MessagesSection(vm)
                            WeatherCard(vm)
                            DeviceSection(vm)
                            RoleFooter(role) { vm.clearRole() }
                            PairingCard()
                            CrashCard(vm)
                            AboutSettings(vm)
                            Spacer(Modifier.height(Spacing.l))
                        }
                    }
                }
            }
        }
        return
    }

    val title = when (page) {
        null -> stringResource(R.string.settings_title)
        "calendar" -> stringResource(R.string.feeds_title)
        "display" -> stringResource(R.string.display_language)
        "screensaver" -> stringResource(R.string.screensaver_title)
        "message" -> stringResource(R.string.message_board)
        "weather" -> stringResource(R.string.weather)
        "device" -> stringResource(R.string.device_section)
        "connection" -> stringResource(R.string.pair_controller)
        "about" -> stringResource(R.string.about_title)
        else -> stringResource(R.string.settings_diagnostics)
    }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(title, onBack = goBack)
        Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState())) {
            when (page) {
                null -> SettingsIndex(onOpen = { page = it })
                "calendar" -> FeedsScreen(vm)
                "display" -> {
                    DisplaySettings(vm)
                    RemindersSwitch(reminders) { vm.setReminders(it) }
                }
                "screensaver" -> ScreensaverCard(vm)
                "message" -> MessagesSection(vm)
                "weather" -> WeatherCard(vm)
                "device" -> {
                    DeviceSection(vm)
                    RoleFooter(role) { vm.clearRole() }
                }
                "connection" -> PairingCard()
                "about" -> AboutSettings(vm)
                else -> CrashCard(vm)
            }
            Spacer(Modifier.height(Spacing.l))
        }
    }
}

@Composable
private fun RemindersSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingsSection {
        SettingSwitchRow(
            title = stringResource(R.string.event_reminders),
            description = stringResource(R.string.event_reminders_desc),
            checked = checked,
            onChange = onChange,
        )
    }
}

@Composable
private fun RoleFooter(role: String?, onChangeRole: () -> Unit) {
    SettingsSection {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(
                    R.string.this_device_is,
                    stringResource(
                        if (role == MonthbirdApp.ROLE_WALL) R.string.role_wall
                        else R.string.role_control
                    ),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onChangeRole) {
                Text(stringResource(R.string.change_role))
            }
        }
    }
}

@Composable
private fun SettingsIndex(onOpen: (String) -> Unit) {
    SettingsSection {
        SettingsNavRow(
            stringResource(R.string.feeds_title),
            stringResource(R.string.settings_calendar_summary),
            icon = WallIcons.Calendar,
        ) { onOpen("calendar") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.display_language),
            stringResource(R.string.settings_display_summary),
            icon = WallIcons.Sliders,
        ) { onOpen("display") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.screensaver_title),
            stringResource(R.string.settings_screensaver_summary),
            icon = WallIcons.Photos,
        ) { onOpen("screensaver") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.message_board),
            stringResource(R.string.settings_message_summary),
            icon = WallIcons.Message,
        ) { onOpen("message") }
    }
    SettingsSection {
        SettingsNavRow(
            stringResource(R.string.weather),
            stringResource(R.string.settings_weather_summary),
            icon = WallIcons.Weather,
        ) { onOpen("weather") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.device_section),
            stringResource(R.string.settings_device_summary),
            icon = WallIcons.Device,
        ) { onOpen("device") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.pair_controller),
            stringResource(R.string.settings_connection_summary),
            icon = WallIcons.Pair,
        ) { onOpen("connection") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.settings_diagnostics),
            stringResource(R.string.settings_diagnostics_summary),
            icon = WallIcons.Diagnostics,
        ) { onOpen("diagnostics") }
        Hairline()
        SettingsNavRow(
            stringResource(R.string.about_title),
            stringResource(R.string.settings_about_summary),
            icon = WallIcons.Info,
        ) { onOpen("about") }
    }
}

/** Wall unit pairing: shows this device's LAN address as text and a QR code,
 *  so a phone controller can bind without typing the IP. */
@Composable
private fun PairingCard() {
    val context = LocalContext.current
    val address = remember { localLanAddress() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var epoch by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    val payload by androidx.compose.runtime.produceState<com.monthbird.app.pairing.PairingPayload?>(
        initialValue = null,
        address,
        epoch,
    ) {
        value = if (address == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val settings = com.monthbird.app.data.SettingsStore.get(context)
                val identity = settings.identity()
                val public = identity.publicIdentity()
                com.monthbird.app.pairing.PairingPayload(
                    unitId = settings.unitId(),
                    host = address,
                    port = ControlServer.DEFAULT_PORT,
                    wallSignKey = public.signKey,
                    wallSealKey = public.sealKey,
                    secret = settings.pairingSecret(),
                )
            }.getOrNull()
        }
    }
    SettingsSection(title = stringResource(R.string.pair_controller), icon = WallIcons.Pair) {
            // Debug builds only: lets test harnesses copy the QR text without
            // a camera. The payload contains the one-time secret.
            androidx.compose.runtime.LaunchedEffect(payload, epoch) {
                if (payload != null && com.monthbird.app.BuildConfig.DEBUG) {
                    android.util.Log.d("MonthbirdPairing", payload!!.encode())
                }
            }
            Spacer(Modifier.height(Spacing.s))
            if (address == null) {
                Text(
                    stringResource(R.string.no_wifi),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.pairing_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.m))
                val qrText = payload?.encode() ?: PairInfo(address, ControlServer.DEFAULT_PORT).encode()
                val bmp = remember(qrText) { qrBitmap(qrText, 640) }
                androidx.compose.foundation.Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.pairing_qr_cd, address),
                    modifier = Modifier.height(200.dp),
                )
                Spacer(Modifier.height(Spacing.s))
                Text(
                    "$address:${ControlServer.DEFAULT_PORT}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = {
                    scope.launch {
                        com.monthbird.app.data.SettingsStore.get(context).resetPairing()
                        epoch++
                    }
                }) {
                    Text(stringResource(R.string.reset_pairing))
                }
            }
    }
}
