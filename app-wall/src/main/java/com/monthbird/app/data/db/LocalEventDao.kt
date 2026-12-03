package com.monthbird.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface LocalEventDao {

    @Query("SELECT * FROM local_events ORDER BY date, start_minute, id")
    suspend fun all(): List<LocalEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: LocalEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<LocalEventEntity>)

    @Query("DELETE FROM local_events WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM local_events")
    suspend fun count(): Int
}
