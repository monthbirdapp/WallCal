package com.monthbird.app.hub.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection

/**
 * The hub's own database: events today, the calendar tree and revision journal
 * next.
 *
 * The schema belongs to the hub, not to a screen, so both hosts — the Android
 * wall app and a headless host on a NAS or always-on box — use the same
 * entities, DAOs and migrations. Only the driver and the file location differ;
 * see [openHubDatabase] in the `androidMain` and `jvmMain` source sets.
 */
@Database(
    entities = [
        LocalEventEntity::class,
        TableMetaEntity::class, TableCellEntity::class,
        ChecklistMetaEntity::class, ChecklistItemEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class HubDatabase : RoomDatabase() {

    abstract fun localEvents(): LocalEventDao

    abstract fun tables(): TableDao

    abstract fun checklists(): ChecklistDao

    /**
     * WAL (set by both hosts) plus `synchronous=NORMAL` keeps a one-row commit
     * off the slow fsync path on eMMC: the UI is memory-first and the commit is
     * a background durability step, not a frame dependency.
     *
     * Shared on purpose. Android's Room exposes two `onOpen` signatures, and
     * routing both hosts through the connection API is what lets this one
     * implementation actually run on both — an override of the wrong overload
     * silently does nothing.
     */
    internal object Pragmas : Callback() {
        override fun onOpen(db: SQLiteConnection) {
            super.onOpen(db)
            // A PRAGMA returns a row, so it must be stepped, not executed.
            db.prepare("PRAGMA synchronous=NORMAL").use { it.step() }
            db.prepare("PRAGMA busy_timeout=3000").use { it.step() }
        }
    }
}
