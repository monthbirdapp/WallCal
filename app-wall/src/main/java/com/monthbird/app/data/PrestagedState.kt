package com.monthbird.app.data

/**
 * What [com.monthbird.app.MonthbirdApp.onCreate] read from the store before
 * any UI existed (COLD_START §4). The first composition seeds from this, so a
 * configured device starts on its own screen instead of guessing "loading".
 *
 * `null` means onCreate has not run or its synchronous read failed; the UI
 * must answer that with the splash, never with a first-run screen.
 */
object PrestagedState {

    data class Snapshot(val role: String, val onboardingDone: Boolean)

    @Volatile
    var current: Snapshot? = null
        private set

    fun record(role: String, onboardingDone: Boolean) {
        current = Snapshot(role, onboardingDone)
    }
}
