package com.monthbird.app.hub.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase.JournalMode
import androidx.sqlite.driver.AndroidSQLiteDriver

/**
 * Android host: the hub database lives in the app's private directory and uses
 * the platform SQLite driver.
 *
 * The PRAGMA callback and the schema are shared with the headless host; only
 * the driver and the path are decided here.
 */
fun Context.openHubDatabase(): HubDatabase =
    Room.databaseBuilder<HubDatabase>(
        applicationContext,
        HubDatabase::class.java,
        "hub.db",
    )
        .setDriver(AndroidSQLiteDriver())
        .setQueryCoroutineContext(kotlinx.coroutines.Dispatchers.IO)
        .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(*HubMigrations.ALL)
        .addCallback(HubDatabase.Pragmas)
        .build()
