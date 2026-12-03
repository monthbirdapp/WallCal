package com.monthbird.app.hub

import com.monthbird.app.hub.db.HubDatabase
import com.monthbird.app.hub.db.LocalEventEntity
import com.monthbird.app.hub.db.openHubDatabase
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stands in for a headless host: build the database at an arbitrary path, from
 * a plain JVM with no Android runtime, and serve a range query. This is the
 * shape a NAS or always-on box would use.
 */
class HubHostSmokeTest {

    @Test
    fun opensAtAnArbitraryPathLikeAHeadlessHostWould() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "hub-host-${UUID.randomUUID()}")
        // A nested path that does not exist yet: a host config points at a
        // fresh directory, and the hub is expected to create it.
        val dbFile = File(File(root, "var/lib/monthbird"), "hub.db")
        val db = openHubDatabase(dbFile)
        try {
            // Room opens lazily: the directory is created eagerly, but the
            // file itself appears on the first statement. A host that only
            // cares about a writable path must probe with a query, not by
            // checking for the file after opening.
            assertTrue(dbFile.parentFile!!.isDirectory, "hub created its parent directory")
            assertFalse(dbFile.exists(), "opening alone touches no file")

            val dao = db.localEvents()
            dao.insertAll(
                (1..12).map { day ->
                    LocalEventEntity.from(
                        LocalEvent(
                            id = "e$day",
                            title = "Event $day",
                            kind = LocalEventKind.EVENT,
                            date = LocalDate.of(2026, 12, day),
                            allDay = false,
                            startMinute = 9 * 60,
                            calendarId = "family",
                        )
                    )
                }
            )
            assertEquals(12, dao.count())
            assertTrue(dbFile.exists(), "first query materialised the database")

            db.close()
            // Reopening proves the file is a real database, not a temp handle.
            val reopened = openHubDatabase(dbFile)
            try {
                assertEquals(12, reopened.localEvents().count())
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
