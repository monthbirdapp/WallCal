package com.monthbird.app.hub.policy

import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import java.time.LocalDate
import java.util.UUID

/** Why a write was rejected; the transport layer turns this into a status code. */
sealed interface EventInput {
    data class Accepted(val event: LocalEvent) : EventInput
    data class Rejected(val reason: String) : EventInput
}

/**
 * Validates a locally-created event coming off the wire.
 *
 * The clamping rules live here rather than in a handler because they are the
 * difference between "the wall shows something odd" and "the wall crashes":
 * a start minute outside a day, a zero-length event, or an empty title each
 * break a different renderer. One place decides, so the local UI and the LAN
 * path cannot disagree.
 *
 * Times are wall-clock minutes on purpose: a birthday must stay on its date
 * when the device zone changes, which an instant alone cannot express.
 */
object EventInputRules {

    const val MAX_TITLE = 100
    const val MAX_NOTE = 500
    private const val MIN_DURATION = 5
    private const val MAX_DURATION = 24 * 60
    private const val MINUTES_PER_DAY = 24 * 60

    data class Raw(
        val id: String?,
        val title: String,
        val kind: String?,
        val date: LocalDate?,
        val allDay: Boolean?,
        val startMinute: Int?,
        val durationMinutes: Int?,
        val yearly: Boolean?,
        val colorIndex: Int?,
        val note: String?,
        val calendarId: String?,
        val actorFp: String?,
        val createdAt: Long?,
        /** Generator for ids when the caller did not supply one. */
        val newId: () -> String = { UUID.randomUUID().toString() },
        val now: () -> Long = { System.currentTimeMillis() },
    )

    fun validate(raw: Raw): EventInput {
        val title = raw.title.trim().take(MAX_TITLE)
        if (title.isEmpty()) return EventInput.Rejected("title required")
        val date = raw.date ?: return EventInput.Rejected("date required")
        val kind = LocalEventKind.from(raw.kind)
        val allDay = raw.allDay ?: (kind != LocalEventKind.EVENT)
        val yearly = raw.yearly ?: (kind != LocalEventKind.EVENT)

        val duration = (raw.durationMinutes ?: 60).coerceIn(MIN_DURATION, MAX_DURATION)
        // An all-day entry occupies the day; a timed one must fit inside it.
        val startMinute = if (allDay) 0
        else (raw.startMinute ?: 0).coerceIn(0, MINUTES_PER_DAY - 1)

        return EventInput.Accepted(
            LocalEvent(
                id = raw.id?.takeIf { it.isNotBlank() } ?: raw.newId(),
                title = title,
                kind = kind,
                date = date,
                allDay = allDay,
                startMinute = startMinute,
                durationMinutes = if (allDay) MAX_DURATION else duration,
                yearly = yearly,
                colorIndex = (raw.colorIndex ?: 0).coerceAtLeast(0),
                note = raw.note?.take(MAX_NOTE).orEmpty(),
                calendarId = raw.calendarId?.takeIf { it.isNotBlank() }
                    ?: com.monthbird.app.hub.model.CalendarNode.ROOT_ID,
                actorFp = raw.actorFp?.takeIf { it.isNotBlank() },
                createdAt = raw.createdAt ?: raw.now(),
            )
        )
    }
}
