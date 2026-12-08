package com.monthbird.app.ui

import com.monthbird.app.hub.model.LocalEvents

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.monthbird.app.PerfTrace
import com.monthbird.app.data.AssistantClient
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.data.WallToolExecutor
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.ics.Occurrence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Quiet time after a flip before neighbouring months are expanded. */
private const val PREFETCH_DELAY_MS = 400L

class MonthbirdViewModel(app: Application) : AndroidViewModel(app) {

    private companion object {
        /** Pause before persisting the wall's position; see [rememberPosition]. */
        const val PERSIST_DELAY_MS = 400L
    }

    private val repo = IcsRepository.get(app)
    private val settings = SettingsStore.get(app)

    /**
     * True when this hub is a router to another hub.
     *
     * A router has no subscriptions of its own by definition — its calendar is
     * the parent's — so every "you have not added a calendar yet" prompt would
     * be wrong on it. The wall uses this to show the real (relayed) month
     * instead of the first-run card.
     */
    val followsParent: StateFlow<Boolean> =
        settings.relayParentFlow
            .map { it.isNotBlank() }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    // Declared above every property that reads it: Kotlin runs initializers in
    // source order, so a field referenced by an earlier declaration is still
    // null when that initializer runs. This is the same trap that crashed the
    // checklist store at launch; keeping the dependency first is the fix.
    private val geoLocator = com.monthbird.app.data.GeoLocator.get(app)

    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    private val _selectedDay = MutableStateFlow(LocalDate.now())
    val selectedDay: StateFlow<LocalDate> = _selectedDay.asStateFlow()

    private val _refreshing = MutableStateFlow(true)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    val keepScreenOn: StateFlow<Boolean> = settings.keepScreenOnFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /**
     * Wall visibility sets. They start empty on purpose: until DataStore has
     * emitted, the wall shows nothing rather than briefly painting a private
     * calendar owned by a phone.
     */
    private val onWallUrls: StateFlow<Set<String>> =
        settings.onWallFeedUrlsFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val onWallIds: StateFlow<Set<String>> =
        settings.onWallCalendarIdsFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val feeds: StateFlow<List<String>> =
        combine(repo.feedsFlow, onWallUrls) { urls, onWall ->
            urls.filter { it in onWall }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val subscriptions: StateFlow<List<com.monthbird.app.hub.model.FeedSubscription>> =
        combine(repo.subscriptionsFlow, onWallUrls) { subs, onWall ->
            subs.filter { it.url in onWall }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Paired members and their per-wall appearance. */
    val memberProfiles: StateFlow<List<com.monthbird.app.hub.model.MemberProfile>> =
        settings.memberProfilesFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Friendly wall name; blank falls back to the model name in the UI. */
    val deviceName: StateFlow<String> = settings.deviceNameFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Per-feed last sync errors (URL → message); empty map = all healthy. */
    val feedErrors: StateFlow<Map<String, String>> = repo.feedErrors
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val lastSync: StateFlow<Long> = settings.lastSyncFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val brightness: StateFlow<Int> = settings.brightnessFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsStore.DEFAULT_BRIGHTNESS)

    /**
     * Forced panel orientation: "auto", "0", "90", "180", "270".
     *
     * Some wall panels have no gravity sensor — a photo frame in a portrait
     * shell, a tablet mounted sideways — so Android never rotates and the UI is
     * stuck at whatever the hardware calls "natural". This setting is the only
     * way those devices can be turned upright without repainting the enclosure.
     *
     * Read from the settings catalog rather than a typed store field: it is one
     * enum whose valid values already live in [SettingsCatalog.ROTATIONS], and a
     * second validation here is a second thing to keep in step.
     */
    val rotation: StateFlow<String> = settings.settingsFlow
        .map { it["rotation"] ?: "auto" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "auto")

    /** Writes the orientation; rejects anything the catalog refuses. */
    fun setRotation(value: String) {
        viewModelScope.launch { settings.setSetting("rotation", value) }
    }

    /**
     * Whether the wall may set its clock from the network.
     *
     * A switch, but also a cause: turning it on starts a fix immediately, so the
     * setting does not look broken for a day. Turning it off leaves the current
     * zone alone — switching off a source of automatic changes is not a request
     * to undo the last one.
     */
    val autoTimezone: StateFlow<Boolean> = settings.settingsFlow
        .map { it["auto_timezone"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setAutoTimezone(on: Boolean) {
        viewModelScope.launch {
            settings.setSetting("auto_timezone", on.toString())
            if (on) applyGeoFix(force = true)
        }
    }

    /** Whether the wall may choose its weather city from the network. */
    val autoLocation: StateFlow<Boolean> = settings.settingsFlow
        .map { it["auto_location"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setAutoLocation(on: Boolean) {
        viewModelScope.launch {
            settings.setSetting("auto_location", on.toString())
            if (on) applyGeoFix(force = true)
        }
    }

    /** Where the last network fix placed this wall, for the diagnostics page. */
    val geoFix: StateFlow<com.monthbird.app.data.GeoLocator.LastFix?> = geoLocator.last

    /** True when the current display zone was written by the network. */
    val timezoneFromNetwork: StateFlow<Boolean> = settings.timezoneFromNetworkFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** True when the current weather city was written by the network. */
    val weatherFromNetwork: StateFlow<Boolean> = settings.weatherFromNetworkFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Manually asks for a new fix, regardless of cache age. */
    fun refreshGeoFix() {
        viewModelScope.launch { applyGeoFix(force = true) }
    }

    /**
     * Takes a fix and applies it within the two switches' rules.
     *
     * Called on start (when either switch is on) and when one is flipped on.
     * Silent when offline: [com.monthbird.app.data.GeoLocator] returns the
     * previous value, and no dialog appears — a wall losing its clock is not
     * something the person standing in the kitchen can act on.
     */
    private suspend fun applyGeoFix(force: Boolean) {
        val fix = geoLocator.refreshIfNeeded(force) ?: return
        geoLocator.apply(settings, fix)
    }

    /**
     * Memory-first: the UI flips modes immediately and the DataStore write
     * follows. Reading the mode back through DataStore made a tap take ~800 ms
     * on the reference panel (write + flow round trip before any recomposition).
     */
    private val _viewMode = MutableStateFlow(ViewMode.MONTH)
    val viewMode: StateFlow<ViewMode> = _viewMode

    /** Set while a local tap's write is in flight, so a stale stored value
     *  cannot snap the UI back before DataStore catches up. */
    private var pendingViewMode: ViewMode? = null

    /** Motion level ("speed"/"balanced"/"comfort"); blank follows the tier. */
    val motionMode: StateFlow<String> = settings.motionModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Skin id string ("classic" / "mono"); resolved to [Skin] in the UI layer. */
    val skin: StateFlow<String> = settings.skinFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "classic")

    /** Device role ("wall" / "control" / null until first-run onboarding). */
    val role: StateFlow<String?> = settings.roleFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Three-state ownership, the fix the onboarding flash demanded.
     *
     * [role] above cannot tell "not read yet" from "never chosen": both are
     * null, so a configured device looks exactly like a fresh one until the
     * store emits, and the onboarding cards flash on every cold start. Here
     * the two are separate states; the initial value is a third one the UI
     * holds through (splash) instead of guessing from.
     */
    sealed interface Ownership {
        /** Storage not read yet — show the splash, never the onboarding. */
        data object Loading : Ownership

        /** Read, and no ownership chosen (or cleared). */
        data object Unset : Ownership

        /** A role was chosen: [role] is the stored string. */
        data class Chosen(val role: String) : Ownership
    }

    val ownership: StateFlow<Ownership> = settings.roleFlow
        .map { r ->
            if (r.isNullOrBlank()) Ownership.Unset else Ownership.Chosen(r)
        }
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            // Application.onCreate already read the store synchronously
            // (COLD_START §4), so the first composition starts at the stored
            // value instead of guessing "loading". Only a failed read leaves
            // Loading — and Loading holds the splash, never a picker.
            com.monthbird.app.data.PrestagedState.current?.let {
                if (it.role.isBlank()) Ownership.Unset else Ownership.Chosen(it.role)
            } ?: Ownership.Loading,
        )

    val reminders: StateFlow<Boolean> = settings.remindersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /**
     * The onboarding record's "done" — the only state that keeps first-run
     * screens from ever showing again. Supersedes the old `wizardDone`
     * boolean: a "skip" and a "filled in" used to write the same flag, and
     * the gate had to guess from the feeds list whether the user had chosen.
     */
    val onboardingDone: StateFlow<Boolean> = settings.onboardingDoneFlow
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            com.monthbird.app.data.PrestagedState.current?.onboardingDone ?: false,
        )

    /** The raw onboarding record; "in:<step>" means a killed process resumes. */
    val onboardingRecord: StateFlow<String> = settings.onboardingFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** The privacy-text version the user last agreed to (FIRST_RUN §5.2). */
    val privacyAcceptedVersion: StateFlow<String> = settings.privacyAcceptedVersionFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun acceptPrivacy() {
        viewModelScope.launch { settings.acceptPrivacy(com.monthbird.app.data.SettingsStore.PRIVACY_VERSION) }
    }

    /** The personal device's onboarding-time service relation choice. */
    val serviceRelation: StateFlow<String> = settings.serviceRelationFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun setServiceRelation(relation: String) {
        viewModelScope.launch { settings.setServiceRelation(relation) }
    }

    // ---- shell navigation (SHELL_NAV §1/§3) ----------------------------------
    // One usage record behind both the recent slot and the panel's left column.
    // The lists are loaded once and maintained by their own mutators: a miss
    // would only cost a stale slot, but never happens because every path that
    // changes the store updates the flow in the same call.

    private val _shellRecents = MutableStateFlow<List<String>>(emptyList())
    val shellRecents: StateFlow<List<String>> = _shellRecents.asStateFlow()

    private val _shellPinned = MutableStateFlow<List<String>>(emptyList())
    val shellPinned: StateFlow<List<String>> = _shellPinned.asStateFlow()

    private val _shellActions = MutableStateFlow<List<String>>(emptyList())
    val shellActions: StateFlow<List<String>> = _shellActions.asStateFlow()

    /**
     * Loads both lists; called once when the shell composes. First run seeds
     * the default pinned slots (list / sheet / settings), so a fresh wall's
     * bar shows something the household can actually use — and, being real
     * stored pins, they behave exactly like pins the user made themselves.
     */
    fun refreshShell() {
        viewModelScope.launch {
            // WEEK_VIEW_DESIGN v1.0 (2026-12-07): page.timeline retired —
            // the merged week page replaces it. Repair the store, not just
            // the render (the page.calendar precedent): a surviving pin
            // would occupy a slot as a ghost.
            runCatching {
                settings.shellPinned().filter { it == "page.timeline" }.forEach {
                    settings.removeShellPinned(it)
                    settings.addShellPinned("page.week")
                }
            }
            _shellRecents.value = runCatching { settings.shellRecents() }.getOrDefault(emptyList())
            if (!settings.shellPinnedSeeded()) {
                com.monthbird.app.ui.shell.EntryRegistry.DEFAULT_PINNED.forEach {
                    settings.addShellPinned(it)
                }
                settings.markShellPinnedSeeded()
            }
            _shellPinned.value = runCatching { settings.shellPinned() }.getOrDefault(emptyList())
            // Status-bar action slots seed once (产品决定 2026-12-06: the
            // immediate triggers live here, not on the nav bar): screensaver,
            // sleep and refresh. Briefing stays off until the household adds
            // it — a panel without a speaker must not seed a dead entry.
            if (!settings.shellActionsSeeded()) {
                settings.addShellAction(com.monthbird.app.ui.shell.EntryRegistry.ACTION_SCREENSAVER)
                settings.addShellAction(com.monthbird.app.ui.shell.EntryRegistry.ACTION_SLEEP)
                settings.addShellAction(com.monthbird.app.ui.shell.EntryRegistry.ACTION_REFRESH)
                settings.markShellActionsSeeded()
            }
            _shellActions.value = runCatching { settings.shellActions() }.getOrDefault(emptyList())
        }
    }

    /** Records an entry opening; fires [onRecorded] after the store commits. */
    fun recordShellUse(id: String, onRecorded: () -> Unit = {}) {
        viewModelScope.launch {
            settings.recordShellUse(id)
            _shellRecents.value = settings.shellRecents()
            onRecorded()
        }
    }

    /** False means the slots were full: the caller must refuse, not replace. */
    fun pinShellEntry(id: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = settings.addShellPinned(id)
            if (ok) _shellPinned.value = settings.shellPinned()
            onResult(ok)
        }
    }

    fun unpinShellEntry(id: String) {
        viewModelScope.launch {
            settings.removeShellPinned(id)
            _shellPinned.value = settings.shellPinned()
        }
    }

    /** Edit-mode drag between page slots: swap the two positions. */
    fun swapShellPins(a: Int, b: Int) {
        viewModelScope.launch {
            settings.swapShellPinned(a, b)
            _shellPinned.value = settings.shellPinned()
        }
    }

    /**
     * Edit-mode drag among the four MOVABLE cells (NAVBAR_CONTENT §2.2:
     * AppList is draggable, never deletable). Cell 0 is AppList, cells 1-3
     * are the pinned positions. A pin↔pin drag swaps storage positions; an
     * AppList↔pin drag only moves the AppList pointer — the pin that lived
     * in the target cell slides into the vacated one automatically, because
     * pins fill the non-AppList cells in storage order.
     */
    fun swapShellCell(a: Int, b: Int) {
        if (a == b || a !in 0..3 || b !in 0..3) return
        if (a > 0 && b > 0) {
            swapShellPins(a - 1, b - 1)
        } else {
            setNavApplistSlot(if (a == 0) b else a)
        }
    }

    /** Status-bar action slots: same refuse-not-replace contract as pins. */
    fun addShellAction(id: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = settings.addShellAction(id)
            if (ok) _shellActions.value = settings.shellActions()
            onResult(ok)
        }
    }

