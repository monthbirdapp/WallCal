package com.monthbird.app

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex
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
import com.monthbird.app.data.DeviceProfile
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.Skin
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.edgeNavigation
import com.monthbird.app.ui.theme.MonthbirdTheme
import com.monthbird.app.ui.theme.MotionProvider
import com.monthbird.app.ui.icons.WallIcons

class MainActivity : androidx.appcompat.app.AppCompatActivity() {

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The activity handles orientation itself (manifest configChanges), so
        // this is the rotation start; the root Box ends it on its first draw.
        com.monthbird.app.perf.PerfBaseline.interactionStart("rotate")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Recreate (rotation, language, UI-scale): measure until the new
            // activity's first wall frame. No-op unless a baseline is running.
            com.monthbird.app.perf.PerfBaseline.interactionStart("rotate")
        }
        // The stored language is applied in Application.onCreate, before this
        // activity exists. Reading it again here with runBlocking() put a disk
        // read on the first-frame path: on the reference RK3326 that alone cost
        // ~0.6 s, and it is the same value either way.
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
    val context = LocalContext.current
    // Debug-only performance-baseline plumbing: frame metrics for the
    // "finger-follow" signal and an adb trigger for the scripted suites.
    // Release builds never register either.
    if (BuildConfig.DEBUG) {
        val window = (context as? Activity)?.window
        androidx.compose.runtime.DisposableEffect(window) {
            // FrameTiming owns the FrameMetrics types, which are API 24: naming
            // them here would make an API 23 verifier reject this whole file.
            if (window != null) com.monthbird.app.perf.FrameTiming.attach(window)
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                    when (intent.action) {
                        ACTION_PERF_START -> vm.runPerfBaseline(
                            intent.getStringExtra("scenario") ?: "all"
                        )
                        ACTION_PERF_STOP -> com.monthbird.app.perf.PerfBaseline.reportFrames(
                            intent.getStringExtra("label") ?: "swipe"
                        )
                        ACTION_PERF_SETUP -> {
                            // Test-rig bootstrap: after a fresh install the app
                            // sits on the onboarding screen, where no suite can run.
                            intent.getStringExtra("role")?.let { vm.setRole(it) }
                            intent.getStringExtra("url")?.let { vm.addFeed(it) }
                            // Rig hook: panels that are physically mounted
                            // sideways need the wall's own rotation setting;
                            // the ROM ignores user_rotation here.
                            intent.getStringExtra("rotation")?.let { vm.setRotation(it) }
                            vm.completeWizard()
                        }
                        ACTION_PERF_LOG_ON -> com.monthbird.app.perf.PerfBaseline.setEnabled(true)
                        ACTION_PERF_LOG_OFF -> com.monthbird.app.perf.PerfBaseline.setEnabled(false)
                    }
                }
            }
            val filter = android.content.IntentFilter().apply {
                addAction(ACTION_PERF_START)
                addAction(ACTION_PERF_SETUP)
                addAction(ACTION_PERF_STOP)
                addAction(ACTION_PERF_LOG_ON)
                addAction(ACTION_PERF_LOG_OFF)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
            onDispose {
                runCatching { context.unregisterReceiver(receiver) }
                if (window != null) com.monthbird.app.perf.FrameTiming.detach(window)
            }
        }
    }

    val skin by vm.skin.collectAsState()
    val detailPrefs by vm.displayPrefs.collectAsState()
    val detailState = remember { mutableStateOf<com.monthbird.app.ics.Occurrence?>(null) }
    val openDetail: (com.monthbird.app.ics.Occurrence) -> Unit = { occ ->
        // Timed from the real click handler; the overlay's first draw ends it.
        com.monthbird.app.perf.PerfBaseline.interactionStart("detail")
        detailState.value = occ
    }
        val fontScale by vm.fontScale.collectAsState()
        val uiScale by vm.uiScale.collectAsState()
        val edgeInsets by vm.edgeInsets.collectAsState()
        // Frame occlusion: touches on the covered strip never arrive, so the
        // content is inset instead of moved. Profile screens (role picker) are
        // laid out pre-pairing and legitimately run edge to edge; only the
        // wall's live surface is inset.
        val insets = remember(edgeInsets) {
            if (edgeInsets.size == 4) com.monthbird.app.ui.theme.EdgeInsets(
                edgeInsets[0].dp, edgeInsets[1].dp, edgeInsets[2].dp, edgeInsets[3].dp,
            ) else com.monthbird.app.ui.theme.EdgeInsets.Default
        }
        // The system navigation-bar strip, when the panel still reserves one
        // even under the kiosk flags (LX04): touches there never reach the app,
        // so the shell bar would have a dead lower half. Lift the wall by the
        // larger of the system strip and the user's own frame inset — on
        // devices whose bars hide cleanly this is zero and nothing moves
        // (panel-relative layout: occlusion is per-device, default 0).
        val density = androidx.compose.ui.platform.LocalDensity.current
        val systemBottomDp = with(density) {
            WindowInsets.navigationBars.getBottom(density).toDp()
        }
        val bottomInset = maxOf(insets.bottom, systemBottomDp)
        MonthbirdTheme(
            skin = Skin.from(skin),
            fontScale = AppType.normalize(fontScale),
            uiScale = com.monthbird.app.data.DisplayScale.parseScale(uiScale),
        ) {
        // Motion level: user choice, defaulted from the hardware tier.
        val tier = remember { DeviceProfile.tier(context) }
        val motionMode by vm.motionMode.collectAsState()
        MotionProvider(com.monthbird.app.ui.theme.MotionMode.from(motionMode, tier)) {
        // Ends the "recreate → first wall frame" baseline on the first draw.
        Box(
            Modifier
                .fillMaxSize()
                .drawWithContent {
                    com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("rotate")
                    drawContent()
                }
        ) {
        when (val ownership = vm.ownership.collectAsState().value) {
            is com.monthbird.app.ui.MonthbirdViewModel.Ownership.Loading -> {
                // Storage not read yet. Hold the window background — the same
                // surface the cold-start splash already drew — and never the
                // onboarding: a configured device must not look like a fresh
                // one for the seconds the store takes to answer.
            }
            is com.monthbird.app.ui.MonthbirdViewModel.Ownership.Unset ->
                // The prefix (intro, privacy, ability, FIRST_RUN 2) owns its
                // own steps and ends on the ownership picker; the router must
                // not short-circuit it on the privacy flag (that skipped the
                // ability screen right after agreeing - found on device).
                com.monthbird.app.ui.FirstRunPrefix(vm)
            is com.monthbird.app.ui.MonthbirdViewModel.Ownership.Chosen -> when (ownership.role) {
                MonthbirdApp.ROLE_WALL -> {
                    // One record, not one boolean per step: "skip" and "filled
                    // in" are both `done`, so the wizard cannot be resurrected
                    // by a feeds-list guess. Installs that finished the old
                    // wizard are migrated read-only in onboardingDoneFlow.
                    val onboardingDone by vm.onboardingDone.collectAsState()
                    if (!onboardingDone) {
                        com.monthbird.app.ui.WallFirstRun(vm)
                    } else {
                    // Inset, not shifted: the frame covers this strip and
                    // swallows the touch, so drawing there would be a dead
                    // control. Only the wall surface is inset — the scrim
                    // below still spans the whole window.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(
                                start = insets.left,
                                top = insets.top,
                                end = insets.right,
                                bottom = bottomInset,
                            )
                    ) {
                        WallRoleScreen(vm, onOpenDetail = openDetail)
                    }
                }
            }
            MonthbirdApp.ROLE_CONTROL -> {
                val controlVm: ControlViewModel = viewModel()
                val onboardingDone by vm.onboardingDone.collectAsState()
                if (!onboardingDone) {
                    // Relation choice first (SERVICE_MODEL §1); picking "follow
                    // the household" then hands over to ControlScreen, whose
                    // empty state is the find-a-wall guidance.
                    com.monthbird.app.ui.ControlFirstRun(vm)
                } else {
                    ControlScreen(controlVm)
                }
            }
            MonthbirdApp.ROLE_DISPLAY -> {
                // A mirror owns no calendar, so it renders from the hub's data
                // rather than from this device's settings and feeds. It has no
                // settings of its own beyond where the hub is.
                val hubAddress by vm.mirrorHub.collectAsState()
                val tier by vm.mirrorTier.collectAsState()
                var mirrorScreen by remember { mutableStateOf(false) }
                if (mirrorScreen) {
                    com.monthbird.app.ui.MirrorScreen(
                        hubAddress = hubAddress,
                        tier = tier,
                        vm = vm,
                    )
                } else {
                    com.monthbird.app.ui.MirrorSetup(
                        vm = vm,
                        onOpen = { mirrorScreen = true },
                        onChangeRole = { vm.clearRole() },
                    )
                }
            }
                // A stored value outside the known set reads as unset: the
                // picker is the only screen that can repair it.
                else -> OnboardingScreen(vm)
            }
        }
        // Privacy re-confirm (FIRST_RUN §5.2): a configured device whose stored
        // consent predates the shipped text gets one screen, not a replay of
        // the onboarding. Refusing keeps the app usable.
        val privacyAccepted by vm.privacyAcceptedVersion.collectAsState()
        val established = vm.ownership.collectAsState().value is
            com.monthbird.app.ui.MonthbirdViewModel.Ownership.Chosen
        if (privacyAccepted.isNotEmpty() &&
            privacyAccepted != com.monthbird.app.data.SettingsStore.PRIVACY_VERSION &&
            established
        ) {
            // Opaque: whatever the chosen role renders beneath must not bleed
            // through a screen that is asking a privacy question.
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                com.monthbird.app.ui.PrivacyReconfirm(vm)
            }
        }
        // Cold-start splash. Always composed on launch — it must replace the
        // theme's identical static background at the same pixels, or the
        // takeover would jump (COLD_START §3.4) — and held until ownership is
        // resolved, so the real screen is already beneath it when it fades.
        // 300 ms, no minimum show time (§3.6): a fast start must not be
        // slowed by its own logo.
        val ownershipReady = vm.ownership.collectAsState().value !=
            com.monthbird.app.ui.MonthbirdViewModel.Ownership.Loading
        var splashHeld by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(ownershipReady) {
            if (ownershipReady) {
                // One beat so the real screen lands a frame beneath the fading
                // splash; without it the fade would reveal an empty surface.
                kotlinx.coroutines.delay(100)
                splashHeld = false
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = splashHeld,
            exit = androidx.compose.animation.fadeOut(
                animationSpec = androidx.compose.animation.core.tween(durationMillis = 300),
            ),
        ) {
            com.monthbird.app.ui.BrandSplash()
        }
        detailState.value?.let { occ ->
            com.monthbird.app.ui.EventDetailOverlay(
                occ = occ,
                prefs = detailPrefs,
                onDismiss = { detailState.value = null },
            )
        }
        // A ringing reminder outranks everything — the detail sheet, settings,
        // the screensaver and the dimmed panel — because the one thing a wall
        // must never do is be quiet when it was asked to speak up. Drawing it
        // last in the root Box is what guarantees that ordering.
        val alert by com.monthbird.app.data.AlertCenter.active.collectAsState()
        val snoozeMinutes by vm.alarmSnoozeMin.collectAsState()
        alert?.let { ring ->
            com.monthbird.app.ui.AlarmOverlay(
                ring = ring,
                snoozeMinutes = snoozeMinutes,
                onSnooze = {
                    com.monthbird.app.data.ReminderScheduler.snooze(context, snoozeMinutes)
                },
                onDismiss = {
                    // Dismissal is recorded before the overlay disappears so an
                    // armed repeat drops itself, and the shade entry goes with
                    // it: leaving the notification behind would read as a wall
                    // that acknowledged nothing.
                    com.monthbird.app.data.ReminderScheduler.dismiss(context)
                },
            )
        }
        }
        }
    }
}

