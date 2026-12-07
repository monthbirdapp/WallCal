package com.monthbird.app.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.monthbird.app.OnboardingScreen
import com.monthbird.app.RoleCard
import com.monthbird.app.lan.ControlServer
import com.monthbird.app.MonthbirdApp
import com.monthbird.app.R
import com.monthbird.app.control.PairInfo
import com.monthbird.app.control.localLanAddress
import com.monthbird.app.control.qrBitmap
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.relay.RelayBinder
import com.monthbird.app.lan.AndroidHubStore
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The first-run flow (FIRST_RUN.md): only questions that have no other good
 * moment, in an order where every consent comes before the decision it
 * precedes. Three rules the file is built around:
 *
 *  - **One screen, one question.** Each step states what it asks and offers
 *    at most a continue and a skip.
 *  - **A killed process resumes, not replays.** Every step writes
 *    `in:<step>` into the onboarding record; the initial step is seeded from
 *    it. Only [MonthbirdViewModel.completeWizard] writes `done`, and that is
 *    the only state that keeps these screens away forever.
 *  - **Skips say what they skip.** A skip button whose whole text is "skip"
 *    teaches nothing; each one names where the missed thing lives later.
 */
// ---------------------------------------------------------------------------
// Shared scaffolding
// ---------------------------------------------------------------------------

/** Common first-run chrome: centred column, readable measure, one action row. */
private fun Modifier.firstRunPane() = fillMaxSize().padding(Spacing.xl)

@Composable
private fun StepScaffold(
    title: String,
    body: String? = null,
    content: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    Column(
        Modifier.firstRunPane().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        if (body != null) {
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        content()
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) { actions() }
    }
}

/** One centred action button, the shape every step's continue/skip pair takes. */
@Composable
private fun NextButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) { Text(label) }
}

// ---------------------------------------------------------------------------
// Prefix shared by both ends: intro -> privacy -> ability -> ownership
// ---------------------------------------------------------------------------

/**
 * Steps 0-3: intro, privacy, ability, then the ownership picker. The step is
 * seeded from the onboarding record so a killed process resumes; a legacy
 * install that already agreed enters at the picker, not at the intro.
 */
@Composable
fun FirstRunPrefix(vm: MonthbirdViewModel) {
    val record by vm.onboardingRecord.collectAsState()
    val accepted by vm.privacyAcceptedVersion.collectAsState()
    var step by rememberSaveable {
        mutableStateOf(
            when {
                record.startsWith("in:") &&
                    record.removePrefix("in:") in listOf("intro", "privacy", "ability") ->
                    record.removePrefix("in:")
                accepted == SettingsStore.PRIVACY_VERSION -> "ownership"
                else -> "intro"
            }
        )
    }
    LaunchedEffect(step) {
        if (step != "ownership") vm.onboardingStep(step)
    }

    when (step) {
        "privacy" -> PrivacyStep(vm, onAccepted = { step = "ability" })
        "ability" -> AbilityStep(vm, onDone = { step = "ownership" })
        "ownership" -> OnboardingScreen(vm)
        else -> IntroStep(vm, onDone = { step = "privacy" })
    }
}

/** Step 0: what this thing is, plus the rotate button that fixes a sideways mount. */
@Composable
private fun IntroStep(vm: MonthbirdViewModel, onDone: () -> Unit) {
    val rotation by vm.rotation.collectAsState()
    val context = LocalContext.current
    Box(Modifier.firstRunPane()) {
        // FIRST_RUN §5.3: a sideways-mounted panel cannot read the onboarding,
        // let alone find the rotation setting. This is the one repair control
        // in the flow — it writes the same `rotation` value the settings page
        // does, and it is deliberately in the corner, not in the text.
        val cycle = remember(rotation) {
            when (rotation) {
                "0" -> "90"; "90" -> "180"; "180" -> "270"; "270" -> "auto"; else -> "90"
            }
        }
        TextButton(
            onClick = { vm.setRotation(cycle) },
            modifier = Modifier.align(Alignment.TopEnd),
        ) { Text(stringResource(R.string.first_run_rotate, cycle)) }

        Column(
            Modifier.fillMaxSize().padding(Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
        ) {
            Text(
                stringResource(R.string.first_run_intro_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.first_run_intro_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.first_run_intro_private),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Spacing.m))
            NextButton(stringResource(R.string.continue_label)) { onDone() }
        }
    }
}

