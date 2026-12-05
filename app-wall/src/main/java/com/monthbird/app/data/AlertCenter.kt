package com.monthbird.app.data

import com.monthbird.app.alarm.AlertSequence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The reminder that is ringing right now.
 *
 * Process-scoped and in-memory, on purpose. A wall is a kiosk: the alert it must
 * show is the one that just fired, and the process that fired it is the process
 * drawing the screen. Persisting "an alert is up" across restarts would mean a
 * wall that came back from a reboot showing yesterday's dentist appointment as
 * if it were ringing now.
 *
 * The consequence, which is deliberate: if the alert fires while the process is
 * dead, posting the full-screen alert and delivering the broadcast are the same
 * event, because the broadcast starts the process. There is no window in which an
 * alert is "owed" to a future start.
 *
 * Repeats go through [isActive] rather than by cancelling alarms. A repeat whose
 * key is no longer the active one is dropped — which is what makes dismiss work
 * across a killed process without an alarm-cancellation bookkeeping path that
 * can silently fail.
 */
object AlertCenter {

    private val _active = MutableStateFlow<AlertSequence.Ring?>(null)

    /** The ringing alert, or null. Collected by the wall to draw the overlay. */
    val active: StateFlow<AlertSequence.Ring?> = _active

    /** True while [key] is the alert on screen; a stale repeat checks this. */
    fun isActive(key: String): Boolean = _active.value?.key == key

    fun ring(ring: AlertSequence.Ring) {
        _active.value = ring
    }

    /** Dismissed: nothing more for this reminder, including an armed repeat. */
    fun dismiss() {
        _active.value = null
    }

    /**
     * Snoozed: the overlay closes, and the returned ring is the one to arm.
     *
     * Returned rather than performed here so scheduling stays with the code that
     * owns the AlarmManager. The ring is a *fresh* ring — repeat count zero —
     * because a snooze is a new decision, not a continuation: someone who
     * snoozes twice wants to be reminded twice.
     */
    fun snooze(now: java.time.Instant, minutes: Int): AlertSequence.Ring? {
        val current = _active.value ?: return null
        _active.value = null
        return current.copy(
            at = AlertSequence.snoozedAt(current, minutes, now),
            repeat = 0,
        )
    }

    /** True when this alert came from a checklisted task rather than an event. */
    fun isTask(key: String): Boolean = key.startsWith("task|")
}