/** First run: pick this device's role. Persisted; re-purposable from Settings later. */
@Composable
internal fun OnboardingScreen(vm: MonthbirdViewModel) {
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
            Spacer(Modifier.height(Spacing.l))
            // The mirror role exists but is not a first-run card (ONBOARDING §3):
            // whoever sets up a second panel already has one running and reaches
            // it from Settings → Device → Current usage. The question here is
            // only ownership, and a third card would make the choice look like
            // a configuration step.
            Text(
                stringResource(R.string.ownership_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun RoleCard(title: String, body: String, onClick: () -> Unit) {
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

/** Wall-unit role: kiosk flags + calendar tabs. */
@Composable
private fun WallRoleScreen(
    vm: MonthbirdViewModel,
    onOpenDetail: (com.monthbird.app.ics.Occurrence) -> Unit = {},
) {
    val keepScreenOn by vm.keepScreenOn.collectAsState()
    val brightness by vm.brightness.collectAsState()
    val viewMode by vm.viewMode.collectAsState()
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

    // Forced orientation, for a panel with no gravity sensor. The manifest
    // already lists orientation|screenSize in configChanges, so this does not
    // recreate the Activity — it re-lays the same composition out, which is
    // what keeps a forced rotation from costing a cold start.
    //
    // Android has no "rotate the content by N degrees" API; it has four screen
    // orientations. The four catalog values are those, named by the mounting
    // angle a person would describe: 0 and 180 are the two portrait mountings,
    // 90 and 270 the two landscape ones. `auto` hands the question back to the
    // sensor, which is the only correct answer for a device that has one.
    val rotation by vm.rotation.collectAsState()
    LaunchedEffect(rotation) {
        val activity = context as? Activity ?: return@LaunchedEffect
        activity.requestedOrientation = when (rotation) {
            "0" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "180" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "90" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "270" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val screensaverOn by vm.screensaver.collectAsState()

    // Kiosk home: custom status bar on top (date/time, weather, month/week
    // toggle, settings entry); no bottom chrome. Settings is a full screen.
    // The screensaver is a real screensaver: the switch in Settings only
    // ENABLES it; it takes over after ssIdleMin minutes without any
    // interaction. Exiting returns to the calendar, feature still enabled.
    // "home", or "settings" / "settings:<page>". The sub-page lives in the
    // same string so BACK, the header arrow and the edge gesture all resolve
    // through one `goBack` — the gesture must not skip the settings index and
    // land on the calendar while the header arrow goes one level up.
    var screen by rememberSaveable { mutableStateOf("home") }
    val goBack: () -> Unit = {
        screen = when {
            screen.startsWith("settings:") -> "settings"
            screen == "settings" -> "home"
            else -> "home"
        }
    }
    // A baseline run needs the wall visible; the debug card only requests it.
    var perfRequest by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(screen, perfRequest) {
        val req = perfRequest ?: return@LaunchedEffect
        if (screen == "home") {
            perfRequest = null
            // One beat for the wall to compose before the first gesture.
            kotlinx.coroutines.delay(600)
            vm.runPerfBaseline(req)
        }
    }
    val ssIdleMin by vm.ssIdleMin.collectAsState()
    var lastInteraction by remember { mutableStateOf(System.currentTimeMillis()) }
    var screensaverShowing by rememberSaveable { mutableStateOf(false) }

    // Voice input, alive only while the calendar is the screen being shown.
    //
    // `enabled` is the switch AND "home" — not merely the switch — because the
    // requirement is foreground-only and this is the one place the app knows
    // what is in the foreground. A settings page is not the wall, and a wall in
    // a settings page must not be listening.
    val voiceWakeOn by vm.voiceWake.collectAsState()
    val voiceWakePhrases by vm.voiceWakePhrases.collectAsState()
    var heardText by remember { mutableStateOf<String?>(null) }
    var lastStatus by remember { mutableStateOf(com.monthbird.app.speech.VoiceInput.Status.OFF) }
    com.monthbird.app.ui.VoiceWakeHost(
        enabled = voiceWakeOn && screen == "home" && !screensaverShowing,
        extraPhrases = voiceWakePhrases,
        onRequest = { request ->
            // Shown before the answer so a person sees the wall understood them;
            // an assistant that takes six seconds looks dead otherwise. The
            // recognised text *is* the request, so this doubles as the "heard"
            // hint — there is no second callback to keep in step.
            heardText = request
            vm.askAloud(request)
        },
        onStatus = { lastStatus = it },
    )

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

    // Sleep. Runs after the screensaver: a wall with the screensaver enabled
    // stays on it until the (longer) sleep threshold, then goes dark. Kept as a
    // separate effect rather than folded into the loop above because the two
    // have different triggers and different exits — the screensaver exits on a
    // touch and shows something, sleep exits on a touch and shows the calendar
    // again at normal brightness.
    val sleepEnabled by vm.sleepEnabled.collectAsState()
    val sleepAfterMin by vm.sleepAfterMin.collectAsState()
    val sleepLevel by vm.sleepBrightness.collectAsState()
    var sleeping by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(sleepEnabled, sleepAfterMin, screen) {
        if (!sleepEnabled || screen != "home") {
            sleeping = false
            return@LaunchedEffect
        }
        while (true) {
            delay(5_000)
            val idleMs = System.currentTimeMillis() - lastInteraction
            if (idleMs >= sleepAfterMin * 60_000L) sleeping = true
        }
    }

    // The dimming itself. Two things have to move together or sleep is a lie:
    // `screenBrightness` lowers the backlight, and clearing
    // FLAG_KEEP_SCREEN_ON is what lets the panel actually turn off on a device
    // whose screen timeout is shorter than the wall's idle. Dimming alone on an
    // LCD leaves the backlight at its floor, which is still a lit rectangle in a
    // dark bedroom.
    LaunchedEffect(sleeping, sleepLevel) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        if (sleeping) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply {
                screenBrightness = sleepLevel / 100f
            }
        } else {
            // Back to the wall's own brightness setting, not to full: the
            // brightness effect above owns that value and a wake must not
            // silently override a dimmed panel.
            window.attributes = window.attributes.apply {
                screenBrightness = brightness / 100f
            }
            if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Rendered on `screenshowing` alone: the shell's 立即屏保 ACTION must work
    // even when the idle timer is disabled — the action *is* the enablement,
    // and the idle loop above is what still honours the setting.
    if (screensaverShowing) {
        val weather = remember { com.monthbird.app.data.WeatherStore.get(context) }
        val prefs by vm.displayPrefs.collectAsState()
        val ssInterval by vm.ssInterval.collectAsState()
        val ssMode by vm.ssMode.collectAsState()
        val ssVideo by vm.ssVideo.collectAsState()
        // Where to get frames when this panel cannot decode video itself. Read
        // here rather than inside the screensaver, because the address is a
        // decision the household made; this screen only carries it out.
        val ssTranscodeFrom by vm.ssTranscodeFrom.collectAsState()
        // Clips are read once when the screensaver opens, not per frame: the
        // folder changes only when someone adds a file, and re-listing it on
        // every slide would be I/O on the battery the wall is already spending.
        val clips = remember(ssVideo) {
            if (!ssVideo) emptyList()
            else com.monthbird.app.media.ClipPlayer.clipsIn(
                java.io.File(context.filesDir, "screensaver/media")
            )
        }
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
            videoClips = clips,
            hasVideoDecoder = vm.hasVideoDecoder,
            transcodeFrom = ssTranscodeFrom,
        )
        return
    }

    // Returning to the wall (from settings or a cold start) picks up new events.
    LaunchedEffect(screen) {
        if (screen == "home") vm.refreshIfStale()
    }

    // ---- shell navigation (SHELL_NAV) -----------------------------------------
    // The registry is rebuilt only when its inputs change; titles are plain
    // strings so the whole list can live in one remember.
    val shellRecents by vm.shellRecents.collectAsState()
    val shellPinned by vm.shellPinned.collectAsState()
    val shellActions by vm.shellActions.collectAsState()
    // Home's fixed view (产品决定 2026-12-06): month / week / timeline.
    val homeMode by vm.homeMode.collectAsState()
    // What the island is announcing right now (an action's name); cleared
    // after a beat so the capsule snaps back to time + weather.
    var islandMessage by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(islandMessage) {
        if (islandMessage != null) {
            kotlinx.coroutines.delay(2_500)
            islandMessage = null
        }
    }
    // Bottom-right display slot: date + temperature (产品决定 2026-12-06).
    val prefsState by vm.displayPrefs.collectAsState()
    val shellWeather = remember(context) {
        com.monthbird.app.data.WeatherStore.get(context)
    }.current.collectAsState().value
    // NAVBAR_CONTENT §7: the right anchor's two fields, kept separate so
    // each renders or falls back to `--` on its own.
    val shellInfoDate = remember(prefsState) {
        runCatching {
            java.time.LocalDate.now(prefsState.zone).format(
                java.time.format.DateTimeFormatter.ofPattern(
                    "M月d日 EEE", java.util.Locale.getDefault(),
                )
            )
        }.getOrNull()
    }
    val shellInfoTemp = shellWeather?.let { "${it.temperature}°" }
    val shellInfoGlyph = shellWeather?.glyph
    val navGap by vm.navGap.collectAsState()
    // NAVBAR_CONTENT §14 (v1.8): the nextup control's state.
    val nextUpState by vm.nextUp.collectAsState()
    val importantChoicesState by vm.importantChoices.collectAsState()
    val nextUpBindingState by vm.nextUpBinding.collectAsState()
    var shellNextUpEdit by remember { mutableStateOf(false) }
    var nextUpAnchorX by remember { mutableStateOf(0) }
    val navApplistSlot by vm.navApplistSlot.collectAsState()
    var shellUserEdit by remember { mutableStateOf(false) }
    val shellUsers by vm.users.collectAsState()
    val shellCurrentUserId by vm.currentUser.collectAsState()
    val navHeightDp by vm.navHeight.collectAsState()
    LaunchedEffect(Unit) { vm.refreshShell() }
    val tables by vm.tables.collectAsState()
    val checklists by vm.checklists.collectAsState()
    val hasSpeaker = remember { com.monthbird.app.data.Capabilities.hasSpeaker(context) }
    val shellEntries = remember(checklists, tables, hasSpeaker) {
        com.monthbird.app.ui.shell.EntryRegistry.build(
            monthTitle = context.getString(R.string.entry_month),
            weekTitle = context.getString(R.string.entry_week),
            dayTitle = context.getString(R.string.entry_day),
            timelineTitle = context.getString(R.string.entry_timeline),
            yearTitle = context.getString(R.string.entry_year),
            checklistTitle = context.getString(R.string.entry_checklist),
            tableTitle = context.getString(R.string.entry_table),
            weatherTitle = context.getString(R.string.entry_weather),
            settingsTitle = context.getString(R.string.entry_settings),
            screensaverTitle = context.getString(R.string.action_screensaver),
            sleepTitle = context.getString(R.string.action_sleep),
            themeTitle = context.getString(R.string.action_theme),
            wifiTitle = context.getString(R.string.action_wifi),
            refreshTitle = context.getString(R.string.action_refresh),
            briefingTitle = context.getString(R.string.action_briefing),
            briefingNoSpeaker = context.getString(R.string.action_briefing_no_speaker),
            checklists = checklists.map { it.id to it.title },
            tables = tables.map { it.id to it.title },
            hasSpeaker = hasSpeaker,
        )
    }
    val shellScope = androidx.compose.runtime.rememberCoroutineScope()
    // The scrim runs between the bars, not over them (层级 2026-12-06):
    // status bar and nav bar keep their own layer, undimmed and touchable.
    // The top inset is the status bar's measured height.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var statusInset by remember { mutableStateOf(0.dp) }
    var shellPanelOpen by rememberSaveable { mutableStateOf(false) }
    var shellActionEdit by rememberSaveable { mutableStateOf(false) }
    var shellHomeModeEdit by rememberSaveable { mutableStateOf(false) }
    var shellEditMode by rememberSaveable { mutableStateOf(false) }
    fun runAction(entry: com.monthbird.app.ui.shell.ResolvedEntry) {
        // An action lifts the island out of the bar (产品决定 2026-12-06):
        // it enlarges, drops below the bar and names what just ran.
        islandMessage = entry.title
        when (entry.def.id) {
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_SCREENSAVER ->
                screensaverShowing = true
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_SLEEP -> sleeping = true
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_REFRESH -> vm.refresh()
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_THEME -> vm.cycleSkin()
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_WIFI -> runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
                )
            }
            com.monthbird.app.ui.shell.EntryRegistry.ACTION_BRIEFING ->
                shellScope.launch {
                    com.monthbird.app.data.VoiceBriefingScheduler.speakNow(
                        context, preview = true,
                    )
                }
        }
    }

    val openEntry: (com.monthbird.app.ui.shell.ResolvedEntry) -> Unit = { entry ->
        // Any slot-driven open is also "tapping elsewhere" for an open app
        // list: the panel never survives a navigation it did not trigger.
        shellPanelOpen = false
        // Toggle (产品决定 2026-12-06): tapping a bar slot whose page is
        // already open leaves it again. Closing is not "opening", so it does
        // not record into recents either.
        // 'board' is a Home layout, not a ViewMode: it renders MONTH through
        // forceBoard wherever the string might leak into this comparison
        // (found on device — a stored calendar:board crashed valueOf).
        val parseMode: (String) -> com.monthbird.app.hub.lan.ViewMode = {
            com.monthbird.app.hub.lan.ViewMode.valueOf(
                (if (it.equals("board", true)) "month" else it).uppercase(),
            )
        }
        val displayed = when {
            screen.startsWith("calendar:") -> parseMode(screen.removePrefix("calendar:"))
            screen == "home" -> parseMode(homeMode)
            else -> viewMode
        }
        val targetMode = when {
            entry.target.startsWith("mode:table") -> com.monthbird.app.hub.lan.ViewMode.TABLE
            entry.target.startsWith("mode:checklist") -> com.monthbird.app.hub.lan.ViewMode.CHECKLIST
            entry.target.startsWith("mode:") -> com.monthbird.app.hub.lan.ViewMode.valueOf(
                entry.target.removePrefix("mode:").uppercase(),
            )
            else -> null
        }
        // Toggle (产品决定 2026-12-06): tapping the entry of the view already
        // on screen — including Home's own fixed view — just leaves it.
        val alreadyThere = when (targetMode) {
            null -> screen == entry.target
            else -> screen == "home" && displayed == targetMode ||
                screen == "calendar:" + targetMode.name.lowercase()
        }
        if (alreadyThere) {
            screen = "home"
        } else {
        if (entry.def.kind == com.monthbird.app.ui.shell.EntryKind.ACTION) {
            // ACTION discipline (§2.1): each one walks an existing path — the
            // screensaver's own trigger, the sleep brightness path, refresh(),
            // the briefing scheduler — nothing button-only.
            runAction(entry)
        } else {
        // One record feeds the recent slot and the panel's left column (§5).
        // Actions and quick controls never record (产品决定 2026-12-06).
        vm.recordShellUse(entry.def.id)
            // "mode:<viewMode>[:<id>]" lands on the calendar screen in that
            // mode; the singleton-page rule is untouched — it is still `screen`.
            val target = entry.target
            when {
                target.startsWith("mode:table") -> {
                    val id = target.removePrefix("mode:table:")
                    if (id.isNotEmpty() && id != target) vm.selectTable(id)
                    vm.setViewMode(com.monthbird.app.hub.lan.ViewMode.TABLE)
                    screen = "home"
                }
                target.startsWith("mode:checklist") -> {
                    val id = target.removePrefix("mode:checklist:")
                    if (id.isNotEmpty() && id != target) vm.selectChecklist(id)
                    vm.setViewMode(com.monthbird.app.hub.lan.ViewMode.CHECKLIST)
                    screen = "home"
                }
                // 月视图 / 周视图 / 时间轴 are independent pages (产品决定
                // 2026-12-06); they share the event set with Home, so the
                // month you page to stays paged when you go back.
                target == "mode:month" || target == "mode:week" || target == "mode:timeline" ||
                    target == "mode:year" || target == "mode:day" -> {
                    vm.setViewMode(
                        com.monthbird.app.hub.lan.ViewMode.valueOf(
                            target.removePrefix("mode:").uppercase(),
                        )
                    )
                    screen = target.replaceFirst("mode:", "calendar:")
                }
                else -> screen = target
            }
        }
        }
    }

    // The wall is one Box so the shell's overlays can be siblings of the
    // Column instead of children of it: an overlay inside the Column measured
    // full-screen and shoved the bar across the panel (found on device).
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    // Immersive glass (产品决定 2026-12-06): every page keeps the bar's
    // height as its top pad — the glass shows the page background through,
    // but no page text runs under the bar's own controls.
    val contentTopPad = statusInset
    // The view the status bar's arrows and title talk to: Home's fixed view
    // on home, the opened view on a calendar page (产品决定 2026-12-06).
    val displayedMode = when {
        screen.startsWith("calendar:") -> com.monthbird.app.hub.lan.ViewMode.valueOf(
            screen.removePrefix("calendar:").uppercase(),
        )
        // "board" is not a ViewMode: home shows the widget board with the
        // month as its paging axis.
        screen == "home" -> com.monthbird.app.hub.lan.ViewMode.valueOf(
            if (homeMode == "board") "MONTH" else homeMode.uppercase(),
        )
        else -> viewMode
    }
    androidx.compose.foundation.layout.Column(
        Modifier
            .fillMaxSize()
            .padding(top = contentTopPad)
            // Classic gesture navigation, in-app: edge swipe = back, bottom
            // swipe up = home. The frame has no system UI, and a third-party
            // app cannot inject system input, so these are the app's own
            // callbacks. Enabled only on sub-screens: on home there is nothing
            // to go back to, and swallowing the gesture there would break the
            // grid's month swipe.
            .edgeNavigation(
                // Panels first (SHELL_NAV §3): a back gesture while the app
                // list or the pinned editor is up closes that panel — it must
                // never exit the page underneath.
                onBack = {
                    when {
                        shellEditMode -> shellEditMode = false
                        shellPanelOpen -> shellPanelOpen = false
                        screen != "home" -> goBack()
                    }
                },
                onHome = {
                    screen = "home"
                    shellPanelOpen = false
                    shellEditMode = false
                    lastInteraction = System.currentTimeMillis()
                },
                enabled = screen != "home" || shellPanelOpen || shellEditMode,
            )
            // Any interaction on the home screen postpones the screensaver and
            // wakes the wall from sleep.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        lastInteraction = System.currentTimeMillis()
                        // The first touch after sleep is a wake, not a tap: it
                        // must not also select a day or open a screen, because
                        // the person touching a dark panel was reaching for the
                        // light and cannot see what they hit. Consumed here, in
                        // the Main pass, which reaches the parent before the
                        // grid — so the same gesture cannot do both.
                        if (sleeping) {
                            sleeping = false
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
    ) {
        if (screen == "home" || screen.startsWith("calendar:")) {
            if (screen == "home") {
                // Kiosk: BACK must not drop the wall out to the launcher.
                androidx.activity.compose.BackHandler { }
            }
            // The calendar and the menu share a Box so the menu is a true
            // overlay. As a sibling of CalendarScreen in the Column it was a
            // non-weighted child asking for fillMaxSize, which is measured
            // before weight() children — so the calendar got zero height and
            // the wall went blank the moment the menu opened.
            Box(Modifier.weight(1f)) {
                CalendarScreen(
                    vm,
                    Modifier.fillMaxSize(),
                    // The empty state jumps straight to subscriptions — the
                    // setup card is the onboarding, no dead-end index page.
                    onOpenSettings = { screen = "settings:calendar" },
                    onOpenDetail = onOpenDetail,
                    // Home renders its own fixed view (产品决定 2026-12-06);
                    // a calendar page renders the view it was opened for.
                    // Both bind to the same event set and selected date.
                    modeOverride = displayedMode,
                    onOpenView = { m -> screen = "calendar:" + m.name.lowercase() },
                    forceBoard = screen == "home" && homeMode == "board",
                    fixedHome = screen == "home" && homeMode != "board",
                )
                // What the wall just heard, in the corner and dismissible.
                // Also covers the moment after a bare wake phrase, when there is
                // nothing recognised yet: the strip then says "go ahead", which
                // is the feedback that tells a person the wall is waiting.
                if (voiceWakeOn) {
                    val status = lastStatus
                    val text = heardText
                    if (text != null) {
                        com.monthbird.app.ui.HeardStrip(
                            heard = text,
                            awaiting = status ==
                                com.monthbird.app.speech.VoiceInput.Status.AWAITING_REQUEST,
                            onDismiss = { heardText = null },
                        )
                    } else if (status == com.monthbird.app.speech.VoiceInput.Status.AWAITING_REQUEST) {
                        com.monthbird.app.ui.AwaitingStrip()
                    }
                }
            }
        } else if (screen == "weather") {
            // WEATHER_PAGE v1.0: a singleton page inside the shell — the bar
            // stays, so the page owns only the content band. Back (edge or
            // header) lands home.
            androidx.activity.compose.BackHandler { screen = "home" }
            Box(Modifier.weight(1f)) {
                com.monthbird.app.ui.WeatherPage(vm)
            }
        } else {
            // Weighted, not fillMaxSize: settings is now a sibling of the shell
            // bar, and an unweighted fillMaxSize child is measured before the
            // weighted ones — it would push the bar off the panel.
            Box(Modifier.weight(1f)) {
                SettingsScreen(
                    vm,
                    page = screen.removePrefix("settings").removePrefix(":").ifEmpty { null },
                    onOpenPage = { page ->
                        screen = if (page.isEmpty()) "settings" else "settings:$page"
                    },
                    // Leaving settings is its own direction. `onOpenPage(null)` used
                    // to mean both "show the index" and "go back", so BACK on the
                    // index re-entered the index: the wall could open settings and
                    // never return to the calendar by its own back control.
                    onClose = { screen = "home" },
                    onRunPerf = { perfRequest = it; screen = "home" },
                )
            }
        }
        // The bar keeps its slot in the layout, but is *drawn* on the top
        // layer (层级 2026-12-06): the scrim runs between content and bars,
        // so the bar stays undimmed and touchable while the picker is open.
        Spacer(Modifier.height(com.monthbird.app.ui.shell.shellBarHeight(navHeightDp)))
        }
        // Pins that reference an ACTION id (pinned before the move to the
        // status bar) — or any id the registry no longer resolves (a deleted
        // parameterised table) — keep their positional slot but render empty,
        // and the picker's "full" verdict must count the SAME sanitized
        // list, or a ghost pin greys the whole list while the bar still
        // shows a free slot (found on device 2026-12-06).
        val barPinned = shellPinned.map { id ->
            val entry = shellEntries.firstOrNull { it.def.id == id }
            if (entry == null ||
                entry.def.kind == com.monthbird.app.ui.shell.EntryKind.ACTION) "" else id
        }
        // Repair the store, not just the render: a stale pin (e.g. the old
        // "page.calendar" seed the registry renamed) occupies a real slot,
        // so addShellPinned finds no blank and silently refuses every new
        // pin while the bar shows a free slot (found on device 2026-12-06).
        // Unpinning blanks exactly that positional slot.
        androidx.compose.runtime.LaunchedEffect(shellPinned) {
            shellPinned.forEachIndexed { i, raw ->
                if (raw.isNotBlank() && barPinned.getOrNull(i).isNullOrBlank()) {
                    vm.unpinShellEntry(raw)
                }
            }
        }
        // Overlays: scrim + picker, under the bars.
        com.monthbird.app.ui.shell.ShellPanels(
            entries = shellEntries,
            recents = shellRecents,
            pinned = barPinned,
            navHeightDp = navHeightDp,
            statusInset = statusInset,
            panelOpen = shellPanelOpen,
            onPanelOpenChange = { shellPanelOpen = it },
            editMode = shellEditMode,
            onEditModeChange = { shellEditMode = it },
            onOpen = openEntry,
            onPin = { id -> vm.pinShellEntry(id) },
            onUnpin = { id -> vm.unpinShellEntry(id) },
            actionEdit = shellActionEdit,
            onActionEditChange = { shellActionEdit = it },
            actions = shellActions,
            onActionAdd = { id -> vm.addShellAction(id) },
            homeModeEdit = shellHomeModeEdit,
            onHomeModeEditChange = { shellHomeModeEdit = it },
            homeMode = homeMode,
            onHomeModeSelect = { mode ->
                vm.setHomeMode(mode)
                shellHomeModeEdit = false
            },
            userEdit = shellUserEdit,
            onUserEditChange = { shellUserEdit = it },
            users = shellUsers,
            currentUserId = shellCurrentUserId,
            onSelectUser = { id ->
                vm.setCurrentUser(id)
                shellUserEdit = false
            },
            nextUpEdit = shellNextUpEdit,
            onNextUpEditChange = { shellNextUpEdit = it },
            nextUpAnchorX = nextUpAnchorX,
            nextUpChoices = importantChoicesState,
            nextUpSource = nextUpBindingState.first,
            nextUpItem = nextUpBindingState.second,
            onPickSource = { key ->
                vm.setNextUpSource(key)
                if (key == "event" || key == "any") vm.setNextUpItem("")
            },
            onPickItem = { id -> vm.setNextUpItem(id) },
        )
        // Status bar, top layer (层级): drawn after the panels so the scrim
        // runs below it; the calendar scrolls behind the glass. Its measured
        // height is the scrim's top inset.
        com.monthbird.app.ui.WallStatusBar(
            vm,
            onOpenSettings = { screen = "settings" },
            // ASSISTANT_IDENTITY §5/§7: orb taps land on 设置 → 助手.
            onOpenAssistantSettings = { screen = "settings:assistant" },
            displayMode = displayedMode,
            islandMessage = islandMessage,
            // 快控槽整体下架 (产品 2026-12-08): 槽位里的图标 (屏保/睡眠/刷新/
            // 简报) 还是占位实现，开源版先不露出；ActionSlots 的代码保留,
            // 等每个动作做成后才回归。
            actions = emptyList(),
            actionEntries = emptyList(),
            onRunAction = { runAction(it) },
            onEditActions = { shellActionEdit = true },
            onEditUser = { shellUserEdit = !shellUserEdit },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(2f)
                .onSizeChanged { statusInset = with(density) { it.height.toDp() } },
        )
        // ASSISTANT_VOICE ch.2 + RESULT_CARD ch.3 + INPUT ch.4: echo band /
        // skeleton / result card / input bar, one fixed column at y=204,
        // above every page (zero-jump both axes).
        val voiceTurn by vm.voiceTurn.collectAsState()
        val inputState by vm.input.collectAsState()
        com.monthbird.app.ui.VoiceChainOverlay(
            turn = voiceTurn,
            input = inputState,
            onCardDismiss = { vm.cancelVoice() },
            onEchoTap = { vm.openInput(voiceTurn.transcript) },
            onInputClose = { vm.closeInput() },
            onInputText = { vm.updateInputText(it) },
            onInputSubmit = { vm.submitInput() },
            // ch3 mock: apply lands the applied form-A state, scope re-queries;
            // undo/cancel/candidate collect the card. The real executor
            // (WallToolExecutor) replaces these when the chain is wired up.
            onCardAction = { action ->
                when {
                    action == "undo" -> vm.undoAdd() // WRITE card: remove what was added
                    action == "delete" -> vm.confirmRemove() // CONFIRM card: run the pending remove_event
                    action.startsWith("apply") -> vm.applySettingsCard(action)
                    action == "scope" -> vm.requeryMock()
                    else -> vm.cancelVoice()
                }
            },
            modifier = Modifier.align(Alignment.TopStart).zIndex(3f),
        )
        // The bar itself, top layer, back at the bottom of the screen.
        com.monthbird.app.ui.shell.ShellBar(
            entries = shellEntries,
            recents = shellRecents,
            pinned = barPinned,
            navHeightDp = navHeightDp,
            panelOpen = shellPanelOpen,
            onPanelOpenChange = { shellPanelOpen = it },
            editMode = shellEditMode,
            onEditModeChange = { shellEditMode = it },
            onOpen = openEntry,
            onHome = { screen = "home" },
            navInfoDate = shellInfoDate,
            nextUp = nextUpState,
            navInfoTemp = shellInfoTemp,
            navInfoGlyph = shellInfoGlyph,
            onOpenWeather = { screen = "weather" },
            nextUpEdit = shellNextUpEdit,
            onNextUpEditChange = { shellNextUpEdit = it },
            onNextUpAnchor = { nextUpAnchorX = it },
            gap = navGap,
            applistSlot = navApplistSlot,
            onSwapCell = { a, b -> vm.swapShellCell(a, b) },
            homeMode = homeMode,
            atHome = screen == "home",
            onHomeModeEdit = { shellHomeModeEdit = true },
            onPin = { id -> vm.pinShellEntry(id) },
            onUnpin = { id -> vm.unpinShellEntry(id) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** Settings.
 *  Wide landscape (≥960dp): two scrolling columns, every section visible at
 *  once — there is room, so hiding things behind sub-pages would just add
 *  taps. Narrow (portrait/phone): an index plus one section per page. */
@Composable
private fun SettingsScreen(
    vm: MonthbirdViewModel,
    page: String?,
    onOpenPage: (String) -> Unit,
    onRunPerf: (String) -> Unit = {},
    /** Leaves settings for the wall. Back on the index means this, not "index". */
    onClose: () -> Unit = {},
) {
    val role by vm.role.collectAsState()
    val reminders by vm.reminders.collectAsState()
    // Section-page marks: a plain holder, not state — it is written during
    // draw and must not trigger recomposition.
    val pendingPageMark = remember { arrayOfNulls<String>(1) }
    // BACK is owned one level up (see goBack in WallRoleScreen): a sub-page
    // returns to the index, the index returns home.
    val goBack: () -> Unit = { if (page == null) onClose() else onOpenPage("") }
    androidx.activity.compose.BackHandler(onBack = goBack)

    val title = when (page) {
        null -> stringResource(R.string.settings_title)
        "calendar" -> stringResource(R.string.feeds_title)
        "members" -> stringResource(R.string.members_title)
        "reminders" -> stringResource(R.string.event_reminders)
        "display" -> stringResource(R.string.display_language)
        "screensaver" -> stringResource(R.string.screensaver_title)
        "voice" -> stringResource(R.string.voice_title)
        "assistant" -> stringResource(R.string.assistant_title)
        "layout" -> stringResource(R.string.home_layout_title)
        "message" -> stringResource(R.string.message_board)
        "weather" -> stringResource(R.string.weather)
        "device" -> stringResource(R.string.device_section)
        "connection" -> stringResource(R.string.pair_controller)
        "about" -> stringResource(R.string.about_title)
        else -> stringResource(R.string.settings_diagnostics)
    }
    Column(
        Modifier
            .fillMaxSize()
            .drawWithContent {
                com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("settings")
                pendingPageMark[0]?.let {
                    com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame(it)
                    pendingPageMark[0] = null
                }
                drawContent()
            }
    ) {
        SettingsHeader(title, onBack = goBack)
        BoxWithConstraints(
            Modifier.weight(1f).imePadding().fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
        // Two columns on a wide screen (PERSONAL_HOME §3.2): the decision is
        // measured available width, not orientation — the same panel turned
        // 90° can cross the threshold, and a fixed-dp guess is the same class
        // of mistake as fixed margins.
        val twoColumn = maxWidth >= 960.dp
        if (twoColumn) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(340.dp).fillMaxHeight()) {
                    SettingsIndex(
                        onOpen = onOpenPage,
                        selected = page,
                    )
                }
                Box(Modifier.weight(1f)) {
                    if (page == null) {
                        Text(
                            stringResource(R.string.settings_pick_section),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        Column(
                            Modifier
                                .widthIn(max = 900.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        ) {
                            SettingsBody(page, vm, role, reminders, onRunPerf, pendingPageMark, onOpenPage)
                            Spacer(Modifier.height(Spacing.l))
                        }
                    }
                }
            }
        } else if (page == null) {
            SettingsIndex(onOpen = { target ->
                val mark = "settings:$target"
                com.monthbird.app.perf.PerfBaseline.interactionStart(mark)
                pendingPageMark[0] = mark
                onOpenPage(target)
            })
        } else {
            Column(
                Modifier
                    .widthIn(max = 900.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                SettingsBody(page, vm, role, reminders, onRunPerf, pendingPageMark, onOpenPage)
                Spacer(Modifier.height(Spacing.l))
            }
        }
    }
    }
}

/** The section bodies, shared by both layouts. [page] == null is the caller's
 *  problem — the narrow layout shows the index, the wide one a placeholder. */
@Composable
private fun SettingsBody(
    page: String?,
    vm: MonthbirdViewModel,
    role: String?,
    reminders: Boolean,
    onRunPerf: (String) -> Unit,
    pendingPageMark: Array<String?>,
    onOpenPage: (String) -> Unit = {},
) {
    when (page) {
                null -> {}
                "calendar" -> FeedsScreen(vm)
                "members" -> com.monthbird.app.ui.MembersCard(
                    vm,
                    onOpenCalendars = { onOpenPage("calendar") },
                )
                "display" -> {
                    com.monthbird.app.ui.ScreenBehaviourSection(vm)
                    Spacer(Modifier.height(Spacing.l))
                    DisplaySettings(vm)
                }
                // Reminders are a household fact (Attribution.HUB): they ring
                // for the family, not for this panel, so they get their own
                // page under 这个家 instead of hiding on a screen page.
                "reminders" -> {
                    RemindersSwitch(reminders) { vm.setReminders(it) }
                    Spacer(Modifier.height(Spacing.l))
                    com.monthbird.app.ui.AlarmCard(vm)
                }
                // Sleep shares this page with the screensaver: they are the two
                // ways the wall goes quiet, they read as one question to a
                // person ("what does it do when nobody is using it?"), and the
                // order on the page is the order they fire in.
                "screensaver" -> {
                    ScreensaverCard(vm)
                    Spacer(Modifier.height(Spacing.l))
                    com.monthbird.app.ui.SleepCard(vm)
                }
                // Voice shares the "what does it do when nobody is using it"
                // question with the screensaver and sleep, but it is not a
                // silence feature — it speaks — so it gets its own line under
                // the screensaver pair rather than inside it.
                "voice" -> {
                    com.monthbird.app.ui.VoiceCard(vm)
                    Spacer(Modifier.height(Spacing.l))
                    com.monthbird.app.ui.WakeCard(vm)
                }
                "assistant" -> com.monthbird.app.ui.AssistantCard(vm)
                "layout" -> com.monthbird.app.ui.HomeLayoutCard(vm)
                "message" -> MessagesSection(vm)
                "weather" -> WeatherCard(vm)
                "device" -> {
                    DeviceSection(vm)
                    RoleFooter(role) { vm.setRole(it) }
                }
                "connection" -> {
                    PairingCard()
                    com.monthbird.app.ui.RelaySection()
                }
                "about" -> AboutSettings(vm)
        else -> {
            val displayZone by vm.timezone.collectAsState()
            com.monthbird.app.ui.SelfCheckSection(role, displayZone)
            com.monthbird.app.ui.GeoFixSection(vm)
            CrashCard(vm)
            PerfBaselineCard(onRun = onRunPerf)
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
private fun RoleFooter(role: String?, onChangeRole: (String) -> Unit) {
    // Current usage lives in Settings (ONBOARDING §3). The chooser here must
    // offer the mirror even though the first-run picker does not: a second
    // panel's owner reaches this row, a first-run user sees ownership only.
    var open by remember { mutableStateOf(false) }
    val label = stringResource(
        when (role) {
            MonthbirdApp.ROLE_WALL -> R.string.role_wall_title
            MonthbirdApp.ROLE_CONTROL -> R.string.role_control_title
            else -> R.string.role_display_title
        },
    )
    SettingsSection {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.this_device_is, label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { open = true }) {
                Text(stringResource(R.string.change_role))
            }
        }
    }
    if (open) {
        var selected by remember(role) { mutableStateOf(role) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.which_device)) },
            text = {
                Column {
                    listOf(
                        MonthbirdApp.ROLE_WALL to R.string.role_wall_title,
                        MonthbirdApp.ROLE_CONTROL to R.string.role_control_title,
                        MonthbirdApp.ROLE_DISPLAY to R.string.role_display_title,
                    ).forEach { (id, titleRes) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { selected = id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = selected == id,
                                onClick = { selected = id },
                            )
                            Text(stringResource(titleRes))
                        }
                    }
                    Spacer(Modifier.height(Spacing.s))
                    Text(
                        stringResource(R.string.ownership_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = selected != null,
                    onClick = {
                        selected?.let(onChangeRole)
                        open = false
                    },
                ) { Text(stringResource(R.string.done)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { open = false },
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun SettingsIndex(
    onOpen: (String) -> Unit,
    selected: String? = null,
) {
    // Top-level groups come from the catalog's attribution dimension
    // (PERSONAL_HOME §3.1): 这个家 are facts the whole household shares,
    // 这块屏 are per-panel, 本机 is pairing/diagnostics/about.
    val rows = listOf(
        // ---- 这个家: whole-household facts (Attribution.HUB) ----
        com.monthbird.app.ui.SettingsIndexView.Row(
            "calendar",
            stringResource(R.string.feeds_title),
            stringResource(R.string.settings_calendar_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "members",
            stringResource(R.string.members_title),
            stringResource(R.string.settings_members_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "reminders",
            stringResource(R.string.event_reminders),
            stringResource(R.string.settings_reminders_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "voice",
            stringResource(R.string.voice_title),
            stringResource(R.string.settings_voice_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "assistant",
            stringResource(R.string.assistant_title),
            stringResource(R.string.settings_assistant_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "weather",
            stringResource(R.string.weather),
            stringResource(R.string.settings_weather_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "message",
            stringResource(R.string.message_board),
            stringResource(R.string.settings_message_summary),
        ),
        // ---- 这块屏: per-panel (Attribution.SCREEN) ----
        com.monthbird.app.ui.SettingsIndexView.Row(
            "layout",
            stringResource(R.string.home_layout_title),
            stringResource(R.string.settings_home_layout_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "display",
            stringResource(R.string.display_language),
            stringResource(R.string.settings_display_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "screensaver",
            stringResource(R.string.screensaver_title),
            stringResource(R.string.settings_screensaver_summary),
        ),
        // ---- 本机 ----
        com.monthbird.app.ui.SettingsIndexView.Row(
            "device",
            stringResource(R.string.device_section),
            stringResource(R.string.settings_device_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "connection",
            stringResource(R.string.pair_controller),
            stringResource(R.string.settings_connection_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "diagnostics",
            stringResource(R.string.settings_diagnostics),
            stringResource(R.string.settings_diagnostics_summary),
        ),
        com.monthbird.app.ui.SettingsIndexView.Row(
            "about",
            stringResource(R.string.about_title),
            stringResource(R.string.settings_about_summary),
        ),
    )
    val palette = com.monthbird.app.ui.theme.gridPaletteOf(
        com.monthbird.app.ui.theme.LocalAppPalette.current
    )
    val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
    val uiScale = com.monthbird.app.ui.theme.LocalUiScale.current
    val cardColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f).toArgb()
    val groupTitles = listOf(
        stringResource(R.string.settings_group_home),
        stringResource(R.string.settings_group_screen),
        stringResource(R.string.settings_group_device),
    )

    // Classic View: nine rows are ~45 Compose text nodes, which measured the
    // largest chunk of the settings-open frame on the reference panel.
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { context -> com.monthbird.app.ui.SettingsIndexView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : com.monthbird.app.ui.SettingsIndexView.Listener {
                override fun onOpen(key: String) = onOpen(key)
                override fun onPress(key: String) {
                    com.monthbird.app.perf.PerfBaseline.interactionStart("settings:$key")
                }
            }
            view.setSelected(
                rows.indexOfFirst { it.key == selected }.takeIf { it >= 0 },
            )
            view.setModel(
                com.monthbird.app.ui.SettingsIndexView.Model(
                    rows = rows,
                    groups = groupTitles.mapIndexed { g, t ->
                        com.monthbird.app.ui.SettingsIndexView.Group(
                            t, intArrayOf(0, 7, 10)[g],
                        )
                    },
                    cardColor = cardColor,
                    fontScale = fontScale,
                    uiScale = uiScale,
                )
            )
        },
    )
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

// ---- debug-only performance baseline --------------------------------------

private const val ACTION_PERF_START = "com.monthbird.app.PERF_START"
private const val ACTION_PERF_STOP = "com.monthbird.app.PERF_STOP"
private const val ACTION_PERF_SETUP = "com.monthbird.app.PERF_SETUP"
private const val ACTION_PERF_LOG_ON = "com.monthbird.app.PERF_LOG_ON"
private const val ACTION_PERF_LOG_OFF = "com.monthbird.app.PERF_LOG_OFF"

/**
 * Debug-only entry point for the scripted baseline. The suite needs the wall
 * visible, so the buttons bounce back to the home screen and the run starts
 * from there ([perfRequest]) rather than from inside Settings.
 */
@Composable
private fun PerfBaselineCard(onRun: (String) -> Unit) {
    if (!BuildConfig.DEBUG) return
    var logging by remember { mutableStateOf(com.monthbird.app.perf.PerfBaseline.enabled) }
    SettingsSection(title = "性能基线（调试）") {
        SettingSwitchRow(
            title = "基线日志开关",
            checked = logging,
            onChange = {
                logging = it
                com.monthbird.app.perf.PerfBaseline.setEnabled(it)
            },
            description = "开启后记录 MBPerf / MBBase 打点，供 adb 脚本采集；发布版无此开关",
        )
        Column(Modifier.fillMaxWidth().padding(top = Spacing.s)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                TextButton(onClick = { onRun("all") }) { Text("全部") }
                TextButton(onClick = { onRun("month") }) { Text("月翻转") }
                TextButton(onClick = { onRun("week") }) { Text("周翻转") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                TextButton(onClick = { onRun("crud") }) { Text("增删改") }
                TextButton(onClick = { onRun("settings") }) { Text("设置项") }
            }
            Text(
                "运行时会回到挂墙页并自动翻页，约 1–2 分钟；结束后结果在 logcat 的 MBBase 标签。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