/** Step 1: the full privacy text, ending in the one required consent. */
@Composable
private fun PrivacyStep(vm: MonthbirdViewModel, onAccepted: () -> Unit) {
    val context = LocalContext.current
    val text = remember(context) {
        runCatching {
            context.resources.openRawResource(R.raw.privacy)
                .bufferedReader().use { it.readText() }
        }.getOrDefault("")
    }
    StepScaffold(
        title = stringResource(R.string.first_run_privacy_title),
        body = stringResource(R.string.first_run_privacy_lead),
        content = {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = {
            // Not skippable (FIRST_RUN §2.2): consent precedes the irreversible
            // ownership choice, so there is nothing to skip to.
            NextButton(stringResource(R.string.first_run_privacy_agree)) {
                vm.acceptPrivacy()
                onAccepted()
            }
        },
    )
}

/** Step 2: what this device can do — shown, never asked (FIRST_RUN §3.1). */
@Composable
private fun AbilityStep(vm: MonthbirdViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    // Same sources the diagnostic page uses, filtered to the rows that change
    // the next decision: a missing speaker or decoder changes what the user
    // can expect from voice briefings and the photo/video screensaver.
    val caps = remember(context) {
        com.monthbird.app.data.Capabilities.let {
            listOf(
                // (label, consequence, state) with state: true / false / null = "?"
                Triple(
                    context.getString(R.string.ability_speaker),
                    context.getString(R.string.ability_speaker_why),
                    runCatching { it.hasSpeaker(context) }.getOrNull(),
                ),
                Triple(
                    context.getString(R.string.ability_camera),
                    context.getString(R.string.ability_camera_why),
                    runCatching { it.hasRearCamera(context) }.getOrNull(),
                ),
                Triple(
                    context.getString(R.string.ability_vibrator),
                    context.getString(R.string.ability_vibrator_why),
                    runCatching { it.hasVibrator(context) }.getOrNull(),
                ),
                Triple(
                    context.getString(R.string.ability_h264),
                    context.getString(R.string.ability_h264_why),
                    runCatching { it.hasHardwareH264Decoder() }.getOrNull(),
                ),
            )
        }
    }
    // System TTS voices are a "?": the engine exists, whether a Chinese voice
    // is installed is a system setting this app cannot grant.
    val chineseVoice = produceState<Boolean?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val tts = android.speech.tts.TextToSpeech(context) { }
                // The constructor callback races this read on some engines;
                // isLanguageAvailable still answers from the engine's data.
                val r = tts.isLanguageAvailable(java.util.Locale.SIMPLIFIED_CHINESE)
                tts.shutdown()
                r >= android.speech.tts.TextToSpeech.LANG_AVAILABLE
            }.getOrNull()
        }
    }
    StepScaffold(
        title = stringResource(R.string.first_run_ability_title),
        body = stringResource(R.string.first_run_ability_lead),
        content = {
            caps.forEach { (label, why, ok) ->
                AbilityRow(label, why, ok)
            }
            AbilityRow(
                context.getString(R.string.ability_tts),
                context.getString(R.string.ability_tts_why),
                chineseVoice.value,
            )
        },
        actions = {
            // One action: this screen asks nothing, so it has nothing to skip.
            NextButton(stringResource(R.string.continue_label)) { onDone() }
        },
    )
}

