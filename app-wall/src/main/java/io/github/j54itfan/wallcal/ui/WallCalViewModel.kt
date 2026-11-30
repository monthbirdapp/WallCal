package io.github.monthbirdapp.wallcal.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.monthbirdapp.wallcal.data.IcsRepository
import io.github.monthbirdapp.wallcal.data.SettingsStore
import io.github.monthbirdapp.wallcal.ics.Occurrence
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

class WallCalViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = IcsRepository.get(app)
    private val settings = SettingsStore.get(app)

    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    private val _selectedDay = MutableStateFlow(LocalDate.now())
    val selectedDay: StateFlow<LocalDate> = _selectedDay.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    val keepScreenOn: StateFlow<Boolean> = settings.keepScreenOnFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val feeds: StateFlow<List<String>> = repo.feedsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val lastSync: StateFlow<Long> = settings.lastSyncFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    private val refreshTick = MutableStateFlow(0L)

    @OptIn(ExperimentalCoroutinesApi::class)
    val occurrences: StateFlow<List<Occurrence>> =
        combine(refreshTick, feeds, month) { tick, _, _ -> tick }
            .flatMapLatest {
                flow {
                    emit(emptyList())
                    emit(repo.occurrencesFor(_month.value, ZoneId.systemDefault()))
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { repo.refreshAll(force = false) }
    }

    fun prevMonth() {
        _month.value = month.value.minusMonths(1)
        _selectedDay.value = month.value.atDay(1)
    }

    fun nextMonth() {
        _month.value = month.value.plusMonths(1)
        _selectedDay.value = month.value.atDay(1)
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
            _refreshing.value = false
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
}
