package com.monthbird.app.lan

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import dcc.v0.HubApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Visibility spec: a calendar is either on the shared wall or private to its
 * owner. Binding is sharing; a child follows its parent; the family root can
 * never be hidden; feed URLs only reach the owner/admin.
 *
 * Requests are generated messages, so these assertions read the same schema
 * the hub writes.
 */
@RunWith(AndroidJUnit4::class)
class CalendarVisibilityTest {

    private val port = 18738
    private val baseUrl = "http://127.0.0.1:$port"
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val settings = SettingsStore.get(context)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private val lan by lazy { LanTestClient(baseUrl, client) }

    private lateinit var server: ControlServer
    private lateinit var owner: DeviceIdentity
    private lateinit var other: DeviceIdentity
    private val runId = java.util.UUID.randomUUID().toString().take(8)

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
        }
        server = ControlServer(context, scope, port)
        server.start()
        owner = DeviceIdentity.generate()
        other = DeviceIdentity.generate()
        pairDevice(owner)
        pairDevice(other)
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
        }
    }

    @Test
    fun privateCalendarIsInvisibleToOtherMembersButVisibleToOwner() {
        val cal = bind(owner, name = "Private-$runId")
        assertEquals(HubApi.CalendarState.CALENDAR_STATE_MAIN, cal.state)
        assertFalse("a phone's own calendar starts private", cal.onWall)
        val calId = cal.id

        val add = HubApi.EventWrite.newBuilder()
            .setContext(context())
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setId("evt-$runId")
                    .setTitle("Secret")
                    .setKind("event")
                    .setDate(day(2026, 12, 15))
                    .setAllDay(true)
                    .setCalendarId(calId)
            )
            .build()
        assertEquals(200, lan.post(owner, "/events", add).first)

        // The owner still sees the calendar and its event.
        val ownerStatus = statusOf(owner)
        assertTrue(calendarIds(ownerStatus).contains(calId))
        assertTrue(eventIds(ownerStatus).contains("evt-$runId"))
        assertTrue(eventIds(eventsOf(owner)).contains("evt-$runId"))

        // Another paired member does not, through any read path.
        val otherStatus = statusOf(other)
        assertFalse(calendarIds(otherStatus).contains(calId))
        assertFalse(eventIds(otherStatus).contains("evt-$runId"))
        assertFalse(eventIds(eventsOf(other)).contains("evt-$runId"))
        val occ = page(other, "/occurrences?from=2026-12-01&to=2026-12-31")
        assertTrue(occ.occurrencesList.none { it.localId == "evt-$runId" })

        // Toggling it on the wall shares it with everyone.
        publish(owner, calId)
        val sharedStatus = statusOf(other)
        assertTrue(calendarIds(sharedStatus).contains(calId))
        assertTrue(eventIds(sharedStatus).contains("evt-$runId"))
    }

    @Test
    fun childFollowsParentAndRootCannotBeHidden() {
        val privateCalendar = bind(owner, name = "Mine-$runId")
        val child = bind(owner, name = "Child-$runId", parentId = privateCalendar.id)
        assertEquals(HubApi.CalendarState.CALENDAR_STATE_CHILD, child.state)
        assertFalse("a child starts where its parent is", child.onWall)

        val publicChild = bind(owner, name = "Family child-$runId", parentId = "family")
        assertTrue(publicChild.onWall)

        assertEquals(
            "child calendars follow their parent",
            400,
            lan.post(owner, "/calendars/visibility", hide(publicChild.id)).first,
        )
        assertEquals(
            "the family calendar is always shown",
            403,
            lan.post(owner, "/calendars/visibility", hide("family")).first,
        )
    }

    @Test
    fun feedUrlOnlyReachesOwnerOrAdmin() {
        val secretUrl = "http://127.0.0.1:1/secret-$runId.ics"
        val child = bind(
            owner,
            name = "School-$runId",
            kind = HubApi.CalendarKind.CALENDAR_KIND_ICS,
            url = secretUrl,
            parentId = "family",
        )
        assertEquals(secretUrl, child.url)

        val ownerUrl = statusOf(owner).subscriptionsList
            .firstOrNull { it.id == child.id }?.url
        assertEquals(secretUrl, ownerUrl)

        // An editor can see the calendar and its events, but not the bearer URL.
        val otherUrl = statusOf(other).subscriptionsList
            .firstOrNull { it.id == child.id }?.url
        assertEquals("", otherUrl)
        val seenByOther = calendarById(other, child.id)
        assertNotNull("a shared calendar is still listable", seenByOther)
        assertEquals("the feed URL must be withheld", "", seenByOther!!.url)
        assertTrue("the hub says why the url is empty", seenByOther.urlRedacted)

        // Only the owner (or an admin of an already-shared calendar) decides
        // visibility; a plain editor cannot move someone else's calendar.
        val shared = bind(owner, name = "Shared-$runId")
        publish(owner, shared.id)
        assertEquals(403, lan.post(other, "/calendars/visibility", hide(shared.id)).first)
    }

    // ---- helpers -----------------------------------------------------------

    private fun context(): HubApi.WriteContext =
        HubApi.WriteContext.newBuilder()
            .setOpId(java.util.UUID.randomUUID().toString())
            .build()

    private fun day(year: Int, month: Int, day: Int): dcc.v0.DeviceCalendarCore.CalendarDate =
        dcc.v0.DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(year).setMonth(month).setDay(day)
            .build()

    private fun bind(
        phone: DeviceIdentity,
        name: String,
        kind: HubApi.CalendarKind = HubApi.CalendarKind.CALENDAR_KIND_LOCAL,
        url: String = "",
        parentId: String = "",
    ): HubApi.CalendarNode {
        val request = HubApi.CalendarBindRequest.newBuilder()
            .setContext(context())
            .setName(name)
            .setKind(kind)
            .setUrl(url)
            .setParentId(parentId)
            .build()
        val (code, bytes) = lan.post(phone, "/calendars/bind", request)
        assertEquals("bind $name failed", 200, code)
        return HubApi.CalendarResponse.parseFrom(bytes).calendar
    }

    private fun publish(phone: DeviceIdentity, id: String) {
        val show = HubApi.CalendarVisibilityWrite.newBuilder()
            .setContext(context())
            .setId(id)
            .setOnWall(true)
            .build()
        assertEquals(200, lan.post(phone, "/calendars/visibility", show).first)
    }

    private fun hide(id: String): HubApi.CalendarVisibilityWrite =
        HubApi.CalendarVisibilityWrite.newBuilder()
            .setContext(context())
            .setId(id)
            .setOnWall(false)
            .build()

    private fun statusOf(phone: DeviceIdentity): HubApi.StatusSnapshot {
        val (code, bytes) = lan.get(phone, "/status")
        assertEquals(200, code)
        return HubApi.StatusSnapshot.parseFrom(bytes)
    }

    private fun eventsOf(phone: DeviceIdentity): HubApi.EventListResponse {
        val (code, bytes) = lan.get(phone, "/events")
        assertEquals(200, code)
        return HubApi.EventListResponse.parseFrom(bytes)
    }

    private fun page(phone: DeviceIdentity, path: String): HubApi.OccurrencePage {
        val (code, bytes) = lan.get(phone, path)
        assertEquals(200, code)
        return HubApi.OccurrencePage.parseFrom(bytes)
    }

    private fun calendarById(phone: DeviceIdentity, id: String): HubApi.CalendarNode? {
        val (code, bytes) = lan.get(phone, "/calendars")
        assertEquals(200, code)
        return HubApi.CalendarListResponse.parseFrom(bytes).calendarsList.firstOrNull { it.id == id }
    }

    private fun calendarIds(status: HubApi.StatusSnapshot): Set<String> =
        status.calendarsList.map { it.id }.toSet()

    private fun eventIds(status: HubApi.StatusSnapshot): Set<String> =
        status.reported.localEventsList.map { it.id }.toSet()

    private fun eventIds(list: HubApi.EventListResponse): Set<String> =
        list.eventsList.map { it.id }.toSet()

    private fun pairDevice(phone: DeviceIdentity) {
        val wall = runBlocking { settings.identity() }
        val payload = PairingPayload(
            unitId = runBlocking { settings.unitId() },
            host = "127.0.0.1",
            port = port,
            wallSignKey = wall.publicIdentity().signKey,
            wallSealKey = wall.publicIdentity().sealKey,
            secret = runBlocking { settings.rotatePairingSecret() },
        )
        val request = Pairing.request(payload, phone, "test phone")
        val body = HubApi.PairRequest.newBuilder()
            .setUnitId(request.unitId)
            .setName(request.name)
            .setSignKey(request.phoneSignKey)
            .setSealKey(request.phoneSealKey)
            .setTimestamp(request.timestamp)
            .setProof(request.proof)
            .build()
        assertEquals(200, lan.post(phone, "/pair", body).first)
    }
}