/** ✓ works / ✗ cannot / ? not knowable here — "cannot" and "not allowed" stay apart. */
@Composable
private fun AbilityRow(label: String, why: String, ok: Boolean?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (ok) {
                true -> "✓"; false -> "✗"; null -> "?"
            },
            style = MaterialTheme.typography.titleLarge,
            color = when (ok) {
                true -> MaterialTheme.colorScheme.primary
                false -> MaterialTheme.colorScheme.error
                null -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.width(40.dp),
        )
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                why,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Wall branch: source (join / own) -> admin -> weather
//
// ICS is deliberately NOT a step here: an ICS link is personal content, and a
// wall with no imported calendar still shows a full calendar (2026-12-06
// product decision). Content is added later from Settings - Subscriptions.
// ---------------------------------------------------------------------------

@Composable
fun WallFirstRun(vm: MonthbirdViewModel) {
    val record by vm.onboardingRecord.collectAsState()
    val resumed = record.removePrefix("in:")
    var step by rememberSaveable {
        mutableStateOf(if (resumed in listOf("source", "join", "admin", "weather")) resumed else "source")
    }
    LaunchedEffect(step) { vm.onboardingStep(step) }
    // Reminders need the notification permission; asked once here (FIRST_RUN
    // blocker #6 - the old code asked in two places and a wall unit saw both).
    val context = LocalContext.current
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { }
        LaunchedEffect(Unit) {
            val activity = context as? android.app.Activity ?: return@LaunchedEffect
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    activity, android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    when (step) {
        // Join first: it is the simple path, and the first card read is the
        // one most homes should take (2026-12-06 product decision).
        "source" -> SourceStep(
            onJoin = { step = "join" },
            onSelf = { step = "admin" },
        )
        // A joined wall takes its weather place from its parent, so its flow
        // ends here; only the owning panel is asked where home is.
        "join" -> JoinPanel(onBound = { vm.completeWizard() }, onBack = { step = "source" })
        "admin" -> AdminStep(vm, onDone = { step = "weather" })
        else -> WeatherStep(vm, onDone = { vm.completeWizard() })
    }
}

/** Step 4a: join an existing calendar service, or make this panel hold them. */
@Composable
private fun SourceStep(onJoin: () -> Unit, onSelf: () -> Unit) {
    StepScaffold(
        title = stringResource(R.string.first_run_source_title),
        body = stringResource(R.string.first_run_source_lead),
        content = {
            RoleCard(
                title = stringResource(R.string.first_run_source_join),
                body = stringResource(R.string.first_run_source_join_body),
                onClick = onJoin,
            )
            Spacer(Modifier.height(Spacing.m))
            RoleCard(
                title = stringResource(R.string.first_run_source_self),
                body = stringResource(R.string.first_run_source_self_body),
                onClick = onSelf,
            )
        },
        actions = {},
    )
}

/** Paste-the-code join; the same RelayBinder the settings page uses. */
@Composable
private fun JoinPanel(onBound: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var payload by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RelayBinder.Result?>(null) }
    StepScaffold(
        title = stringResource(R.string.first_run_join_title),
        body = stringResource(R.string.first_run_join_lead),
        content = {
            OutlinedTextField(
                value = payload,
                onValueChange = { payload = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.relay_code_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.relay_address_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            when (val result = outcome) {
                is RelayBinder.Result.Bound -> Text(
                    stringResource(
                        if (result.reachable) R.string.relay_bound
                        else R.string.relay_bound_unreachable,
                        result.label,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                is RelayBinder.Result.Refused -> Text(
                    stringResource(relayRefusalText(result.reason), result.detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                null -> {}
            }
        },
        actions = {
            NextButton(
                stringResource(if (busy) R.string.relay_working else R.string.relay_connect),
                enabled = !busy && payload.isNotBlank(),
            ) {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val server = ControlServer.current
                        if (server == null) {
                            // A wall unit in this flow always serves; this is
                            // the "no server" guard, not a reachable-error.
                            RelayBinder.Result.Refused(RelayBinder.Reason.UNREACHABLE)
                        } else {
                            runCatching {
                                val settings = SettingsStore.get(context)
                                RelayBinder(
                                    store = AndroidHubStore(context, settings),
                                    link = server.relay,
                                    identity = { settings.identity() },
                                ).bind(payload, address)
                            }.getOrElse {
                                // A network exception is almost always the
                                // reason a bind throws; report it as such.
                                RelayBinder.Result.Refused(
                                    RelayBinder.Reason.UNREACHABLE, it.message ?: "",
                                )
                            }
                        }
                    }
                    outcome = result
                    busy = false
                    if (result is RelayBinder.Result.Bound) onBound()
                }
            }
            TextButton(onClick = onBack) {
                Text(stringResource(R.string.first_run_back))
            }
        },
    )
}

/**
 * Step 4b (own path): a household calendar must have an administrator. The
 * natural one is the phone in the owner's pocket; a phone-free local admin
 * account arrives with the approval model (SERVICE_MODEL Section 4.1).
 */
@Composable
private fun AdminStep(vm: MonthbirdViewModel, onDone: () -> Unit) {
    var showingQr by rememberSaveable { mutableStateOf(false) }
    var showingLocal by rememberSaveable { mutableStateOf(false) }
    if (showingLocal) {
        LocalAdminStep(vm, onDone = onDone)
    } else if (!showingQr) {
        StepScaffold(
            title = stringResource(R.string.first_run_admin_title),
            body = stringResource(R.string.first_run_admin_lead),
            content = {
                RoleCard(
                    title = stringResource(R.string.first_run_admin_phone),
                    body = stringResource(R.string.first_run_admin_phone_body),
                    onClick = { showingQr = true },
                )
                Spacer(Modifier.height(Spacing.m))
                // No phone at hand: a local user with a name, a colour and an
                // optional PIN (SERVICE_MODEL 4.3) is a full administrator.
                RoleCard(
                    title = stringResource(R.string.first_run_admin_local),
                    body = stringResource(R.string.first_run_admin_local_body),
                    onClick = { showingLocal = true },
                )
            },
            actions = {
                TextButton(onClick = onDone) {
                    Text(stringResource(R.string.first_run_admin_skip))
                }
            },
        )
    } else {
        PairingQr(vm, onDone = onDone)
    }
}

/** Step 6: where the household is - weather city, timezone only on mismatch. */
@Composable
private fun WeatherStep(vm: MonthbirdViewModel, onDone: () -> Unit) {
    val deviceZone = remember { java.util.TimeZone.getDefault().toZoneId().id }
    val chosenZone by vm.timezone.collectAsState()
    val mismatch = chosenZone.isNotBlank() && chosenZone != deviceZone
    StepScaffold(
        title = stringResource(R.string.first_run_weather_title),
        body = stringResource(R.string.first_run_weather_lead),
        content = {
            // The same card the settings page renders - one search field, one
            // auto-location switch, no second implementation to drift.
            WeatherCard(vm)
            if (mismatch) {
                // FIRST_RUN 3.5: timezone is only worth a question when the
                // answer is surprising; matching zones say nothing.
                Text(
                    stringResource(R.string.first_run_timezone_confirm, chosenZone, deviceZone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { vm.setTimezone(deviceZone) }) {
                    Text(stringResource(R.string.first_run_timezone_fix, deviceZone))
                }
            }
        },
        actions = {
            NextButton(stringResource(R.string.continue_label)) { onDone() }
            TextButton(onClick = onDone) {
                Text(stringResource(R.string.first_run_weather_skip))
            }
        },
    )
}

/** The pairing QR, shared by the admin step and any future in-flow use. */
@Composable
private fun PairingQr(vm: MonthbirdViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val address = remember { localLanAddress() }
    val payload by produceState<com.monthbird.app.pairing.PairingPayload?>(
        initialValue = null, address,
    ) {
        value = if (address == null) null else withContext(Dispatchers.IO) {
            runCatching {
                val settings = SettingsStore.get(context)
                val public = settings.identity().publicIdentity()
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
    StepScaffold(
        title = stringResource(R.string.first_run_pairing_title),
        body = stringResource(R.string.first_run_pairing_lead),
        content = {
            if (address == null) {
                Text(
                    stringResource(R.string.no_wifi),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val qrText = payload?.encode()
                    ?: PairInfo(address, ControlServer.DEFAULT_PORT).encode()
                val bmp = remember(qrText) { qrBitmap(qrText, 640) }
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.pairing_qr_cd, address),
                    modifier = Modifier.height(200.dp),
                )
                Text(
                    "$address:${'$'}{ControlServer.DEFAULT_PORT}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        actions = {
            NextButton(stringResource(R.string.first_run_pairing_done)) { onDone() }
            // The skip names where pairing lives later (FIRST_RUN 3.6): a
            // bare "skip" sends the user hunting for a word they do not know.
            TextButton(onClick = onDone) {
                Text(stringResource(R.string.first_run_pairing_skip))
            }
        },
    )
}

/**
 * The phone-free administrator (SERVICE_MODEL 4.3): a name, a colour, and an
 * optional PIN. The PIN is a child lock, not access control - the hub seals
 * it to its own identity, and a forgotten one is recoverable (phone-side
 * reset now, sealed-blob-by-email fallback planned), so nothing here asks the
 * user to accept an unrecoverable secret.
 */
@Composable
private fun LocalAdminStep(vm: MonthbirdViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableIntStateOf(-1) }
    var pin by rememberSaveable { mutableStateOf("") }
    var pinError by rememberSaveable { mutableStateOf<String?>(null) }
    StepScaffold(
        title = stringResource(R.string.first_run_local_admin_title),
        body = stringResource(R.string.first_run_local_admin_lead),
        content = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.first_run_local_admin_name)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                repeat(UserNode.COLOR_COUNT) { i ->
                    Box(
                        Modifier
                            .size(40.dp)
                            .border(
                                2.dp,
                                if (color == i) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                androidx.compose.foundation.shape.CircleShape,
                            )
                            .padding(4.dp)
                            .background(feedColor(i), androidx.compose.foundation.shape.CircleShape)
                            .clickable { color = i },
                    )
                }
            }
            OutlinedTextField(
                value = pin,
                onValueChange = {
                    pin = it.filter(Char::isDigit).take(8)
                    pinError = null
                },
                singleLine = true,
                label = { Text(stringResource(R.string.first_run_local_admin_pin)) },
                supportingText = {
                    Text(
                        pinError ?: stringResource(R.string.first_run_local_admin_pin_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                isError = pinError != null,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        actions = {
            NextButton(stringResource(R.string.first_run_local_admin_save)) {
                if (pin.isNotEmpty() && pin.length < 4) {
                    pinError = context.getString(R.string.first_run_local_admin_pin_error)
                } else {
                    vm.createLocalAdmin(
                        name = name,
                        colorIndex = if (color < 0) 0 else color,
                        pin = pin,
                    ) { onDone() }
                }
            }
            TextButton(onClick = onDone) {
                Text(stringResource(R.string.first_run_back))
            }
        },
    )
}

// ---------------------------------------------------------------------------
// Personal branch: service relation, then the connect screen takes over
// ---------------------------------------------------------------------------

@Composable
fun ControlFirstRun(vm: MonthbirdViewModel) {
    val record by vm.onboardingRecord.collectAsState()
    var done by rememberSaveable {
        mutableStateOf(record == "done")
    }
    if (done) {
        vm.completeWizard()
        return
    }
    LaunchedEffect(Unit) { vm.onboardingStep("relation") }
    StepScaffold(
        title = stringResource(R.string.first_run_relation_title),
        body = stringResource(R.string.first_run_relation_lead),
        content = {
            RoleCard(
                title = stringResource(R.string.first_run_relation_bind),
                body = stringResource(R.string.first_run_relation_bind_body),
                onClick = {
                    vm.setServiceRelation("bind")
                    // Finding the wall IS the control screen's empty state:
                    // discovery plus the manual address field (AGENTS.md #8).
                    // Completing here hands over to it instead of duplicating
                    // a second discovery UI inside the wizard.
                    vm.completeWizard()
                },
            )
            Spacer(Modifier.height(Spacing.m))
            RoleCard(
                title = stringResource(R.string.first_run_relation_local),
                body = stringResource(R.string.first_run_relation_local_body),
                onClick = {
                    vm.setServiceRelation("local")
                    vm.completeWizard()
                },
            )
            Spacer(Modifier.height(Spacing.m))
            // Visible but not lie-ing: the account path is batch 6. A disabled
            // card states why rather than hiding that the model has a third leg.
            Surface(
                shape = RoundedCornerShape(Spacing.controlSmallRadius),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(Spacing.l)) {
                    Text(
                        stringResource(R.string.first_run_relation_account),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Spacing.s))
                    Text(
                        stringResource(R.string.first_run_relation_account_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        actions = {},
    )
}

/** Maps a typed bind refusal to the same localized strings the settings page uses. */
@Composable
internal fun relayRefusalText(reason: RelayBinder.Reason): Int = when (reason) {
    RelayBinder.Reason.NOT_A_CODE -> R.string.relay_err_not_a_code
    RelayBinder.Reason.BAD_ADDRESS -> R.string.relay_err_bad_address
    RelayBinder.Reason.UNREACHABLE -> R.string.relay_err_unreachable
    RelayBinder.Reason.UNREADABLE -> R.string.relay_err_unreadable
    RelayBinder.Reason.REFUSED -> R.string.relay_err_refused
    RelayBinder.Reason.WRONG_HUB -> R.string.relay_err_wrong_hub
}

/**
 * The one-screen privacy re-confirm for an install whose stored consent
 * version no longer matches the shipped text (FIRST_RUN §5.2). Refusing does
 * not block use; it only means the text's optional promises are not claimed.
 */
@Composable
fun PrivacyReconfirm(vm: MonthbirdViewModel) {
    StepScaffold(
        title = stringResource(R.string.first_run_privacy_update_title),
        body = stringResource(R.string.first_run_privacy_update_lead),
        content = {
            Text(
                stringResource(R.string.first_run_privacy_update_where),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = {
            NextButton(stringResource(R.string.first_run_privacy_agree)) { vm.acceptPrivacy() }
            TextButton(onClick = { /* stay; asked again next launch */ }) {
                Text(stringResource(R.string.first_run_privacy_later))
            }
        },
    )
}
