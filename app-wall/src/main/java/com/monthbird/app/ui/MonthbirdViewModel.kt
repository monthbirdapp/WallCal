package com.monthbird.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.data.LocalEvent
import com.monthbird.app.data.LocalEvents
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.data.ViewMode
import com.monthbird.app.ics.Occurrence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class MonthbirdViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = IcsRepository.get(app)
    private val settings = SettingsStore.get(app)

    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    private val _selectedDay = MutableStateFlow(LocalDate.now())
    val selectedDay: StateFlow<LocalDate> = _selectedDay.asStateFlow()

    private val _refreshing = MutableStateFlow(true)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    val keepScreenOn: StateFlow<Boolean> = settings.keepScreenOnFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val feeds: StateFlow<List<String>> = repo.feedsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Per-feed last sync errors (URL → message); empty map = all healthy. */
    val feedErrors: StateFlow<Map<String, String>> = repo.feedErrors
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val lastSync: StateFlow<Long> = settings.lastSyncFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val brightness: StateFlow<Int> = settings.brightnessFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsStore.DEFAULT_BRIGHTNESS)

    val viewMode: StateFlow<ViewMode> = settings.viewModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ViewMode.MONTH)

    /** Skin id string ("classic" / "mono"); resolved to [Skin] in the UI layer. */
    val skin: StateFlow<String> = settings.skinFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "classic")

    /** Device role ("wall" / "control" / null until first-run onboarding). */
    val role: StateFlow<String?> = settings.roleFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val reminders: StateFlow<Boolean> = settings.remindersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** True until the wall-role first-run wizard is completed or skipped. */
    val wizardDone: StateFlow<Boolean> = settings.wizardDoneFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val screensaver: StateFlow<Boolean> = settings.screensaverFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val ssInterval: StateFlow<Int> = settings.ssIntervalFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 300)

    val ssIdleMin: StateFlow<Int> = settings.ssIdleMinFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 5)

    val ssMode: StateFlow<String> = settings.ssModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "sequence")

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

    val localEvents: StateFlow<List<LocalEvent>> = settings.localEventsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Nearest birthday/anniversary (today = 0 days). */
    val nextCountdown: StateFlow<LocalEvents.Countdown?> =
        combine(settings.localEventsFlow, displayPrefs) { events, prefs ->
            LocalEvents.nextCountdown(events, LocalDate.now(prefs.zone))
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val occurrences: StateFlow<List<Occurrence>> =
        combine(
            refreshTick, feeds, month, selectedDay, viewMode, displayPrefs,
            settings.localEventsFlow,
        ) { args ->
            val m = args[2] as YearMonth
            val selected = args[3] as LocalDate
            val mode = args[4] as ViewMode
            val zone = (args[5] as com.monthbird.app.data.DisplayPrefs).zone
            val local = args[6] as List<LocalEvent>
            // Week mode slides by selected day, so its expansion window anchors there.
            val anchor = if (mode == ViewMode.WEEK) YearMonth.from(selected) else m
            flow {
                // No empty emit first: parsing the cached ICS takes seconds on
                // dense calendars, and blanking the grid mid-load reads as
                // "all events disappeared". Keep the last value until the new
                // one is ready.
                val merged = repo.occurrencesFor(anchor, zone) +
                    LocalEvents.occurrencesFor(local, anchor, zone)
                emit(merged.sortedWith(
                    compareBy<Occurrence> { it.day }
                        .thenByDescending { it.allDay }
                        .thenBy { it.startInstant ?: java.time.Instant.EPOCH }
                ))
            }
        }.flatMapLatest { it }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // The first cache load is a sync the user should see: same indicator
        // as a manual refresh, and a tick afterwards so the grid redraws with
        // anything the background refresh just downloaded.
        viewModelScope.launch {
            runCatching { repo.refreshAll(force = false) }
            refreshTick.value = System.currentTimeMillis()
            _refreshing.value = false
        }
    }

    fun prevMonth() = moveMonth(-1)

    fun nextMonth() = moveMonth(1)

    /**
     * Swiping months keeps the day the user was looking at — jumping to the
     * 1st makes the agenda look like the swipe also picked a date.
     */
    private fun moveMonth(delta: Long) {
        val target = month.value.plusMonths(delta)
        val day = _selectedDay.value.dayOfMonth.coerceAtMost(target.lengthOfMonth())
        _month.value = target
        _selectedDay.value = target.atDay(day)
    }

    fun goToday() {
        _month.value = YearMonth.now()
        _selectedDay.value = LocalDate.now()
    }

    fun select(day: LocalDate) {
        _selectedDay.value = day
    }

    fun refresh() {
        if (refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            runCatching { repo.refreshAll(force = true) }
            refreshTick.value = System.currentTimeMillis()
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
            runCatching { repo.refreshAll(force = false) }
            refreshTick.value = System.currentTimeMillis()
        }
    }

    fun addFeed(url: String) {
        viewModelScope.launch {
            runCatching { repo.addFeed(url) }
            refresh()
        }
    }

    fun removeFeed(url: String) {
        viewModelScope.launch {
            runCatching { repo.removeFeed(url) }
            refresh()
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch { settings.setKeepScreenOn(enabled) }
    }

    fun setBrightness(percent: Int) {
        viewModelScope.launch { settings.setBrightness(percent) }
    }

    fun setViewMode(mode: ViewMode) {
        viewModelScope.launch { settings.setViewMode(mode) }
        // View switch is a natural moment to pick up new events.
        refreshIfStale()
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
        viewModelScope.launch { settings.setWizardDone() }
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
        viewModelScope.launch {
            settings.addLocalEvent(event)
            refreshTick.value = System.currentTimeMillis()
        }
    }

    fun removeLocalEvent(id: String) {
        viewModelScope.launch {
            settings.removeLocalEvent(id)
            refreshTick.value = System.currentTimeMillis()
        }
    }

    fun setFontScale(raw: String) {
        viewModelScope.launch { settings.setFontScale(raw) }
    }

    fun setLanguage(tag: String) {
        viewModelScope.launch { settings.setLanguage(tag) }
    }

    /** Sets a display timezone; blank or invalid falls back to the device zone. */
    fun setTimezone(id: String) {
        val clean = id.trim()
        val valid = clean.isEmpty() || runCatching { ZoneId.of(clean) }.isSuccess
        if (!valid) return
        viewModelScope.launch { settings.setTimezone(clean) }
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

    fun clearCrashReport() {
        viewModelScope.launch {
            com.monthbird.app.data.CrashReporter.clear(getApplication())
            (lastCrash as MutableStateFlow).value = null
        }
    }

    fun setRole(role: String) {
        viewModelScope.launch {
            settings.setRole(role)
            val app = getApplication<android.app.Application>() as com.monthbird.app.MonthbirdApp
            app.ensureLanControl(role == com.monthbird.app.MonthbirdApp.ROLE_WALL)
        }
    }

    fun clearRole() {
        viewModelScope.launch { settings.setRole("") }
    }

    /** Week-mode navigation: slide the whole 7-day window. */
    fun prevWeek() {
        _selectedDay.value = selectedDay.value.minusDays(7)
    }

    fun nextWeek() {
        _selectedDay.value = selectedDay.value.plusDays(7)
    }
}
