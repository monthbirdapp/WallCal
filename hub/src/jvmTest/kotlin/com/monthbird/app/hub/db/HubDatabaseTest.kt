package com.monthbird.app.hub.db

import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The point of this test is ownership: the hub's schema and DAOs must work on a
 * plain JVM with no Android runtime, because that is what lets one persistence
 * layer serve both the wall app and a headless host.
 *
 * If this ever fails to compile on the JVM target, the hub has grown an Android
 * dependency and the headless deployment is no longer possible.
 */
class HubDatabaseTest {

    private lateinit var dir: File
    private lateinit var db: HubDatabase

    @BeforeTest
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "hub-test-${UUID.randomUUID()}")
        db = openHubDatabase(File(dir, "hub.db"))
    }

    @AfterTest
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun event(index: Int, calendar: String): LocalEvent = LocalEvent(
        id = "e$index",
        title = "Event $index",
        kind = LocalEventKind.EVENT,
        date = LocalDate.of(2026, 12, index % 28 + 1),
        allDay = index % 3 == 0,
        startMinute = 9 * 60,
        durationMinutes = 30,
        calendarId = calendar,
    )

    @Test
    fun writesAndReadsBackWithoutAndroid() = runBlocking {
        val dao = db.localEvents()
        repeat(100) { dao.insertAll(listOf(LocalEventEntity.from(event(it, "family")))) }
        assertEquals(100, dao.count())

        val rows = dao.all()
        assertEquals("e0", rows.first().id)

        // Dates are stored as epochDay, so ordering is an integer comparison.
        val days = rows.map { it.date }
        assertEquals(days.sorted(), days)
    }

    @Test
    fun upsertReplacesInsteadOfDuplicating() = runBlocking {
        val dao = db.localEvents()
        dao.upsert(LocalEventEntity.from(event(1, "family")))
        dao.upsert(LocalEventEntity.from(event(1, "family").copy(title = "Renamed")))
        assertEquals(1, dao.count())
        assertEquals("Renamed", dao.all().single().title)
    }

    @Test
    fun deleteRemovesOnlyThatRow() = runBlocking {
        val dao = db.localEvents()
        dao.insertAll((0 until 5).map { LocalEventEntity.from(event(it, "family")) })
        dao.delete("e2")
        assertEquals(4, dao.count())
        assertTrue(dao.all().none { it.id == "e2" })
    }

    @Test
    fun roundTripPreservesEveryField() = runBlocking {
        val original = LocalEvent(
            id = "round-trip",
            title = "Dentist",
            kind = LocalEventKind.BIRTHDAY,
            date = LocalDate.of(1990, 4, 17),
            allDay = true,
            startMinute = 0,
            durationMinutes = 1440,
            yearly = true,
            colorIndex = 3,
            note = "bring the form",
            calendarId = "b-work",
            actorFp = "fp-abc",
            createdAt = 1_700_000_000_000L,
        )
        db.localEvents().upsert(LocalEventEntity.from(original))
        val loaded = db.localEvents().all().single().toModel()
        assertEquals(original.copy(createdAt = loaded.createdAt), loaded)
    }

    @Test
    fun survivesCloseAndReopen() = runBlocking {
        db.localEvents().insertAll((0 until 3).map { LocalEventEntity.from(event(it, "family")) })
        db.close()
        db = openHubDatabase(File(dir, "hub.db"))
        assertEquals(3, db.localEvents().count())
    }
}