    fun removeShellAction(id: String) {
        viewModelScope.launch {
            settings.removeShellAction(id)
            _shellActions.value = settings.shellActions()
        }
    }

    /**
     * Which view the Home screen fixes on (产品决定 2026-12-06). Home and
     * the app list's calendar pages share the event set and selected date,
     * but the view choice belongs to each: Home always renders this, the
     * pages always render [viewMode].
     */
    val homeMode: StateFlow<String> =
        settings.settingsFlow.map { it["home_mode"]?.trim()?.lowercase() ?: "month" }
            .map {
                if (it !in setOf("month", "week", "timeline", "board")) "month" else it
            }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "month")

    fun setHomeMode(mode: String) {
        viewModelScope.launch { settings.setSetting("home_mode", mode) }
    }

    /** The month view's right agenda card (反馈 2026-12-06): collapse state. */
    val agendaCollapsed: StateFlow<Boolean> =
        settings.settingsFlow.map { it["agenda_collapsed"] == "true" }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    fun setAgendaCollapsed(collapsed: Boolean) {
        viewModelScope.launch { settings.setSetting("agenda_collapsed", collapsed.toString()) }
    }

    /** Month grid swipe animation (反馈 2026-12-06): on by default. */
    val monthSwipeAnim: StateFlow<Boolean> =
        settings.settingsFlow.map { it["month_swipe_anim"] != "false" }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)

    fun setMonthSwipeAnim(enabled: Boolean) {
        viewModelScope.launch { settings.setSetting("month_swipe_anim", enabled.toString()) }
    }

    /** The nav bar's height in dp; the physical floor is the UI's job. */
    /** Nav bar tier in design px (BAR_HEIGHT_MODES §1: 72/88/112). */
    val navHeight: StateFlow<Int> = settings.settingsFlow
        .map {
            com.monthbird.app.hub.settings.BarTiers.snap(
                it["nav_height"]?.toIntOrNull() ?: 88,
                com.monthbird.app.hub.settings.BarTiers.NAV,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 88)

    fun setNavHeight(value: Int) {
        viewModelScope.launch {
            settings.setSetting(
                "nav_height",
                com.monthbird.app.hub.settings.BarTiers
                    .snap(value, com.monthbird.app.hub.settings.BarTiers.NAV)
                    .toString(),
            )
        }
    }

    /**
     * The nav bar centre group's slot gap in design px (NAVBAR_CONTENT §3.2).
     * A plain range, not tiers: spacing is a continuous preference.
     */
    val navGap: StateFlow<Int> = settings.settingsFlow
        .map { (it["nav_gap"]?.toIntOrNull() ?: 20).coerceIn(8, 48) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 20)

    fun setNavGap(value: Int) {
        viewModelScope.launch {
            settings.setSetting("nav_gap", value.coerceIn(8, 48).toString())
        }
    }

    /**
     * Which of the four movable cells AppList occupies (NAVBAR_CONTENT §2.2:
     * draggable, never deletable). 0 = right of the recent slot.
     */
    val navApplistSlot: StateFlow<Int> = settings.settingsFlow
        .map { (it["nav_applist_slot"]?.toIntOrNull() ?: 0).coerceIn(0, 3) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setNavApplistSlot(value: Int) {
        viewModelScope.launch {
            settings.setSetting("nav_applist_slot", value.coerceIn(0, 3).toString())
        }
    }

    /** Status bar tier in design px (BAR_HEIGHT_MODES §1: 56/72/96). */
    val statusBarHeight: StateFlow<Int> = settings.settingsFlow
        .map {
            com.monthbird.app.hub.settings.BarTiers.snap(
                it["status_bar_height"]?.toIntOrNull() ?: 72,
                com.monthbird.app.hub.settings.BarTiers.STATUS,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 72)

    fun setStatusBarHeight(value: Int) {
        viewModelScope.launch {
            settings.setSetting(
                "status_bar_height",
                com.monthbird.app.hub.settings.BarTiers
                    .snap(value, com.monthbird.app.hub.settings.BarTiers.STATUS)
                    .toString(),
            )
        }
    }

    /**
     * Who is acting on this wall (a UserNode id). Shared-device convenience:
     * it picks the default author of new entries and the recorded completer
     * of tasks. Switching is not a login (SERVICE_MODEL 4.3) — the wall is a
     * family surface and any household member may switch from the bar.
     */
    val currentUser: StateFlow<String> = settings.settingsFlow
        .map { it["current_user"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun setCurrentUser(id: String) {
        viewModelScope.launch { settings.setSetting("current_user", id) }
    }

    // ---- household users (SERVICE_MODEL 4.1/4.3) ----------------------------

    val users: StateFlow<List<com.monthbird.app.hub.model.UserNode>> = settings.usersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The calendar tree, for the members page's per-user binding view. */
    val calendarNodes: StateFlow<List<com.monthbird.app.hub.model.CalendarNode>> =
        settings.calendarsFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Creates a household member with no devices: they exist before their
     * phone pairs (SERVICE_MODEL 4.1); the phone joins this user later.
     */
    fun createUser(name: String, colorIndex: Int, pin: String) {
        viewModelScope.launch {
            runCatching {
                settings.upsertUser(
                    com.monthbird.app.hub.model.UserNode(
                        id = "u" + java.lang.Long.toHexString(System.currentTimeMillis()),
                        name = name.trim().take(com.monthbird.app.hub.model.UserNode.MAX_NAME)
                            .ifEmpty { "Member" },
                        colorIndex = colorIndex.mod(com.monthbird.app.hub.model.UserNode.COLOR_COUNT),
                        isAdmin = false,
                        pinBlob = pinBlobFor(pin),
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
    }

    /**
     * Edits a member's name, colour and PIN. Devices and bindings are
     * untouched — renaming someone does not re-pair their phone. A blank
     * [pin] keeps the existing sealed blob; the wall cannot read it anyway.
     */
    fun updateUser(
        id: String,
        name: String,
        colorIndex: Int,
        pin: String,
    ) {
        viewModelScope.launch {
            runCatching {
                val existing = settings.user(id) ?: return@launch
                settings.upsertUser(
                    existing.copy(
                        name = name.trim().take(com.monthbird.app.hub.model.UserNode.MAX_NAME)
                            .ifEmpty { existing.name },
                        colorIndex = colorIndex.mod(com.monthbird.app.hub.model.UserNode.COLOR_COUNT),
                        pinBlob = if (pin.isEmpty()) existing.pinBlob else pinBlobFor(pin),
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
    }

    /** Removes the member. Their devices' pairing is hub-side (UserRoutes);
     *  the local record is what this wall renders. */
    fun deleteUser(id: String) {
        viewModelScope.launch { settings.deleteUser(id) }
    }

    /**
     * Creates a user with no devices: the local administrator. The PIN, when
     * given, is sealed to this device's identity before it touches storage
     * (SERVICE_MODEL 4.3: it is a child lock, not access control).
     */
    fun createLocalAdmin(name: String, colorIndex: Int, pin: String, onCreated: () -> Unit) {
        viewModelScope.launch {
            runCatching {
                val id = "u" + java.lang.Long.toHexString(System.currentTimeMillis())
                settings.upsertUser(
                    com.monthbird.app.hub.model.UserNode(
                        id = id,
                        name = name.trim().take(com.monthbird.app.hub.model.UserNode.MAX_NAME)
                            .ifEmpty { "Admin" },
                        colorIndex = colorIndex,
                        isAdmin = true,
                        pinBlob = pinBlobFor(pin),
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
            onCreated()
        }
    }

    // ---- join approvals (SERVICE_MODEL 4.1) ----------------------------------
    // The hub is this device, so the admin UI reads the store directly; the
    // same logic is reachable on the wire as /joins/* for remote controllers.

    private val _pendingJoins = MutableStateFlow<List<com.monthbird.app.hub.model.PendingJoinRecord>>(emptyList())
    val pendingJoins: StateFlow<List<com.monthbird.app.hub.model.PendingJoinRecord>> = _pendingJoins.asStateFlow()

    /** Refreshes the knock list; the card polls this every few seconds. */
    fun refreshPendingJoins() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            _pendingJoins.value = runCatching {
                settings.pendingJoins().filter { it.state.isEmpty() && !it.isExpired(now) }
            }.getOrDefault(emptyList())
        }
    }

    /** Approves or declines one knock; [remember] is per-device, revocable. */
    fun decideJoin(pendingId: String, approve: Boolean, remember: Boolean) {
        viewModelScope.launch {
            runCatching {
                val record = settings.pendingJoins().firstOrNull { it.pendingId == pendingId }
                    ?: return@launch
                if (approve) {
                    val controller = com.monthbird.app.pairing.Pairing.admit(
                        fingerprint = record.fingerprint,
                        signKey = record.signKey,
                        sealKey = record.sealKey,
                        name = record.name,
                        role = com.monthbird.app.pairing.ControllerRole.EDITOR,
                    )
                    settings.addPairedController(controller)
                    settings.upsertPendingJoin(
                        record.copy(
                            state = "approved",
                            grantedRole = controller.role.name,
                        )
                    )
                    if (remember) settings.addAutoApproveFp(record.fingerprint)
                } else {
                    settings.upsertPendingJoin(record.copy(state = "rejected"))
                }
            }
            refreshPendingJoins()
        }
    }

    private val _autoApproveFps = MutableStateFlow<List<String>>(emptyList())
    val autoApproveFps: StateFlow<List<String>> = _autoApproveFps.asStateFlow()

    fun refreshAutoApprove() {
        viewModelScope.launch {
            _autoApproveFps.value = runCatching { settings.autoApproveFps() }.getOrDefault(emptyList())
        }
    }

    /** Revokes a per-device pass; takes effect on the device's next knock. */
    fun revokeAutoApprove(fingerprint: String) {
        viewModelScope.launch {
            runCatching { settings.removeAutoApproveFp(fingerprint) }
            refreshAutoApprove()
        }
    }

    /** Seals a PIN to this device; empty input means "no PIN". */
    private suspend fun pinBlobFor(pin: String): String {
        val trimmed = pin.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val identity = settings.identity()
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                identity.seal(identity.publicIdentity(), trimmed.toByteArray(Charsets.UTF_8))
            )
        }.getOrDefault("")
    }

    val screensaver: StateFlow<Boolean> = settings.screensaverFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val ssInterval: StateFlow<Int> = settings.ssIntervalFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 300)

    val ssIdleMin: StateFlow<Int> = settings.ssIdleMinFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 5)

    val ssMode: StateFlow<String> = settings.ssModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "sequence")

    /**
     * Whether the screensaver also plays video clips.
     *
     * Read from the catalog for the same reason as [rotation]: the row already
     * carries the key and the default, and a typed flow here would be a second
     * place to keep in step.
     */
    val ssVideo: StateFlow<Boolean> = settings.settingsFlow
        .map { it["ss_video"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setSsVideo(on: Boolean) {
        viewModelScope.launch { settings.setSetting("ss_video", on.toString()) }
    }

    /**
     * The LAN host that transcodes video when this panel cannot decode it.
     *
     * Empty is a real value, not "unset": it means the household has not opted
     * into sending video across their network, and the screensaver then plays
     * only what this panel can decode itself. A host[:port], not a device id,
     * because the capable device is whichever machine is awake.
     */
    val ssTranscodeFrom: StateFlow<String> = settings.settingsFlow
        .map { it["ss_video_transcode_from"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun setSsTranscodeFrom(host: String) {
        viewModelScope.launch {
            settings.setSetting("ss_video_transcode_from", host.trim())
        }
    }

    // ---- full-screen alert -------------------------------------------------

    val fullscreenAlarm: StateFlow<Boolean> = settings.settingsFlow
        .map { it["alarm_fullscreen"] != "false" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val alarmRepeatMin: StateFlow<Int> = settings.settingsFlow
        .map { it["alarm_repeat_min"]?.toIntOrNull() ?: 5 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 5)

    val alarmSnoozeMin: StateFlow<Int> = settings.settingsFlow
        .map { it["alarm_snooze_min"]?.toIntOrNull() ?: 10 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 10)

    fun setFullscreenAlarm(on: Boolean) {
        viewModelScope.launch { settings.setSetting("alarm_fullscreen", on.toString()) }
    }

    fun setAlarmRepeatMin(minutes: Int) {
        viewModelScope.launch {
            settings.setSetting("alarm_repeat_min", minutes.coerceIn(0, 60).toString())
        }
    }

    fun setAlarmSnoozeMin(minutes: Int) {
        viewModelScope.launch {
            settings.setSetting("alarm_snooze_min", minutes.coerceIn(1, 120).toString())
        }
    }

    // ---- spoken briefing -------------------------------------------------
    // Four settings rather than one switch, because "should it speak", "when",
    // "which engine" and "read my tasks too" are separate decisions a household
    // makes for different reasons. All default to off/device, so nothing is
    // spoken and nothing is sent anywhere without an explicit choice.

    val voiceBriefing: StateFlow<Boolean> = settings.settingsFlow
        .map { it["voice_briefing"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val voiceHour: StateFlow<Int> = settings.settingsFlow
        .map { it["voice_hour"]?.toIntOrNull() ?: 7 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 7)

    val voiceIncludeTasks: StateFlow<Boolean> = settings.settingsFlow
        .map { it["voice_include_tasks"] != "false" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** "device" or "remote": which engine speaks, never a build-time constant. */
    val voiceProvider: StateFlow<String> = settings.settingsFlow
        .map { it["voice_provider"].orEmpty().ifBlank { "device" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "device")

    val voiceRemoteEndpoint: StateFlow<String> = settings.settingsFlow
        .map { it["voice_remote_endpoint"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Whether a remote key is stored; the key itself is never read into the UI. */
    val voiceRemoteKeySet: StateFlow<Boolean> = settings.settingsFlow
        .map { !it["voice_remote_key"].isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setVoiceBriefing(on: Boolean) {
        viewModelScope.launch {
            settings.setSetting("voice_briefing", on.toString())
            com.monthbird.app.data.ReminderScheduler.reschedule(getApplication())
        }
    }

    fun setVoiceHour(hour: Int) {
        viewModelScope.launch {
            settings.setSetting("voice_hour", hour.coerceIn(0, 23).toString())
            com.monthbird.app.data.ReminderScheduler.reschedule(getApplication())
        }
    }

    fun setVoiceIncludeTasks(on: Boolean) {
        viewModelScope.launch { settings.setSetting("voice_include_tasks", on.toString()) }
    }

    fun setVoiceProvider(provider: String) {
        viewModelScope.launch {
            settings.setSetting(
                "voice_provider",
                if (provider == "remote") "remote" else "device",
            )
        }
    }

    fun setVoiceRemoteEndpoint(url: String) {
        viewModelScope.launch { settings.setSetting("voice_remote_endpoint", url.trim()) }
    }

    fun setVoiceRemoteKey(key: String) {
        viewModelScope.launch { settings.setSetting("voice_remote_key", key.trim()) }
    }

    /** Speaks a sample so a person can hear the voice before 7 a.m. arrives. */
    fun previewVoice() {
        viewModelScope.launch {
            com.monthbird.app.data.VoiceBriefingScheduler.speakNow(getApplication(), preview = true)
        }
    }

    // ---- assistant (experimental) ----------------------------------------
    // The endpoint, model and key are configuration; nothing is compiled in. The
    // key is never exposed as a flow, only whether one is set, so the settings
    // page cannot echo it and the model's own credential is not viewable from the
    // UI at all.

    val assistantEndpoint: StateFlow<String> = settings.settingsFlow
        .map { it["assistant_endpoint"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val assistantModel: StateFlow<String> = settings.settingsFlow
        .map { it["assistant_model"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val assistantKeySet: StateFlow<Boolean> = settings.settingsFlow
        .map { !it["assistant_key"].isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val assistantSkill: StateFlow<String> = settings.settingsFlow
        .map { it["assistant_skill"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun setAssistantEndpoint(url: String) {
        viewModelScope.launch { settings.setSetting("assistant_endpoint", url.trim()) }
    }

    fun setAssistantModel(model: String) {
        viewModelScope.launch { settings.setSetting("assistant_model", model.trim()) }
    }

    fun setAssistantKey(key: String) {
        viewModelScope.launch { settings.setSetting("assistant_key", key.trim()) }
    }

    fun setAssistantSkill(text: String) {
        viewModelScope.launch { settings.setSetting("assistant_skill", text.trim()) }
    }

    // ---- assistant entry (ASSISTANT_IDENTITY) -----------------------------
    // The status-bar orb's visibility, per panel (ASSISTANT_IDENTITY §7):
    // a chrome fact the wall writes itself, never travelling the protocol.
    // Hiding removes the entry only — the assistant stays usable from settings.

    val assistantEntry: StateFlow<Boolean> = settings.settingsFlow
        .map { it["assistant_entry"] != "false" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setAssistantEntry(on: Boolean) {
        viewModelScope.launch { settings.setSetting("assistant_entry", on.toString()) }
    }

    /** §8 probe 2: endpoint+model+key all set = the assistant is "on". */
    val assistantConfigured: StateFlow<Boolean> = kotlinx.coroutines.flow.combine(
        settings.assistantEndpointFlow,
        settings.assistantModelFlow,
        settings.assistantKeyFlow,
    ) { endpoint, model, _ -> endpoint.isNotBlank() && model.isNotBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // ---- voice chain, MOCK (ASSISTANT_VOICE ch.2 + RESULT_CARD ch.3 + INPUT ch.4)
    // The six-segment axis driven end to end with a scripted chain: a fake
    // utterance stands in for the mic, a delayed structured result stands in
    // for ASR+LLM, a timed speaking phase stands in for TTS. Every timing rule
    // in the spec (echo 1.8s, cancel zero-delay, late results dropped) runs
    // for real; only the speech itself is scripted. The real chain replaces
    // the three `mock` delays without touching this machine.

    enum class VoicePhase { IDLE, LISTENING, ECHO, THINKING, SPEAKING, CARD }

    /** ch.3 SS4: read-only 15s, reversible write 30s, hard op 60s judge-cancel. */
    enum class CardTier { READ, WRITE, HARD }

    /** ch.3 v1.2: every card kind this round renders. */
    enum class CardKind {
        WRITE, CONFIRM, DAYLIST, MULTIDAY, EMPTY, WEATHER, CANDS, FAIL,
        TALK, SET_VALUES, SET_CHOICES, SET_NUMBER,
    }

    /** One list line (ch3 v1.2 SS5.3: time column + title + past/next). */
    data class CardRow(
        val left: String,
        val main: String,
        val past: Boolean = false,
        val avatar: Boolean = false,
        val next: Boolean = false,
    )

    data class SettingOption(val label: String, val checked: Boolean = false)

    /** ch.3: one card, all eight kinds + query/empty. */
    data class AssistantCard(
        val kind: CardKind,
        val tier: CardTier,
        val attribution: String = "",
        /** Query scope row is TAPPABLE and RE-QUERIES (ch3 v1.2: opposite
            of the write card's switch-member-without-recompute). */
        val scopeTap: Boolean = false,
        val scopeFamily: Boolean = false,
        val fact: String = "",
        val title: String = "",
        val meta: String = "",
        val rows: List<CardRow> = emptyList(),
        val moreCount: Int = 0,
        /** Multi-day summary rows: (day label, count, earliest). */
        val dayRows: List<Triple<String, Int, String>> = emptyList(),
        val dayMore: Int = 0,
        /** Empty state (SS5.3.1). */
        val nextUp: String = "",
        /** Talk card: the ONLY text; TTS reads this same string. */
        val talkText: String = "",
        /** Settings schema (ch3 v1.1 SS10). */
        val source: String = "",
        val setLabel: String = "",
        val newValue: String = "",
        val note: String = "",
        val applied: Boolean = false,
        val question: String = "",
        val options: List<SettingOption> = emptyList(),
        val multiSelect: Boolean = false,
        val numberValue: Int = Int.MIN_VALUE,
        val confirmDesc: String = "",
        val dedup: Boolean = false,
        val failMain: String = "",
        val failEcho: String = "",
        val failNet: Boolean = false,
    )

    data class VoiceTurn(
        val phase: VoicePhase,
        val transcript: String = "",
        /** ch.3: the structured card, rendered by VoiceChainOverlay. */
        val card: AssistantCard? = null,
        /** True while the mock TTS speaks (voice path only). */
        val speaking: Boolean = false,
        /** True when this round came from the typed path (no TTS, SS8). */
        val typed: Boolean = false,
        val generation: Int = 0,
    )

    private val _voiceTurn = kotlinx.coroutines.flow.MutableStateFlow(VoiceTurn(VoicePhase.IDLE))
    val voiceTurn: StateFlow<VoiceTurn> = _voiceTurn

    private var mockCardIndex = 0

    /** ch.4 SS6: the input bar keeps unsubmitted text for 5 minutes. */
    data class InputState(val open: Boolean = false, val text: String = "", val savedAt: Long = 0L)

    private val _input = kotlinx.coroutines.flow.MutableStateFlow(InputState())
    val input: StateFlow<InputState> = _input

    /** ch.4 SS3 entries 1/2/3 all land here. prefill = ASR echo text (entry 3). */
    fun openInput(prefill: String = "") {
        // One card replaces another (ch2 SS7); typing starts a new round.
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.IDLE, card = null)
        val now = System.currentTimeMillis()
        val base = _input.value
        // Outside-tap keeps the text 5 minutes; reopening prefills it.
        val keep = if (!base.open && now - base.savedAt <= 5 * 60_000L &&
            prefill.isEmpty() && base.text.isNotEmpty()
        ) base.text else prefill
        _input.value = InputState(open = true, text = keep, savedAt = now)
    }

    /** Clicked outside / back: collapse, keep the text 5 minutes (ch4 SS6). */
    fun closeInput() {
        _input.value = _input.value.copy(
            open = false,
            savedAt = if (_input.value.text.isEmpty()) 0L else System.currentTimeMillis(),
        )
    }

    fun updateInputText(text: String) {
        _input.value = _input.value.copy(text = text, savedAt = System.currentTimeMillis())
    }

    /** ch.4 SS5: submit = skeleton in place -> card, NO ASR/echo, NO TTS. */
    fun submitInput() {
        val text = _input.value.text.trim()
        if (text.isEmpty()) return
        _input.value = InputState() // submitted: cleared, not kept
        startTurn(text, typed = true)
    }

    fun startVoiceSession() {
        if (_voiceTurn.value.phase != VoicePhase.IDLE) return
        val gen = _voiceTurn.value.generation + 1
        // One card replaces another (SS7): a new round begins, the old card
        // goes instantly. A card waiting for confirmation counts as cancelled.
        _voiceTurn.value = VoiceTurn(VoicePhase.LISTENING, generation = gen)
        viewModelScope.launch {
            if (mockChain()) {
                startMockVoiceRound(gen)
                return@launch
            }
            // REAL chain, segment 1: one utterance from mic or file.
            val audio = captureUtterance()
            if (_voiceTurn.value.generation != gen) return@launch
            if (audio == null) {
                _voiceTurn.value = _voiceTurn.value.copy(
                    phase = VoicePhase.CARD,
                    card = failCard("没有听到声音", ""),
                )
                return@launch
            }
            // Segment 2: recognise.
            val transcript = com.monthbird.app.speech.AssemblyAiAsr(speechKey())
                .transcribe(audio, "audio/wav", speechLocale())
            if (_voiceTurn.value.generation != gen) return@launch
            if (transcript.isNullOrBlank()) {
                _voiceTurn.value = _voiceTurn.value.copy(
                    phase = VoicePhase.CARD,
                    card = failCard("没听清，再说一遍", ""),
                )
                return@launch
            }
            _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.ECHO, transcript = transcript)
            kotlinx.coroutines.delay(1_800) // duan4 ju2 display window, ch2 SS3
            if (_voiceTurn.value.generation != gen) return@launch
            runTurn(transcript, typed = false, gen = gen)
        }
    }

    /** The scripted round: exactly what the design-verification build ran. */
    private suspend fun startMockVoiceRound(gen: Int) {
        // MOCK ASR: ~1.4s of speech, then the 1.0s silence -> duan4 ju2.
        kotlinx.coroutines.delay(1_400)
        if (_voiceTurn.value.generation != gen) return
        val transcript = MOCK_UTTERANCES[mockCardIndex % MOCK_UTTERANCES.size]
        lastTranscript = transcript
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.ECHO, transcript = transcript)
        // MOCK LLM: spec budget is 2.5s (the echo covers its first
        // 1.8s, then the skeleton SS4); the mock stretches to 4.2s so
        // the skeleton segment is observable on screen.
        kotlinx.coroutines.delay(1_800)
        if (_voiceTurn.value.generation != gen) return
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.THINKING)
        kotlinx.coroutines.delay(2_400)
        if (_voiceTurn.value.generation != gen) return // cancelled: dropped, SS6
        val card = mockCardFor(transcript, mockCardIndex)
        mockCardIndex++
        // Voice path: mock TTS speaks 2.6s, then the orb falls back to
        // standby while the card stays for its ch.3 tier timer.
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.SPEAKING, card = card)
        kotlinx.coroutines.delay(2_600)
        if (_voiceTurn.value.generation != gen) return
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.CARD, speaking = false)
    }

    /** THINKING onward, shared by the spoken and typed paths. */
    private fun startTurn(text: String, typed: Boolean) {
        val gen = _voiceTurn.value.generation + 1
        _voiceTurn.value = VoiceTurn(
            VoicePhase.THINKING, transcript = text, typed = typed, generation = gen,
        )
        viewModelScope.launch { runTurn(text, typed, gen) }
    }

    private suspend fun runTurn(text: String, typed: Boolean, gen: Int) {
        if (mockChain()) {
            kotlinx.coroutines.delay(1_800) // mock LLM head, covered by skeleton
            if (_voiceTurn.value.generation != gen) return
            _voiceTurn.value = _voiceTurn.value.copy(
                phase = VoicePhase.CARD,
                card = mockCardFor(text, mockCardIndex++),
            )
            return
        }
        lastTranscript = text
        // Segment 3: ask with tools. The card comes from the tool trace, the
        // prose from the model.
        val app: android.content.Context = getApplication()
        val executor = WallToolExecutor(app)
        val answer = AssistantClient(app).askWithTrace(text)
        if (_voiceTurn.value.generation != gen) return // cancelled: dropped, SS6
        val mapped = VoiceCardMapper.map(text, answer, currentUserName(), executor)
        lastAddedEventId = mapped.addedEventId
        pendingRemoveId = mapped.pendingRemoveId
        // Segment 4 (voice path only): speak what the card says. Typed path
        // never speaks (SS8).
        if (!typed && mapped.speakText.isNotBlank()) {
            _voiceTurn.value = _voiceTurn.value.copy(
                phase = VoicePhase.SPEAKING, card = mapped.card, speaking = true,
            )
            speakAloud(mapped.speakText)
            if (_voiceTurn.value.generation != gen) return
        }
        _voiceTurn.value = _voiceTurn.value.copy(
            phase = VoicePhase.CARD, card = mapped.card, speaking = false,
        )
    }

    /** One utterance: a pushed file first (bench / mute panels), else the mic. */
    private suspend fun captureUtterance(): ByteArray? {
        val app: android.content.Context = getApplication()
        val dropped = java.io.File(app.filesDir, com.monthbird.app.speech.FileCapture.DEFAULT_NAME)
        val source: com.monthbird.app.speech.VoiceCapture =
            if (dropped.isFile) com.monthbird.app.speech.FileCapture(dropped.absolutePath)
            else com.monthbird.app.speech.MicCapture(app)
        val out = java.io.File(app.cacheDir, "voice/utterance.wav")
        return if (source.capture(out)) out.readBytes() else null
    }

    /**
     * The speak chain: Edge (free, no key) -> the household's speech key ->
     * the device engine. First provider that produces a file wins; the file
     * plays through the same MediaPlayer path a briefing uses.
     */
    private suspend fun speakAloud(text: String): Boolean {
        val app: android.content.Context = getApplication()
        val locale = speechLocale()
        val out = java.io.File(app.cacheDir, "voice/answer.mp3")
        out.parentFile?.mkdirs()
        val providers = listOf(
            com.monthbird.app.speech.EdgeTts(
                app, tempDir = java.io.File(app.cacheDir, "voice/edge"),
            ),
            com.monthbird.app.speech.AssemblyAiTts(speechKey()),
            com.monthbird.app.speech.DeviceTtsFile(app),
        )
        for (provider in providers) {
            if (provider.unavailableReason() != null) continue
            val ok = runCatching {
                kotlinx.coroutines.withTimeout(30_000) {
                    provider.synthesize(text, locale, out)
                }
            }.getOrDefault(false)
            if (ok && out.length() > 0) {
                playAwait(out)
                return true
            }
        }
        return false
    }

    /** One playback, awaited so SPEAKING lasts as long as the voice does. */
    private suspend fun playAwait(file: java.io.File) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val done = java.util.concurrent.CountDownLatch(1)
            val player = android.media.MediaPlayer()
            try {
                player.setDataSource(file.absolutePath)
                player.setOnCompletionListener { done.countDown() }
                player.setOnErrorListener { _, _, _ -> done.countDown(); true }
                player.prepare()
                player.start()
                done.await(60, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: Exception) {
                android.util.Log.w("MonthbirdVoice", "playback failed", e)
            } finally {
                runCatching { player.release() }
            }
        }

    /** ASR and the AssemblyAI fallback share one key: voice_remote_key, else assistant_key. */
    /** The app's language as a locale; the device locale is only a fallback. */
    private suspend fun speechLocale(): java.util.Locale =
        when (settings.languageFlow.first().trim().take(2).lowercase()) {
            "zh" -> java.util.Locale.CHINESE
            "en" -> java.util.Locale.ENGLISH
            else -> java.util.Locale.getDefault()
        }

    private suspend fun speechKey(): String =
        settings.voiceRemoteKeyFlow.first().ifBlank { settings.assistantKeyFlow.first() }

    /** The scripted round is still reachable: point the endpoint at mock.local. */
    private suspend fun mockChain(): Boolean =
        settings.assistantEndpointFlow.first().contains("mock.local")

    private fun failCard(main: String, echo: String) = AssistantCard(
        kind = CardKind.FAIL, tier = CardTier.READ,
        failMain = main, failEcho = echo,
    )

    /** WRITE card undo: the add already happened; undo removes the same id. */
    fun undoAdd() {
        val id = lastAddedEventId ?: return
        lastAddedEventId = null
        viewModelScope.launch {
            WallToolExecutor(getApplication()).removeEvent(id)
        }
        cancelVoice()
    }

    /** CONFIRM card delete: the deferred remove_event now really runs. */
    fun confirmRemove() {
        val id = pendingRemoveId ?: return
        pendingRemoveId = null
        viewModelScope.launch {
            WallToolExecutor(getApplication()).removeEvent(id)
        }
        cancelVoice()
    }

    private var lastAddedEventId: String? = null
    private var pendingRemoveId: String? = null
    private var lastTranscript: String = ""

    /** ch3 v1.1 SS10: apply = the card flips to the applied form-A state. */
    fun applySettingsCard(payload: String) {
        val cur = _voiceTurn.value.card ?: return
        // ch3 v1.1 SS10.2/10.3: applying ALWAYS lands on the applied form-A
        // state ("选完的东西要落到 A 形态的可核对表达") — so the applied
        // variant IS a SET_VALUES card, not the same kind with a flag.
        val applied = when (cur.kind) {
            CardKind.SET_VALUES -> cur.copy(applied = true)
            CardKind.SET_CHOICES -> {
                val sel = payload.substringAfter(':').split(',')
                    .mapNotNull { it.toIntOrNull() }.toSet()
                cur.copy(
                    kind = CardKind.SET_VALUES,
                    applied = true,
                    setLabel = cur.question,
                    newValue = cur.options
                        .filterIndexed { i, _ -> i in sel }
                        .joinToString("、") { it.label }
                        .ifEmpty { "无" },
                )
            }
            CardKind.SET_NUMBER -> cur.copy(
                kind = CardKind.SET_VALUES,
                applied = true,
                newValue = payload.substringAfter(':').ifEmpty { cur.numberValue.toString() },
            )
            else -> cur
        }
        _voiceTurn.value = _voiceTurn.value.copy(phase = VoicePhase.CARD, card = applied, speaking = false)
    }

    /** ch3 v1.2 SS5.3: tapping the query scope re-runs the same question. */
    fun requeryMock() {
        val last = lastTranscript
        if (last.isNotBlank() && !kotlinx.coroutines.runBlocking { mockChain() }) {
            startTurn(last, typed = true)
            return
        }
        val gen = _voiceTurn.value.generation + 1
        _voiceTurn.value = _voiceTurn.value.copy(
            phase = VoicePhase.CARD,
            card = mockCardFor("", mockCardIndex++),
            speaking = false,
            generation = gen,
        )
    }

    /** ch.2 SS6: any-segment cancel - local, instant, the late result is dropped. */
    fun cancelVoice() {
        _voiceTurn.value = _voiceTurn.value.copy(
            phase = VoicePhase.IDLE,
            transcript = "",
            card = null,
            speaking = false,
        )
    }

    /** ch.3 SS6: picker / settings / any fullscreen page / screensaver -> card gone. */
    fun dismissCard() {
        if (_voiceTurn.value.phase == VoicePhase.SPEAKING ||
            _voiceTurn.value.phase == VoicePhase.CARD
        ) cancelVoice()
    }

    /** MOCK: one structured result per round, cycling all card kinds. */
    private fun mockCardFor(text: String, index: Int): AssistantCard {
        val who = currentUserName()
        return when (index % 12) {
            0 -> AssistantCard(
                kind = CardKind.WRITE, tier = CardTier.WRITE,
                fact = "2026-12-16 周三 15:30–16:30",
                title = "牙医",
                meta = "提醒：提前 15 分钟 · 无重复",
                attribution = "加入 " + who + " 的日历",
            )
            1 -> AssistantCard(
                kind = CardKind.WRITE, tier = CardTier.WRITE,
                fact = "2026-12-13 周六 09:00–10:00",
                title = "买蛋糕",
                meta = "提醒：当天 08:45 · 每年重复",
                attribution = "加入 " + who + " 的日历",
                dedup = true, // ch3 SS5.1: already added, so no undo
            )
            2 -> AssistantCard(
                // ch3 v1.2 SS5.3: day list, family scope, past greyed,
                // ONE next-up bar, avatars because the scope is the family.
                kind = CardKind.DAYLIST, tier = CardTier.READ,
                attribution = "全家 · 4 个日历",
                scopeTap = true,
                scopeFamily = true,
                fact = "2026-12-08 周二 · 今天",
                rows = listOf(
                    CardRow("全天", "爷爷生日"),
                    CardRow("08:30", "幼儿园", past = true, avatar = true),
                    CardRow("11:00", "产科复查", past = true, avatar = true),
                    CardRow("15:30", "牙医", avatar = true, next = true),
                    CardRow("18:00", "钢琴课", avatar = true),
                    CardRow("21:00", "还书", avatar = true),
                ),
            )
            3 -> AssistantCard(
                kind = CardKind.CONFIRM, tier = CardTier.HARD,
                fact = "2026-12-20 周日 14:00–16:00",
                title = "生日会",
                meta = "提醒：提前 1 小时 · 每年重复",
                attribution = "加入 " + who + " 的日历",
                confirmDesc = "这会从" + who + "的日历上删掉这件事",
            )
            4 -> AssistantCard(
                kind = CardKind.CANDS, tier = CardTier.READ,
                attribution = who + "的日历",
                fact = "你说的可能是",
                rows = listOf(
                    CardRow("15:30", "牙医"),
                    CardRow("16:30", "牙医复查"),
                ),
            )
            5 -> AssistantCard(
                kind = CardKind.FAIL, tier = CardTier.READ,
                failMain = "没听清，再说一遍",
                failEcho = text,
            )
            6 -> AssistantCard(
                // ch3 v1.1 SS9: chat card — text only, TTS reads the SAME
                // string, no fact line, no buttons.
                kind = CardKind.TALK, tier = CardTier.READ,
                talkText = "我是 Monthbird，住在这块屏幕里",
            )
            7 -> AssistantCard(
                // ch3 v1.1 SS10.2 form A: value known -> write on apply.
                kind = CardKind.SET_VALUES, tier = CardTier.WRITE,
                source = "设置 · 单位",
                setLabel = "温度单位",
                newValue = "华氏 °F",
            )
            8 -> AssistantCard(
                // ch3 v1.1 SS10.3 form B: choice -> fill in the card.
                kind = CardKind.SET_CHOICES, tier = CardTier.WRITE,
                source = "设置 · 屏保",
                question = "屏保上显示哪些内容",
                multiSelect = true,
                options = listOf(
                    SettingOption("日期时间", checked = true),
                    SettingOption("天气"),
                    SettingOption("下一件事"),
                ),
            )
            9 -> AssistantCard(
                // ch3 v1.2 SS5.3 multi-day density: one row per day.
                kind = CardKind.MULTIDAY, tier = CardTier.READ,
                attribution = "全家 · 4 个日历",
                scopeTap = true,
                scopeFamily = true,
                fact = "本周 · 2026-12-07 – 12-13",
                dayRows = listOf(
                    Triple("周二 12-08", 6, "08:30 幼儿园"),
                    Triple("周三 12-09", 4, "09:00 家长会"),
                    Triple("周五 12-11", 2, "10:00 打扫"),
                ),
                dayMore = 3,
            )
            10 -> AssistantCard(
                // ch3 v1.2 SS5.3.1 empty state: not a failure — the machine
                // heard fine and there really is nothing.
                kind = CardKind.EMPTY, tier = CardTier.READ,
                attribution = "全家 · 4 个日历",
                scopeTap = true,
                scopeFamily = true,
                fact = "2026-12-10 周四 · 后天",
                title = "后天没有安排",
                nextUp = "下一次是周一 09:00 家长会",
            )
            else -> AssistantCard(
                // ch3 v1.1 SS10.3 number stepper.
                kind = CardKind.SET_NUMBER, tier = CardTier.WRITE,
                source = "设置 · 屏保",
                setLabel = "屏保亮度",
                numberValue = 32,
            )
        }
    }

    private fun currentUserName(): String {
        val users = users.value
        val cur = users.firstOrNull { it.id == currentUser.value } ?: users.firstOrNull()
        return cur?.name ?: "我"
    }

    private val MOCK_UTTERANCES = listOf(
        "明天下午三点加个牙医",
        "周六妈妈生日提醒我买蛋糕",
        "这周末有什么安排",
    )

    // ---- voice input (experimental) --------------------------------------
    // Wake word then speech recognition then the assistant. The listener lives
    // in the :voice module and is started by the wall screen while it is
    // resumed; this ViewModel only publishes the switch and the extra phrases.

    val voiceWake: StateFlow<Boolean> = settings.settingsFlow
        .map { it["voice_wake"] == "true" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Extra wake phrases, comma-separated, on top of the language defaults. */
    val voiceWakePhrases: StateFlow<String> = settings.settingsFlow
        .map { it["voice_wake_phrases"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun setVoiceWake(on: Boolean) {
        viewModelScope.launch { settings.setSetting("voice_wake", on.toString()) }
    }

    fun setVoiceWakePhrases(text: String) {
        viewModelScope.launch { settings.setSetting("voice_wake_phrases", text.trim()) }
    }

    // ---- mirror panel ------------------------------------------------------

    val mirrorHub: StateFlow<String> = settings.settingsFlow
        .map { it["mirror_hub"].orEmpty().trim() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val mirrorTier: StateFlow<String> = settings.settingsFlow
        .map { it["mirror_tier"].orEmpty().ifBlank { "data" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "data")

    /**
     * Points this panel at a hub, in the form `host` or `host:port`.
     *
     * Parsed here rather than stored pre-parsed so the stored value stays a
     * single readable string — the same shape a person would type, and the same
     * value a phone writes over the protocol.
     */
    fun setMirrorHub(address: String) {
        viewModelScope.launch { settings.setSetting("mirror_hub", address.trim()) }
    }

    fun setMirrorTier(tier: String) {
        viewModelScope.launch {
            settings.setSetting("mirror_tier", if (tier == "frame") "frame" else "data")
        }
    }

    /**
     * A recognised request from the wall's microphone.
     *
     * Runs the same bounded assistant loop as the settings page, keeps the turn
     * in the conversation so it can be read afterwards, and then *says* the
     * answer — the person who asked is standing at the wall with their hands
     * full, not reading a chat box.
     *
     * Speech is best-effort and independent: a panel with no engine still keeps
     * the answer in the conversation, and a failed spoken reply must not swallow
     * a successful one.
     */
    fun askAloud(text: String) {
        val question = text.trim()
        if (question.isEmpty() || _asking.value) return
        _chat.value = _chat.value + ChatLine.You(question)
        _asking.value = true
        viewModelScope.launch {
            val answer = com.monthbird.app.data.AssistantClient(getApplication()).ask(question)
            _chat.value = _chat.value + ChatLine.It(answer)
            _asking.value = false
            speakAnswer(answer)
        }
    }

    /** Speaks an already-composed answer, used by the voice pipeline. */
    fun speakAnswer(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val locale = java.util.Locale.getDefault()
            val kit = com.monthbird.app.speech.SpeechKit(
                context = getApplication(),
                preference = com.monthbird.app.speech.SpeechKit.preferenceOf(
                    voiceProvider.value,
                ),
                remoteEndpoint = voiceRemoteEndpoint.value,
                remoteKey = settings.voiceRemoteKeyFlow.first(),
            )
            try {
                kit.prepare(locale)
                kit.speak(text, locale)
                if (kit.activeProvider() == com.monthbird.app.speech.SpeechKit.Preference.REMOTE) {
                    kotlinx.coroutines.delay(20_000)
                }
            } finally {
                kit.shutdown()
            }
        }
    }

    /** One conversation turn, as a list of (who, text) for the UI. */
    sealed interface ChatLine {
        data class You(val text: String) : ChatLine
        data class It(val text: String) : ChatLine
    }

    private val _chat = kotlinx.coroutines.flow.MutableStateFlow<List<ChatLine>>(emptyList())
    val chat: StateFlow<List<ChatLine>> = _chat

    private val _asking = kotlinx.coroutines.flow.MutableStateFlow(false)
    val asking: StateFlow<Boolean> = _asking

    fun ask(text: String) {
        val question = text.trim()
        if (question.isEmpty() || _asking.value) return
        _chat.value = _chat.value + ChatLine.You(question)
        _asking.value = true
        viewModelScope.launch {
            val answer = com.monthbird.app.data.AssistantClient(getApplication()).ask(question)
            _chat.value = _chat.value + ChatLine.It(answer)
            _asking.value = false
        }
    }

    fun clearChat() {
        _chat.value = emptyList()
    }

    /**
     * The home screen as one or more pages of widgets.
     *
     * Stored in grid cells, so an arrangement survives a panel-resolution change,
     * and page-aware, so a household can have a second board. A blank setting
     * means "use the default for this panel" and an unreadable one also falls back
     * to the default — a wall that lost its layout must still show a calendar.
     *
     * `wide` is the panel at parse time rather than a constant, because a narrow
     * board's default stacks instead of splitting; the stored page is used either
     * way and only the *default* depends on the panel.
     */
    val homeBoard: StateFlow<com.monthbird.app.layout.WidgetPages.Board> =
        settings.settingsFlow
            .map { raw ->
                com.monthbird.app.layout.WidgetPages.parse(
                    raw["home_layout"].orEmpty(),
                    wide = true,
                )
            }
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000),
                com.monthbird.app.layout.WidgetPages.default(wide = true),
            )

    /** The widgets on the page being shown, which is what the board draws. */
    val homeLayout: StateFlow<List<com.monthbird.app.layout.WidgetGrid.Widget>> =
        homeBoard
            .map { it.currentWidgets }
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000),
                com.monthbird.app.layout.WidgetGrid.default(wide = true),
            )

    fun setHomeBoard(board: com.monthbird.app.layout.WidgetPages.Board) {
        viewModelScope.launch {
            settings.setSetting(
                "home_layout", com.monthbird.app.layout.WidgetPages.encode(board),
            )
        }
    }

    fun setHomeLayout(layout: List<com.monthbird.app.layout.WidgetGrid.Widget>) {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.replaceCurrent(homeBoard.value, layout))
    }

    fun resetHomeLayout() {
        viewModelScope.launch { settings.setSetting("home_layout", "") }
    }

    // ---- board editing ---------------------------------------------------
    // Every edit goes through WidgetPages so the rules (minimum size, overlap
    // resolution, never-empty page) live in one tested place rather than in the
    // composable that happens to offer the button.

    fun addWidget(kind: com.monthbird.app.layout.WidgetGrid.Kind) {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.add(homeBoard.value, kind))
    }

    fun removeWidget(kind: com.monthbird.app.layout.WidgetGrid.Kind) {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.remove(homeBoard.value, kind))
    }

    fun moveWidget(
        kind: com.monthbird.app.layout.WidgetGrid.Kind,
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
    ) {
        setHomeBoard(
            com.monthbird.app.layout.WidgetPages.update(
                homeBoard.value, kind, col, row, cols, rows,
            ),
        )
    }

    fun addPage() {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.addPage(homeBoard.value))
    }

    fun removePage(index: Int) {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.removePage(homeBoard.value, index))
    }

    fun goToPage(index: Int) {
        setHomeBoard(com.monthbird.app.layout.WidgetPages.goTo(homeBoard.value, index))
    }

    /**
     * Which widget is filling the panel, if any.
     *
     * In-memory, not persisted: fullscreen is a thing you did to look at
     * something, not an arrangement you set up. Keeping it out of the stored
     * layout is also what makes exiting exact — the page was never modified, so
     * there is nothing to restore and nothing to lose.
     *
     * The earlier version stored fullscreen as a one-widget layout, which the doc
     * comment called "so leaving restores the previous arrangement exactly". It
     * did not: writing the one-widget layout over the page destroyed the other
     * widgets, and exiting reverted to the *default*, not to what was there.
     */
    private val _fullscreen = MutableStateFlow<com.monthbird.app.layout.WidgetGrid.Kind?>(null)
    val fullscreenKind: StateFlow<com.monthbird.app.layout.WidgetGrid.Kind?> = _fullscreen

    /** Enters fullscreen for [kind], or leaves it when the same widget is tapped again. */
    fun toggleFullscreen(kind: com.monthbird.app.layout.WidgetGrid.Kind?) {
        if (kind == null) {
            _fullscreen.value = null
            return
        }
        _fullscreen.value = if (_fullscreen.value == kind) null else kind
    }

    /** The widgets to draw: one spanning the panel when fullscreen, else the page. */
    val visibleWidgets: StateFlow<List<com.monthbird.app.layout.WidgetGrid.Widget>> =
        combine(homeBoard, _fullscreen) { board, full ->
            if (full == null) board.currentWidgets
            else board.currentWidgets
                .firstOrNull { it.kind == full }
                ?.let { com.monthbird.app.layout.WidgetGrid.fullscreen(it) }
                ?: board.currentWidgets
        }.stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            com.monthbird.app.layout.WidgetGrid.default(wide = true),
        )

    /** Makes one widget cover the panel, keeping its kind. */
    fun fullscreenWidget(kind: com.monthbird.app.layout.WidgetGrid.Kind) = toggleFullscreen(kind)

    /** True when a hardware decoder exists, so the UI can disable rather than hide. */
    val hasVideoDecoder: Boolean get() = com.monthbird.app.data.Capabilities.hasHardwareH264Decoder()

    /**
     * Sleep: the wall goes dark after a long idle, not on a schedule.
     *
     * Different from the screensaver on purpose. A screensaver *shows* things —
     * photos, the clock — and is for a room with people in it. Sleep is for the
     * hours when nobody is: it dims to the floor and stops holding the screen
     * awake, so a bedroom wall stops glowing at midnight. It wakes on touch,
     * not on the clock, because a person who walks up to the wall is the only
     * signal that it should come back.
     */
    val sleepEnabled: StateFlow<Boolean> = settings.settingsFlow
        .map { (it["sleep_enabled"] ?: "false").toBoolean() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val sleepAfterMin: StateFlow<Int> = settings.settingsFlow
        .map { it["sleep_after_min"]?.toIntOrNull() ?: 30 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 30)

    /** Brightness while asleep, as a percent 0..10 of full — not 0..100. */
    val sleepBrightness: StateFlow<Int> = settings.settingsFlow
        .map { it["sleep_brightness"]?.toIntOrNull() ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setSleepEnabled(on: Boolean) {
        viewModelScope.launch { settings.setSetting("sleep_enabled", on.toString()) }
    }

    // ---- touch feedback -----------------------------------------------------

    /**
     * Sound and haptic on a tap.
     *
     * Off by default and opt-in per panel: these make noise in a room, and a
     * wall should not decide that on the household's behalf.
     *
     * The three settings and the hardware capability are deliberately separate.
     * A panel with no speaker is a disabled control; a panel whose system touch
     * sounds are off is an enabled control with a hint. Merging them into one
     * grey state is how a user ends up with a switch that is on and nothing
     * happening, with no way to learn why.
     */
    val tapSound: StateFlow<Boolean> = settings.settingsFlow
        .map { (it["tap_sound"] ?: "false").toBoolean() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val tapVolume: StateFlow<Int> = settings.settingsFlow
        .map { it["tap_volume"]?.toIntOrNull()?.coerceIn(0, 100) ?: 60 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 60)

    val tapHaptic: StateFlow<Boolean> = settings.settingsFlow
        .map { (it["tap_haptic"] ?: "false").toBoolean() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * The player, kept here rather than in the composable.
     *
     * A `SoundPool` recreated on every recomposition would re-decode the clip
     * and leak an audio session each time. The ViewModel outlives the
     * composition, which is exactly the lifetime this needs.
     */
    private val feedback = com.monthbird.app.data.TouchFeedback(app)

    init {
        // One collector drives the player; the UI reads the flows directly.
        // `WhileSubscribed` would stop this when the wall screen is backgrounded
        // and then a tap on the way back would be silent, so this one is eager.
        viewModelScope.launch {
            settings.settingsFlow.collect { values ->
                feedback.soundEnabled = (values["tap_sound"] ?: "false").toBoolean()
                feedback.volumePercent = values["tap_volume"]?.toIntOrNull() ?: 60
                feedback.hapticEnabled = (values["tap_haptic"] ?: "false").toBoolean()
            }
        }
        feedback.prepare()

        // Automatic location runs once per start when either switch is on. It
        // is deliberately not awaited by anything: the first frame uses the last
        // stored zone, and the fix lands behind it. A wall that showed a spinner
        // while waiting for an IP lookup would be a worse product than one whose
        // clock is a minute stale.
        viewModelScope.launch {
            val switches = settings.settingsFlow.first()
            if (switches["auto_timezone"] == "true" || switches["auto_location"] == "true") {
                applyGeoFix(force = false)
            }
        }
    }

    /** Called on every registered tap; a no-op when both switches are off. */
    fun touchFeedback() = feedback.tick()

    /** True when the clip decoded; false means the settings page should say so. */
    val touchSoundAvailable: Boolean get() = feedback.soundAvailable

    fun setTapSound(on: Boolean) {
        viewModelScope.launch { settings.setSetting("tap_sound", on.toString()) }
    }

    fun setTapVolume(percent: Int) {
        viewModelScope.launch { settings.setSetting("tap_volume", percent.toString()) }
    }

    fun setTapHaptic(on: Boolean) {
        viewModelScope.launch { settings.setSetting("tap_haptic", on.toString()) }
    }


    fun setSleepAfterMin(min: Int) {
        viewModelScope.launch { settings.setSetting("sleep_after_min", min.toString()) }
    }

    /**
     * Sets the asleep brightness as a *percent of full panel brightness*.
     *
     * The catalog stores 0..10 because a wall asleep at "3" reads naturally and
     * a `screenBrightness` of 0.03 is meaningless to a person; the UI offers the
     * same 0..10, and this converts once, here, rather than at every caller.
     */
    fun setSleepBrightness(level: Int) {
        viewModelScope.launch { settings.setSetting("sleep_brightness", level.toString()) }
    }

    // ---- tables -------------------------------------------------------------

    /**
     * The tables this wall holds, in menu order.
     *
     * Kept as state rather than a suspend call at the call site because the
     * table screen needs to react to an edit made *by someone else* — a
     * controller writing a cell bumps the revision, and the wall's own write
     * comes back through the same path. One flow means the wall and a paired
     * phone cannot disagree about what is in a cell.
     */
    private val _tables = MutableStateFlow<List<com.monthbird.app.table.Table>>(emptyList())
    val tables: StateFlow<List<com.monthbird.app.table.Table>> = _tables.asStateFlow()

    private val tableStore = com.monthbird.app.lan.AndroidTableStore.get(app)

    /**
     * Checklists, and the tasks they become once scheduled.
     *
     * Declared above [init] on purpose: Kotlin initialises properties and `init`
     * blocks in source order, so a store declared below the block that reads it
     * is still null when the block runs. That was a launch crash, not a style
     * point.
     */
    private val _checklists = MutableStateFlow<List<com.monthbird.app.checklist.Checklist>>(emptyList())
    val checklists: StateFlow<List<com.monthbird.app.checklist.Checklist>> = _checklists.asStateFlow()

    private val checklistStore = com.monthbird.app.lan.AndroidChecklistStore.get(app)

    init {
        viewModelScope.launch { reloadTables() }
        // A paired phone writes cells through the same database but a different
        // call path, so the wall learns about it here rather than by polling.
        // Without this a controller's edit was acknowledged, bumped the
        // revision, persisted — and the wall kept showing the old table.
        viewModelScope.launch {
            tableStore.changes.collect { reloadTables() }
        }
        viewModelScope.launch { reloadChecklists() }
        viewModelScope.launch {
            checklistStore.changes.collect {
                // Not just a reload: this signal fires for a write made by a
                // paired phone too, and that write can have changed a task's
                // day or reminder. Reloading the list without re-deriving its
                // alarm would leave the wall showing "08:00 remind" while the
                // alarm still pointed at the old hour.
                runCatching {
                    com.monthbird.app.data.ReminderScheduler.reschedule(getApplication())
                }
                reloadChecklists()
            }
        }
    }

    /** Which table the wall shows; blank means "the first one", see the catalog. */
    val tableId: StateFlow<String> = settings.settingsFlow
        .map { it["table_id"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /**
     * The table actually on the wall.
     *
     * Falls back to the first table in menu order when the stored id is blank or
     * names a table that has been deleted — so switching to table mode always
     * shows something, and deleting the table being shown lands on the next one
     * instead of a blank panel.
     */
    val currentTable: StateFlow<com.monthbird.app.table.Table?> = combine(
        _tables, tableId,
    ) { all, id ->
        all.firstOrNull { it.id == id } ?: all.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    suspend fun reloadTables() {
        _tables.value = tableStore.tables()
    }

    /** Makes [id] the wall's current table; a blank id returns to menu order. */
    fun selectTable(id: String) {
        viewModelScope.launch { settings.setSetting("table_id", id) }
    }

    /**
     * Writes one cell and refreshes.
     *
     * Single-cell rather than table-level on purpose: this is the write behind
     * tapping a wall cell, and it is also the write a paired controller makes.
     * Rewriting the table would make a two-character edit as expensive as a
     * restore, and would overwrite a concurrent edit to a different cell.
     */
    fun writeCell(tableId: String, row: Int, col: Int, text: String, colorIndex: Int) {
        viewModelScope.launch {
            tableStore.writeCell(tableId, row, col, text, colorIndex)
            reloadTables()
            // A table edit moves the revision (unlike a day selection), so a
            // cached /render frame is invalidated and a remote screen refetches.
            com.monthbird.app.ui.WallSnapshot.notifyRemoteChange()
        }
    }

    /** Creates a table of [kind] with a unique id and shows it. */
    fun createTable(kind: com.monthbird.app.table.Kind) {
        viewModelScope.launch {
            val base = kind.id
            val existing = _tables.value.map { it.id }.toSet()
            var n = 1
            var id = base
            while (id in existing) { n++; id = "${base}_$n" }
            val table = com.monthbird.app.table.Table(
                id = id,
                title = kind.defaultTitle,
                rowAxis = kind.rowAxis,
                colAxis = kind.colAxis,
                cells = emptyMap(),
                kind = kind,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            tableStore.upsert(table)
            reloadTables()
            settings.setSetting("table_id", id)
        }
    }

    fun renameTable(id: String, title: String) {
        viewModelScope.launch {
            val t = _tables.value.firstOrNull { it.id == id } ?: return@launch
            tableStore.upsert(t.copy(title = title, updatedAt = System.currentTimeMillis()))
            reloadTables()
        }
    }

    /**
     * Resizes a table, dropping the cells outside the new shape.
     *
     * The shape is stored rather than derived because "add an empty row" has no
     * cell to carry it — see [com.monthbird.app.table.Table.rowCount].
     */
    fun resizeTable(id: String, rows: Int, cols: Int) {
        viewModelScope.launch {
            val t = _tables.value.firstOrNull { it.id == id } ?: return@launch
            tableStore.upsert(t.resized(rows, cols))
            reloadTables()
            com.monthbird.app.ui.WallSnapshot.notifyRemoteChange()
        }
    }

    fun deleteTable(id: String) {
        viewModelScope.launch {
            tableStore.delete(id)
            reloadTables()
            // If the wall was showing the table that just went away, fall back
            // to menu order. currentTable already resolves a blank id that way,
            // so this only has to clear the stale name.
            if (tableId.value == id) settings.setSetting("table_id", "")
        }
    }

    // ---- checklists ---------------------------------------------------------

    /**
     * One flow, like tables: a tick made by a paired phone and a tick made on the
     * wall both arrive here through the same change signal, so the two cannot
     * disagree about whether the eggs are bought. The state itself is declared
     * above [init], where the change collector needs it.
     */

    /** Which list the wall shows; blank means "the first one". */
    val checklistId: StateFlow<String> = settings.settingsFlow
        .map { it["checklist_id"].orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /**
     * The list actually on the wall, with the same fallback rule as [currentTable]:
     * a blank or deleted id lands on the first list rather than a blank panel.
     */
    val currentChecklist: StateFlow<com.monthbird.app.checklist.Checklist?> = combine(
        _checklists, checklistId,
    ) { all, id ->
        all.firstOrNull { it.id == id } ?: all.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    suspend fun reloadChecklists() {
        _checklists.value = checklistStore.lists()
    }

    fun selectChecklist(id: String) {
        viewModelScope.launch { settings.setSetting("checklist_id", id) }
    }

    fun addChecklistItem(listId: String, text: String) {
        viewModelScope.launch {
            if (checklistStore.addItem(listId, text) != null) touchChecklists()
        }
    }

    fun toggleChecklistItem(listId: String, itemId: String, done: Boolean) {
        viewModelScope.launch {
            checklistStore.toggle(listId, itemId, done)
            touchChecklists()
        }
    }

    fun renameChecklistItem(listId: String, itemId: String, text: String) {
        viewModelScope.launch {
            checklistStore.renameItem(listId, itemId, text)
            touchChecklists()
        }
    }

    fun removeChecklistItem(listId: String, itemId: String) {
        viewModelScope.launch {
            checklistStore.removeItem(listId, itemId)
            touchChecklists()
        }
    }

    /** Sets or clears an item's own day, for a list that spans several. */
    fun setChecklistItemDue(listId: String, itemId: String, due: java.time.LocalDate?) {
        viewModelScope.launch {
            checklistStore.setDue(listId, itemId, due)
            touchChecklists()
        }
    }

    fun moveChecklistItem(listId: String, itemId: String, delta: Int) {
        viewModelScope.launch {
            checklistStore.move(listId, itemId, delta)
            touchChecklists()
        }
    }

    /**
     * Schedules the whole list: with a day it becomes a task on that day.
     *
     * One setting, not a migration — "买菜" and "周六买菜" are the same record.
     */
    fun scheduleChecklist(listId: String, due: java.time.LocalDate?) {
        viewModelScope.launch {
            checklistStore.schedule(listId, due)
            touchChecklists()
        }
    }

    /** Puts the task in a slot; null takes it out of one. Needs a day first. */
    fun slotChecklist(listId: String, startMinute: Int?, durationMinutes: Int = 60) {
        viewModelScope.launch {
            checklistStore.setSlot(listId, startMinute, durationMinutes)
            touchChecklists()
        }
    }

    /** Sets or clears "ping me at", leaving any slot alone. */
    fun remindChecklist(listId: String, minute: Int?) {
        viewModelScope.launch {
            checklistStore.setReminder(listId, minute)
            touchChecklists()
        }
    }

    /** Assigns the task to a member fingerprint; "" unassigns. */
    fun assignChecklist(listId: String, assignee: String) {
        viewModelScope.launch {
            checklistStore.setAssignee(listId, assignee)
            touchChecklists()
        }
    }

    /**
     * Closes a task, applying the chosen fate for unticked lines.
     *
     * @return the id of the carried-forward list when [leftover] was NEXT_TIME.
     */
    fun closeChecklist(
        listId: String,
        leftover: com.monthbird.app.checklist.Leftover,
        carryTitle: String? = null,
    ) {
        viewModelScope.launch {
            checklistStore.close(listId, leftover, carryTitle)
            touchChecklists()
        }
    }

    fun createChecklist(kind: com.monthbird.app.checklist.Kind) {
        viewModelScope.launch {
            val existing = _checklists.value.map { it.id }.toSet()
            var n = 1
            var id = kind.id
            while (id in existing) { n++; id = "${kind.id}_$n" }
            val now = System.currentTimeMillis()
            checklistStore.upsert(
                com.monthbird.app.checklist.Checklist(
                    id = id,
                    title = kind.defaultTitle,
                    items = emptyList(),
                    kind = kind,
                    createdAt = now,
                    updatedAt = now,
                )
            )
            reloadChecklists()
            settings.setSetting("checklist_id", id)
        }
    }

    fun renameChecklist(listId: String, title: String) {
        viewModelScope.launch {
            checklistStore.rename(listId, title)
            touchChecklists()
        }
    }

    fun deleteChecklist(id: String) {
        viewModelScope.launch {
            checklistStore.delete(id)
            reloadChecklists()
            if (checklistId.value == id) settings.setSetting("checklist_id", "")
        }
    }

    /** Reload plus the remote-frame signal: a list edit changes what is drawn. */
    private suspend fun touchChecklists() {
        reloadChecklists()
        com.monthbird.app.ui.WallSnapshot.notifyRemoteChange()
        // Reminder alarms are re-derived by the `checklistStore.changes`
        // collector in init, which every write reaches — the wall's own and a
        // paired phone's alike. Doing it here as well would run it twice per
        // tap, and the second run has nothing new to learn.
    }

    val weatherCity: StateFlow<String> = settings.weatherCityFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val messages: StateFlow<List<Pair<String, Long>>> = settings.messagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Font-size multiplier string; normalized in the UI theme layer. */
    val fontScale: StateFlow<String> = settings.fontScaleFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "1.0")

    /** Whole-UI scale from the resolution picker; independent of font size. */
    val uiScale: StateFlow<String> = settings.uiScaleFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "1.0")

    fun setUiScale(raw: String) {
        viewModelScope.launch { settings.setUiScale(raw) }
    }

    /** App language tag; empty = follow system. */
    val language: StateFlow<String> = settings.languageFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Timezone id string; empty = device zone. */
    val timezone: StateFlow<String> = settings.timezoneFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** 12/24-hour clock toggle. */
    val clock24: StateFlow<Boolean> = settings.clock24Flow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** "monday" / "sunday" / "" (follow locale). */
    val weekStart: StateFlow<String> = settings.weekStartFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** "C" or "F". */
    val tempUnit: StateFlow<String> = settings.tempUnitFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "C")

    /** WEEK_VIEW_DESIGN §2.1: the week page's presentation (global pref). */
    val weekMode: StateFlow<String> =
        settings.settingsFlow.map { (it["week_mode"] ?: "list").lowercase() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "list")

    fun setWeekMode(mode: String) =
        viewModelScope.launch { settings.setSetting("week_mode", mode) }

    /**
     * Frame occlusion for this wall as left/top/right/bottom dp. Empty until
     * the shell is measured; the root layout then falls back to the design
     * default. Kept out of [displayPrefs] because that bundle is about how
     * text is formatted, and this is about where content may be drawn.
     */
    val edgeInsets: StateFlow<List<Int>> = settings.edgeInsetsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Unified localization bundle — the ONE value every screen formats from
     * (timezone, 12/24h, week start, temperature unit).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val displayPrefs: StateFlow<com.monthbird.app.data.DisplayPrefs> =
        combine(settings.timezoneFlow, settings.clock24Flow, settings.weekStartFlow, settings.tempUnitFlow) {
                tz, clock24, weekStart, tempUnit ->
            com.monthbird.app.data.DisplayPrefs(
                zone = runCatching { ZoneId.of(tz.trim()) }.getOrDefault(ZoneId.systemDefault()),
                clock24 = clock24,
                firstDayOfWeek = com.monthbird.app.data.DisplayPrefs.firstDay(weekStart),
                tempUnit = if (tempUnit == "F") "F" else "C",
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000),
            com.monthbird.app.data.DisplayPrefs.DEFAULT)

    /** Newest locally-captured crash report, if any (Settings shows it). */
    val lastCrash: StateFlow<com.monthbird.app.data.CrashReporter.Report?> =
        MutableStateFlow(com.monthbird.app.data.CrashReporter.latest(app))

    private val weather = com.monthbird.app.data.WeatherStore.get(app)

    private val refreshTick = MutableStateFlow(0L)

    /** Local events the shared wall may render; private calendars stay on phones. */
    val localEvents: StateFlow<List<LocalEvent>> =
        combine(settings.localEventsFlow, onWallIds) { events, onWall ->
            events.filter { it.calendarId in onWall }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Nearest birthday/anniversary (today = 0 days). */

    private val icsOccurrences =
        combine(refreshTick, feeds, month, selectedDay, viewMode, displayPrefs, repo.changes) { args ->
            val visibleUrls = (args[1] as List<String>).toSet()
            val m = args[2] as YearMonth
            val selected = args[3] as LocalDate
            val mode = args[4] as ViewMode
            val zone = (args[5] as com.monthbird.app.data.DisplayPrefs).zone
            // repo.changes (index 6) is part of the trigger set, not the key:
            // a LAN refresh/add/remove must re-read the new cache even when
            // the visible month and zone did not move.
            // Week mode slides by selected day, so its expansion window anchors there.
            val anchor = if (mode == ViewMode.MONTH) m else YearMonth.from(selected)
            Triple(anchor, zone, visibleUrls)
        }.flatMapLatest { (anchor, zone, visibleUrls) ->
            // No empty emit first: blanking the grid mid-load reads as
            // "all events disappeared". Keep the last value until ready.
            flow {
                // A hub following another hub shows the parent's calendar on
                // its *own* panel too. Without this the entry point would be a
                // setting that makes every phone right and the wall in front of
                // the user blank — the one screen that cannot ask anyone what
                // it should show.
                val list = relayedOccurrences(anchor, zone) ?: repo.occurrencesFor(anchor, zone, visibleUrls)
                PerfTrace.end("month-load", "n=${list.size}")
                emit(list)
                // Only after the visible page has its data: warming the
                // neighbours earlier steals CPU from the frame being drawn.
                schedulePrefetch(anchor, zone, visibleUrls)
            }
        }

    /**
     * ICS and local occurrences are merged in one combine on purpose. When
     * the local list had its own month-dependent flow, a month flip made that
     * flow emit a second time, so the grid recomposed and redrew twice per
     * flip (measured as two `occurrences-emitted` ~17 ms apart). Deriving the
     * local list from the same state as the anchor makes every emission
     * self-consistent and halves the work per flip. A local edit still only
     * rebuilds the (small) local list and re-merges references; the month's
     * ICS occurrences are neither re-expanded nor re-allocated.
     */
    val occurrences: StateFlow<List<Occurrence>> =
        combine(
            icsOccurrences, settings.localEventsFlow, month, selectedDay, viewMode, displayPrefs,
            onWallIds, _checklists, memberProfiles,
        ) { args ->
            val ics = args[0] as List<Occurrence>
            val events = args[1] as List<LocalEvent>
            val m = args[2] as YearMonth
            val selected = args[3] as LocalDate
            val mode = args[4] as ViewMode
            val prefs = args[5] as com.monthbird.app.data.DisplayPrefs
            val ids = args[6] as Set<String>
            val lists = args[7] as List<com.monthbird.app.checklist.Checklist>
            val members = args[8] as List<com.monthbird.app.hub.model.MemberProfile>
            val anchor = if (mode == ViewMode.MONTH) m else YearMonth.from(selected)
            val visibleEvents = events.filter { it.calendarId in ids }
            val local = LocalEvents.occurrencesFor(visibleEvents, anchor, prefs.zone)
            // A scheduled checklist is a task, and a task belongs on its day.
            // Merged here rather than in a fourth flow for the reason in the
            // class doc above: every emission must be self-consistent, and a
            // task ticked on the wall updates the same list the calendar reads.
            val names = members.associate { it.fingerprint to it.displayName }
            val tasks = com.monthbird.app.checklist.ChecklistOccurrences
                .occurrencesFor(lists, anchor, prefs.zone)
                // Resolve the assignee once here, so every renderer gets a name
                // rather than a fingerprint and none of them has to hold the
                // member directory to draw a task.
                .map { occ ->
                    val fp = lists.firstOrNull { "checklist:${'$'}{it.id}" == occ.uid }?.assignee
                    val name = fp?.let { names[it] }?.takeIf { it.isNotBlank() }
                    if (name == null) occ else occ.copy(taskAssigneeName = name)
                }
            val own = if (local.isEmpty()) tasks else local + tasks
            // With nothing local (the common case) share the cached ICS
            // list instead of copying thousands of references per emission.
            if (own.isEmpty()) ics else mergeOccurrences(ics, own).also {
                PerfTrace.mark(
                    "occurrences-emitted ics=${ics.size} local=${local.size} tasks=${tasks.size}"
                )
            }
        }.flowOn(kotlinx.coroutines.Dispatchers.Default)
            .onEach {
                // Debug-only hook: the baseline harness timestamps "data on
                // screen" from this emission. No-op outside BuildConfig.DEBUG.
                com.monthbird.app.perf.PerfBaseline.onDataReady()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * NAVBAR_CONTENT §14 (v1.7/v1.8): the nextup control in the nav bar's
     * right blank zone — a parameterized component, the source is the
     * user's binding (event / birthday / any). STRUCTURED on purpose: the
     * ViewModel carries facts, ShellBar formats them with string resources.
     * Null = the control renders NOTHING (留白就是"没事"的最强表达).
     */
    data class NextUp(
        /** Event id, for the strip-yield dedupe (§14.8). */
        val key: String,
        /** The RESOLVED winner: "event" | "birthday" | "countdown". */
        val source: String,
        /** 0 far (>60min), 1 soon (15-60min), 2 imminent or ongoing. */
        val urgency: Int,
        /** event: which day the pick is on. */
        val day: LocalDate? = null,
        /** event: minutes of day of the start (ongoing => start <= now). */
        val startMinute: Int = -1,
        /** event: the start is past but the event is still running. */
        val ongoing: Boolean = false,
        /** event: the pick is tomorrow (lead shows the 明天 prefix). */
        val tomorrow: Boolean = false,
        /** birthday: whole days (Countdown.days, [past] for the side). */
        val birthdayDays: Int = 0,
        val birthdayPast: Boolean = false,
        val title: String,
    )

    private fun timedPicks(occs: List<Occurrence>, zone: java.time.ZoneId): List<Pair<Occurrence, Int>> =
        occs.filter { !it.allDay && it.startInstant != null }.mapNotNull { occ ->
            occ.startInstant!!.atZone(zone).let { z -> occ to (z.hour * 60 + z.minute) }
        }.sortedBy { it.second }

    @OptIn(ExperimentalCoroutinesApi::class)
    val nextUp: StateFlow<NextUp?> =
        combine(
            occurrences, localEvents,
            settings.settingsFlow.map {
                (it["nav_nextup_source"] ?: "event").lowercase()
            },
            settings.settingsFlow.map { it["nav_nextup_item"] ?: "" },
            displayPrefs,
        ) { occs, events, source, item, prefs ->
            val zone = prefs.zone
            val today = LocalDate.now(zone)
            val nowMin = java.time.LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val tomorrow = today.plusDays(1)
            // events: today's first upcoming (or ongoing) timed slot, else
            // tomorrow's first. Occurrences are month-anchored, so tomorrow
            // can be missing at a month boundary — the control then stays
            // silent for that day rather than show a stale pick.
            val todayTimed = timedPicks(occs.filter { it.day == today }, zone)
            val tomorrowTimed = timedPicks(occs.filter { it.day == tomorrow }, zone)
            val eventPick: Pair<Occurrence, Int>? =
                todayTimed.firstOrNull { it.second >= nowMin }
                    ?: todayTimed.lastOrNull { (occ0, m) ->
                        // ongoing: started today, still within its duration
                        val end = occ0.endInstant?.atZone(zone)?.let { z -> z.hour * 60 + z.minute }
                        m <= nowMin && (end == null || end > nowMin)
                    }
                    ?: tomorrowTimed.firstOrNull()
            val eventNextUp = eventPick?.let { (occ, m) ->
                val ongoing = occ.day == today && m <= nowMin
                // Tomorrow's 00:xx has a small m; the lead must cross
                // midnight or the pick reads as imminent (found on device).
                val minutesToStart = m - nowMin + if (occ.day == tomorrow) 24 * 60 else 0
                val urgency = when {
                    ongoing -> 2
                    minutesToStart < 15 -> 2
                    minutesToStart <= 60 -> 1
                    else -> 0
                }
                NextUp(
                    key = occ.uid ?: occ.localId ?: occ.title,
                    source = "event", urgency = urgency,
                    day = occ.day, startMinute = m, ongoing = ongoing,
                    tomorrow = occ.day == tomorrow,
                    title = occ.title,
                )
            }
            val birthdayNextUp = LocalEvents.nextCountdown(events, today, onlyId = item.takeIf { source == "birthday" && it.isNotEmpty() })?.let { cd ->
                NextUp(
                    key = cd.id, source = "birthday",
                    // §14.4 note: birthdays have no urgency tiers.
                    urgency = 0,
                    birthdayDays = cd.days, birthdayPast = cd.past,
                    title = cd.title,
                )
            }
            // §15.1 (v1.9): countdown — a user-created one-off target date.
            // No "ago" phase: past the date the entry is archived (§15.2).
            val countdownNextUp = LocalEvents.nextCountdownOnce(events, today, onlyId = item.takeIf { source == "countdown" && it.isNotEmpty() })?.let { cd ->
                NextUp(
                    key = cd.id, source = "countdown",
                    urgency = 0,
                    birthdayDays = cd.days, birthdayPast = false,
                    title = cd.title,
                )
            }
            when (source) {
                "event" -> eventNextUp
                "birthday" -> birthdayNextUp
                "countdown" -> countdownNextUp
                else -> listOfNotNull(eventNextUp, birthdayNextUp, countdownNextUp).minByOrNull { n ->
                    if (n.source == "event") {
                        val m = n.startMinute
                        if (n.day == today) m - nowMin else m - nowMin + 24 * 60
                    } else if (n.birthdayPast) Int.MAX_VALUE // "ago" never wins 'any'
                    else n.birthdayDays * 24 * 60
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** What the strip must not repeat (the ids a nextup control displays). */
    val nextUpShownEventIds: StateFlow<Set<String>> =
        combine(nextUp, displayPrefs) { nextUp, _ ->
            nextUp?.key?.takeIf { it.isNotEmpty() }?.let { setOf(it) } ?: emptySet()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val nextCountdown: StateFlow<LocalEvents.Countdown?> =
        combine(localEvents, displayPrefs, nextUpShownEventIds) { events, prefs, shown ->
            // NAVBAR_CONTENT §14.8 (v1.8): the strong strip yields — an event
            // a nextup control already shows is skipped here.
            LocalEvents.nextCountdown(events, LocalDate.now(prefs.zone), excludeIds = shown)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * §15.5 (v1.9): the config panel's second-segment rows — every yearly
     * important day as its next anniversary, plus every live countdown,
     * nearest first. Empty state text and a "新建" affordance are the UI's.
     */
    val importantChoices: StateFlow<List<LocalEvents.Countdown>> =
        combine(localEvents, displayPrefs) { events, prefs ->
            val today = LocalDate.now(prefs.zone)
            val yearly = events.filter { it.yearly }.mapNotNull { e ->
                val next = com.monthbird.app.calendar.DayDistance.nextAnniversary(e.date, today)
                val days = com.monthbird.app.calendar.DayDistance.between(today, next)
                LocalEvents.Countdown(e.id, e.title, next, days.toInt(), e.kind)
            }
            (yearly + LocalEvents.countdownList(events, today)).sortedBy { it.days }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** §15.4: the panel's source pick lands directly in the ENUM setting. */
    fun setNextUpSource(key: String) =
        viewModelScope.launch { settings.setSetting("nav_nextup_source", key) }

    /** §15.5: the second-segment pick ("" = 全部/auto). */
    fun setNextUpItem(id: String) =
        viewModelScope.launch { settings.setSetting("nav_nextup_item", id) }

    /** The control's current bindings, for the panel's tick marks. */
    val nextUpBinding: StateFlow<Pair<String, String>> =
        combine(
            settings.settingsFlow.map { (it["nav_nextup_source"] ?: "event").lowercase() },
            settings.settingsFlow.map { it["nav_nextup_item"] ?: "" },
        ) { src, item -> src to item }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "event" to "")

    /**
     * 年视图的数据 (2026-12-06): the whole year expanded in one window.
     *
     * [occurrences] is deliberately month-anchored — that is what keeps a
     * month flip cheap — so it can only ever light up the anchored month in
     * the year grid; the other eleven looked eventless (found on device:
     * "每年只有一月十二月才有事件"). The year expands its own window instead,
     * once per year flip, off the main thread. Only the year view subscribes,
     * so no other page pays for it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val yearOccurrences: StateFlow<List<Occurrence>> =
        combine(
            settings.localEventsFlow, onWallIds, _checklists, memberProfiles,
            refreshTick, feeds, month, viewMode, displayPrefs, repo.changes,
        ) { args ->
            val events = args[0] as List<LocalEvent>
            val ids = args[1] as Set<String>
            val lists = args[2] as List<com.monthbird.app.checklist.Checklist>
            val members = args[3] as List<com.monthbird.app.hub.model.MemberProfile>
            val visibleUrls = (args[5] as List<String>).toSet()
            val year = (args[6] as YearMonth).year
            val mode = args[7] as ViewMode
            val zone = (args[8] as com.monthbird.app.data.DisplayPrefs).zone
            // repo.changes (index 9) triggers re-reads without moving the key.
            val names = members.associate { it.fingerprint to it.displayName }
            val tasks = com.monthbird.app.checklist.ChecklistOccurrences
                .occurrencesBetween(
                    lists,
                    LocalDate.of(year, 1, 1),
                    LocalDate.of(year + 1, 1, 1),
                    zone,
                )
                .map { occ ->
                    val fp = lists.firstOrNull { "checklist:${it.id}" == occ.uid }?.assignee
                    val name = fp?.let { names[it] }?.takeIf { it.isNotBlank() }
                    if (name == null) occ else occ.copy(taskAssigneeName = name)
                }
            val local = LocalEvents.occurrencesBetween(
                events.filter { it.calendarId in ids },
                LocalDate.of(year, 1, 1),
                LocalDate.of(year + 1, 1, 1),
                zone,
            )
            val own = if (local.isEmpty()) tasks else local + tasks
            Triple(year, zone, visibleUrls) to Pair(mode == ViewMode.YEAR, own)
        }.flatMapLatest { (key, activeAndOwn) ->
            val (active, own) = activeAndOwn
            flow {
                if (!active) {
                    emit(emptyList())
                    return@flow
                }
                val (year, zone, visibleUrls) = key
                val subs = repo.feedsWithEvents()
                    .filter { it.subscription.url in visibleUrls }
                val start = LocalDate.of(year, 1, 1).minusDays(10)
                val end = LocalDate.of(year + 1, 1, 1).plusDays(10)
                val ics = subs.flatMap { sub ->
                    com.monthbird.app.ics.OccurrenceExpander.expand(
                        sub.events, start, end, zone, sub.subscription.colorIndex,
                    )
                }
                emit(if (own.isEmpty()) ics else mergeOccurrences(ics, own))
            }
        }.flowOn(kotlinx.coroutines.Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // Restore where the wall was left. A wall is a piece of furniture: it is
        // rebooted by a power cut, not by a person, so "the wall comes back on
        // today" loses the month someone was reading every time the mains blip.
        //
        // Done before the first frame matters: the fields start at today and are
        // replaced synchronously from the stored map, so the grid never paints
        // one month and then jumps to another.
        viewModelScope.launch {
            runCatching {
                val stored = settings.settingsFlow.first()
                val month = stored["last_month"]?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { java.time.YearMonth.parse(it) }.getOrNull() }
                val selected = stored["last_selected"]?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
                if (selected != null) {
                    _selectedDay.value = selected
                    _month.value = java.time.YearMonth.from(selected)
                } else if (month != null) {
                    _month.value = month
                }
            }
        }
        // The first cache load is a sync the user should see: same indicator
        // as a manual refresh. The grid re-reads by itself when refreshAll
        // bumps repo.changes; a second tick here expanded the month twice.
        viewModelScope.launch {
            // Follow the stored value (including LAN-driven changes); local
            // taps already updated the flow optimistically.
            settings.viewModeFlow.collect { stored ->
                if (stored == pendingViewMode) {
                    pendingViewMode = null
                } else if (pendingViewMode == null) {
                    _viewMode.value = stored
                }
            }
        }
        viewModelScope.launch {
            runCatching { settings.ensureCalendarsMigrated() }
            runCatching { settings.ensureMemberProfilesMigrated() }
            runCatching { repo.refreshAll(force = false) }
            _refreshing.value = false
        }
    }

    fun prevMonth() = moveMonth(-1)

    fun nextMonth() = moveMonth(1)

    /** 年视图翻页 (2026-12-06): a year is twelve of the same month axis. */
    /** YEAR_VIEW_DESIGN 4: tap a month card header -> month view of it. */
    fun openMonth(target: java.time.YearMonth) {
        feedback.tick()
        PerfTrace.start("month-switch")
        PerfTrace.start("month-load")
        _month.value = target
        _selectedDay.value = target.atDay(1)
        rememberPosition()
    }

    fun prevYear() = moveMonth(-12)

    fun nextYear() = moveMonth(12)

    /**
     * Swiping months keeps the day the user was looking at — jumping to the
     * 1st makes the agenda look like the swipe also picked a date.
     */
    private fun moveMonth(delta: Long) {
        // Every path that flips a month comes through here — the controls, the
        // grid's own fling, the phone's remote tap — so this is where the
        // feedback belongs rather than at each caller.
        feedback.tick()
        PerfTrace.start("month-switch")
        PerfTrace.start("month-load")
        val target = month.value.plusMonths(delta)
        val day = _selectedDay.value.dayOfMonth.coerceAtMost(target.lengthOfMonth())
        _month.value = target
        _selectedDay.value = target.atDay(day)
        rememberPosition()
    }

    fun goToday() {
        feedback.tick()
        _month.value = YearMonth.now()
        _selectedDay.value = LocalDate.now()
        rememberPosition()
    }

    /**
     * Writes the current month and selection.
     *
     * Debounced: a fling through ten months must not write ten times. The delay
     * is the same one the prefetch uses, because both are "the user has paused"
     * signals and using two different numbers would be an arbitrary difference
     * nobody could explain. `viewModelScope` cancellation gives the debounce for
     * free — each call cancels the previous pending write.
     */
    private var rememberJob: kotlinx.coroutines.Job? = null

    private fun rememberPosition() {
        val month = _month.value.toString()
        val selected = _selectedDay.value.toString()
        rememberJob?.cancel()
        rememberJob = viewModelScope.launch {
            kotlinx.coroutines.delay(PERSIST_DELAY_MS)
            runCatching {
                settings.setSetting("last_month", month)
                settings.setSetting("last_selected", selected)
            }
        }
    }

    private var prefetchJob: kotlinx.coroutines.Job? = null

    /**
     * Warm the neighbouring months so a wall user who waits a moment before
     * the next flip lands in the page cache. Delayed on purpose: on a 4-core
     * panel an eager prefetch competes with the frame currently being drawn,
     * and a fling would queue expansions nobody reads. Re-triggering cancels
     * the pending warm-up.
     */
    /**
     * The parent's month, when this hub is a router.
     *
     * Null means "not a router" — the local repository is the answer. This goes
     * through the running server's [RelayLink] rather than over HTTP to itself:
     * the relay cache lives in that process, so asking through it is the same
     * copy a remote screen gets, refreshed once instead of twice.
     *
     * A failure returns null rather than an empty list so the caller falls back
     * to whatever is cached locally. An empty month on a wall is indistinguishable
     * from a broken link, and a wall that silently forgets the family's week is
     * worse than one that is stale.
     */
    private suspend fun relayedOccurrences(anchor: YearMonth, zone: ZoneId): List<Occurrence>? {
        val server = com.monthbird.app.lan.ControlServer.current ?: return null
        if (!server.relay.isConfigured()) return null
        val from = anchor.atDay(1)
        val to = anchor.atEndOfMonth()
        val query = "?from=" + from + "&to=" + to + "&zone=" + zone.id
        val reply = server.relay.send(
            com.monthbird.app.hub.relay.RelayRequest(
                method = "GET",
                path = "/occurrences",
                query = query,
                headers = mapOf("Accept" to com.monthbird.app.control.OccurrencePage.PROTOBUF),
                body = ByteArray(0),
                sealed = false,
            ),
        )
        val ok = reply as? com.monthbird.app.hub.relay.RelayResponse.Ok ?: return null
        if (ok.status !in 200..299) return null
        return com.monthbird.app.control.OccurrencePage.parse(ok.body)?.occurrences
    }

    private fun schedulePrefetch(
        anchor: YearMonth,
        zone: ZoneId,
        visibleUrls: Set<String>,
    ) {
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(PREFETCH_DELAY_MS)
            runCatching { repo.occurrencesFor(anchor.plusMonths(1), zone, visibleUrls) }
            if (!isActive) return@launch
            runCatching { repo.occurrencesFor(anchor.minusMonths(1), zone, visibleUrls) }
        }
    }

    fun select(day: LocalDate) {
        // Tapping the day that is already selected still counts: the user is
        // asking "did that register?", and silence is the wrong answer.
        feedback.tick()
        _selectedDay.value = day
        rememberPosition()
    }

    fun refresh() {
        if (refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            // A successful refresh bumps repo.changes and the occurrence flow
            // re-reads on its own; ticking here as well expanded the same
            // month twice (visible as a double `repo-expand` on a slow panel).
            runCatching { repo.refreshAll(force = true) }
            // Feed content may have changed: reminder alarms re-derive from cache.
            runCatching {
                com.monthbird.app.data.ReminderScheduler.reschedule(getApplication())
            }
            _refreshing.value = false
        }
    }

    /**
     * Cheap freshness check: fetches only feeds older than the cache window.
     * Cheap enough to call on view switches / returning to the wall.
     */
    fun refreshIfStale() {
        if (refreshing.value) return
        viewModelScope.launch {
            // repo.changes wakes the grid if anything was downloaded.
            runCatching { repo.refreshAll(force = false) }
        }
    }

    fun addFeed(
        url: String,
        ownerFingerprint: String? = null,
        name: String = "",
    ) {
        viewModelScope.launch {
            runCatching { repo.addFeed(url, ownerFingerprint, name) }
            refresh()
        }
    }

    /** Remove by stable subscription id, or by URL for legacy callers. */
    fun removeFeed(idOrUrl: String) {
        viewModelScope.launch {
            runCatching { repo.removeFeed(idOrUrl) }
            refresh()
        }
    }

    fun setDeviceName(name: String) {
        viewModelScope.launch { settings.setDeviceName(name) }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch { settings.setKeepScreenOn(enabled) }
    }

    fun setBrightness(percent: Int) {
        viewModelScope.launch { settings.setBrightness(percent) }
    }

    fun setViewMode(mode: ViewMode) {
        if (_viewMode.value == mode) return
        pendingViewMode = mode
        _viewMode.value = mode
        viewModelScope.launch { settings.setViewMode(mode) }
        // View switch is a natural moment to pick up new events.
        refreshIfStale()
    }

    fun setMotionMode(id: String) {
        viewModelScope.launch { settings.setMotionMode(id) }
    }

    /**
     * Quick-control action: cycle CLASSIC -> MONO -> PAPER -> CLASSIC. Pure
     * string handling — the Skin enum belongs to the UI layer.
     */
    fun cycleSkin() {
        val order = listOf("CLASSIC", "MONO", "PAPER")
        val cur = order.indexOfFirst { it.equals(skin.value, true) }.let {
            if (it < 0) 0 else it
        }
        setSkin(order[(cur + 1) % order.size])
    }

    fun setSkin(id: String) {
        viewModelScope.launch { settings.setSkin(id) }
    }

    fun setReminders(enabled: Boolean) {
        viewModelScope.launch {
            settings.setReminders(enabled)
            com.monthbird.app.data.ReminderScheduler.reschedule(getApplication())
        }
    }

    fun completeWizard() {
        viewModelScope.launch { settings.setOnboardingDone() }
    }

    /** Records the current onboarding step so a killed process resumes. */
    fun onboardingStep(step: String) {
        viewModelScope.launch { settings.setOnboardingStep(step) }
    }

    fun setScreensaver(on: Boolean) {
        viewModelScope.launch { settings.setScreensaver(on) }
    }

    fun setSsIdleMin(minutes: Int) {
        viewModelScope.launch { settings.setSsIdleMin(minutes) }
    }

    fun setSsInterval(seconds: Int) {
        viewModelScope.launch { settings.setSsInterval(seconds) }
    }

    fun setSsMode(mode: String) {
        viewModelScope.launch { settings.setSsMode(mode) }
    }

    fun setWeatherLocation(city: String, lat: Double, lon: Double) {
        viewModelScope.launch {
            settings.setWeatherLocation(city, lat, lon)
            weather.refreshIfNeeded(force = true)
        }
    }

    fun postMessage(text: String) {
        viewModelScope.launch { settings.addMessage(text.trim(), System.currentTimeMillis()) }
    }

    fun addLocalEvent(event: LocalEvent) {
        // localEventsFlow already carries this edit into localOccurrences;
        // ticking the ICS trigger too only re-expanded the month for nothing.
        viewModelScope.launch { settings.addLocalEvent(event) }
    }

    fun removeLocalEvent(id: String) {
        viewModelScope.launch { settings.removeLocalEvent(id) }
    }

    fun setFontScale(raw: String) {
        viewModelScope.launch { settings.setFontScale(raw) }
    }

    fun setLanguage(tag: String) {
        viewModelScope.launch { settings.setLanguage(tag) }
    }

    /** Sets a display timezone; blank or invalid falls back to the device zone. */
    /**
     * A person typing a zone. Recorded as manual even when the text matches what
     * the network chose: the act of typing it is the statement "this is mine",
     * and the following network fixes must not win against it.
     */
    fun setTimezone(id: String) {
        val clean = id.trim()
        val valid = clean.isEmpty() || runCatching { ZoneId.of(clean) }.isSuccess
        if (!valid) return
        viewModelScope.launch { settings.setTimezone(clean, fromNetwork = false) }
    }

    fun setClock24(on: Boolean) {
        viewModelScope.launch { settings.setClock24(on) }
    }

    fun setWeekStart(day: String) {
        viewModelScope.launch { settings.setWeekStart(day) }
    }

    fun setTempUnit(unit: String) {
        viewModelScope.launch { settings.setTempUnit(unit) }
    }

    /** [insets] is left/top/right/bottom dp; empty restores the default. */
    fun setEdgeInsets(insets: List<Int>) {
        viewModelScope.launch { settings.setEdgeInsets(insets) }
    }

    fun clearCrashReport() {
        viewModelScope.launch {
            com.monthbird.app.data.CrashReporter.clear(getApplication())
            (lastCrash as MutableStateFlow).value = null
        }
    }

    /**
     * Choosing — or changing — this device's ownership. The wipe runs first
     * and unconditionally: the onboarding's subtitle promises "switching
     * later erases the calendar data on this device", and on a fresh device
     * the same path simply wipes nothing. One road for both cases, so the
     * promise cannot hold only on the road somebody tested.
     */
    fun setRole(role: String) {
        viewModelScope.launch {
            wipeCalendarData()
            settings.setRole(role)
            val app = getApplication<android.app.Application>() as com.monthbird.app.MonthbirdApp
            com.monthbird.app.data.ReminderScheduler.reschedule(app)
            app.ensureLanControl(role == com.monthbird.app.MonthbirdApp.ROLE_WALL)
        }
    }

    fun clearRole() {
        setRole("")
    }

    /**
     * Everything the settings keys point at but cannot reach: the downloaded
     * ICS page cache, the screensaver's copied photos and clips, and the
     * tables and checklists that live in the hub database rather than the
     * settings map. Each store is cleared through its own public surface —
     * deleting a Room file out from under a live DAO would corrupt it.
     */
    private suspend fun wipeCalendarData() {
        val app = getApplication<android.app.Application>()
        settings.wipeCalendarData()
        java.io.File(app.filesDir, "ics").deleteRecursively()
        java.io.File(app.filesDir, "screensaver").deleteRecursively()
        runCatching {
            com.monthbird.app.lan.AndroidTableStore.get(app).let { store ->
                store.tables().forEach { store.delete(it.id) }
            }
        }
        runCatching {
            com.monthbird.app.lan.AndroidChecklistStore.get(app).let { store ->
                store.lists().forEach { store.delete(it.id) }
            }
        }
    }

    /** DAY_VIEW_DESIGN §5: the page flip is ±1 day on the selection. */
    fun prevDay() {
        PerfTrace.start("month-switch")
        _selectedDay.value = selectedDay.value.minusDays(1)
    }

    fun nextDay() {
        PerfTrace.start("month-switch")
        _selectedDay.value = selectedDay.value.plusDays(1)
    }

    /** Week-mode navigation: slide the whole 7-day window. */
    fun prevWeek() {
        PerfTrace.start("month-switch")
        PerfTrace.start("month-load")
        PerfTrace.start("week-draw")
        _selectedDay.value = selectedDay.value.minusDays(7)
    }

    fun nextWeek() {
        PerfTrace.start("month-switch")
        PerfTrace.start("month-load")
        PerfTrace.start("week-draw")
        _selectedDay.value = selectedDay.value.plusDays(7)
    }

    /** Debug-only entry point for the scripted performance baseline. */
    fun runPerfBaseline(scenario: String) {
        if (!com.monthbird.app.BuildConfig.DEBUG) return
        viewModelScope.launch {
            com.monthbird.app.perf.PerfBaseline.run(this@MonthbirdViewModel, scenario)
        }
    }
}

/**
 * Merge local and ICS occurrences without re-allocating either side's
 * Occurrence objects. The combined list is references only; the comparator is
 * the shared, singleton instance.
 */
private fun mergeOccurrences(
    ics: List<Occurrence>,
    local: List<Occurrence>,
): List<Occurrence> {
    val out = ArrayList<Occurrence>(ics.size + local.size)
    out.addAll(ics)
    out.addAll(local)
    out.sortWith(com.monthbird.app.data.occurrenceOrder)
    return out
}
