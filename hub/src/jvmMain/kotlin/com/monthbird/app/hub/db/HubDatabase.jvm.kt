package com.monthbird.app.hub.db

import androidx.room.Room
import androidx.room.RoomDatabase.JournalMode
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

/**
 * Headless host: the hub database lives wherever the config says and uses the
 * bundled SQLite, so the host's libsqlite version cannot change behaviour.
 *
 * The PRAGMA callback and the schema are shared with the Android host; only the
 * driver and the path are decided here.
 */
fun openHubDatabase(path: File): HubDatabase {
    path.absoluteFile.parentFile?.mkdirs()
    return Room.databaseBuilder<HubDatabase>(name = path.absolutePath)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(*HubMigrations.ALL)
        .addCallback(HubDatabase.Pragmas)
        .build()
}
