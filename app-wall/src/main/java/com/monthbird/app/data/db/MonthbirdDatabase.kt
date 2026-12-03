package com.monthbird.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local event storage. WAL + `synchronous=NORMAL` keeps a one-row commit off
 * the slow fsync path on eMMC: the UI is memory-first and the commit is a
 * background durability step, not a frame dependency.
 */
@Database(entities = [LocalEventEntity::class], version = 1, exportSchema = true)
abstract class MonthbirdDatabase : RoomDatabase() {

    abstract fun localEvents(): LocalEventDao

    companion object {
        @Volatile
        private var instance: MonthbirdDatabase? = null

        fun get(context: Context): MonthbirdDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MonthbirdDatabase::class.java,
                    "monthbird.db",
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .addCallback(object : Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            // WAL already makes commits cheap; NORMAL avoids a
                            // full fsync per event on low-end storage.
                            // PRAGMA statements return a row, so they must go
                            // through query(), not execSQL().
                            db.query("PRAGMA synchronous=NORMAL").use { it.moveToFirst() }
                            db.query("PRAGMA busy_timeout=3000").use { it.moveToFirst() }
                        }
                    })
                    .build()
                    .also { instance = it }
            }
    }
}
