package com.monthbird.app.hub.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import java.time.LocalDate

/**
 * One local event row. Dates are stored as epochDay so range checks are integer
 * comparisons and the index is usable; the JSON blob is gone, so an edit writes
 * one row instead of re-serialising the whole list.
 */
@Entity(
    tableName = "local_events",
    indices = [
        Index(value = ["calendar_id"]),
        Index(value = ["date", "start_minute"]),
    ],
)
data class LocalEventEntity(
    @PrimaryKey val id: String,
    val title: String,
    val kind: String,
    /** LocalDate.toEpochDay(); keeps ordering and range queries cheap. */
    val date: Long,
    @ColumnInfo(name = "all_day") val allDay: Boolean,
    @ColumnInfo(name = "start_minute") val startMinute: Int,
    @ColumnInfo(name = "duration_minutes") val durationMinutes: Int,
    val yearly: Boolean,
    @ColumnInfo(name = "color_index") val colorIndex: Int,
    val note: String,
    @ColumnInfo(name = "calendar_id") val calendarId: String,
    @ColumnInfo(name = "actor_fp") val actorFp: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
) {
    fun toModel(): LocalEvent = LocalEvent(
        id = id,
        title = title,
        kind = LocalEventKind.from(kind),
        date = LocalDate.ofEpochDay(date),
        allDay = allDay,
        startMinute = startMinute,
        durationMinutes = durationMinutes,
        yearly = yearly,
        colorIndex = colorIndex,
        note = note,
        calendarId = calendarId,
        actorFp = actorFp,
        createdAt = createdAt,
    )

    companion object {
        fun from(event: LocalEvent): LocalEventEntity = LocalEventEntity(
            id = event.id,
            title = event.title,
            kind = event.kind.name.lowercase(),
            date = event.date.toEpochDay(),
            allDay = event.allDay,
            startMinute = event.startMinute,
            durationMinutes = event.durationMinutes,
            yearly = event.yearly,
            colorIndex = event.colorIndex,
            note = event.note,
            calendarId = event.calendarId,
            actorFp = event.actorFp,
            createdAt = event.createdAt,
        )
    }
}
