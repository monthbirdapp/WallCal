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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Write-path semantics shared by every mutation: an `op_id` replay must apply
 * once, and a stale `base_rev` must be refused instead of overwriting a change
 * another device made first.
 *
 * The gate inputs are fields of [HubApi.WriteContext], so these tests set the
 * same message the app sends rather than spelling request keys by hand.
 */
@RunWith(AndroidJUnit4::class)
class OpSemanticsTest {

    private val port = 18736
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

    /** Op ids and event ids must not collide with a previous run's journal. */
    private val runId = java.util.UUID.randomUUID().toString().take(8)

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setBrightness(100)
        }
        server = ControlServer(context, scope, port)
        server.start()
        owner = DeviceIdentity.generate()
        pairDevice()
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setBrightness(100)
        }
    }

    @Test
    fun replayedEventOpAppliesOnce() {
        val request = HubApi.EventWrite.newBuilder()
            .setContext(op("op-evt-$runId"))
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setId("evt-op-$runId")
                    .setTitle("Once")
                    .setKind("event")
                    .setDate(day(2026, 12, 11))
                    .setAllDay(false)
                    .setStartMinute(600)
                    .setDurationMinutes(30)
                    .setCalendarId("family")
            )
            .build()

        val (firstCode, firstBody) = lan.post(owner, "/events", request)
        assertEquals(200, firstCode)
        val rev = HubApi.AckResponse.parseFrom(firstBody).revision

        // Same op id, same body: the wall must not create a second event. The
        // message is immutable, so the retry is literally the same bytes.
        val (replayCode, replayBody) = lan.post(owner, "/events", request)
        assertEquals(200, replayCode)
        assertEquals(rev, HubApi.AckResponse.parseFrom(replayBody).revision)

        val events = HubApi.EventListResponse.parseFrom(lan.get(owner, "/events").second)
            .eventsList.count { it.id == "evt-op-$runId" }
        assertEquals(1, events)
    }

    @Test
    fun staleBaseRevIsRefusedAndFreshOneApplies() {
        val current = statusRevision()
        assertTrue("need a non-zero revision", current > 0)

        val stale = brightness("op-set-stale-$runId", 42, baseRev = current - 1)
        val (staleCode, staleBody) = lan.post(owner, "/settings", stale)
        assertEquals(409, staleCode)
        assertEquals("a conflict reports the revision to retry from", current, HubApi.HubError.parseFrom(staleBody).revision)
        assertEquals(100, reportedBrightness())

        val fresh = brightness("op-set-fresh-$runId", 42, baseRev = current)
        assertEquals(200, lan.post(owner, "/settings", fresh).first)
        assertEquals(42, reportedBrightness())
    }

    @Test
    fun replayedSettingsOpDoesNotApplyASecondPayload() {
        assertEquals(200, lan.post(owner, "/settings", brightness("op-set-once-$runId", 55)).first)
        assertEquals(55, reportedBrightness())
        val rev = statusRevision()

        // A retry with the same op id but a different body must be treated as
        // a duplicate, not as a new desired state.
        assertEquals(200, lan.post(owner, "/settings", brightness("op-set-once-$runId", 66)).first)
        assertEquals(55, reportedBrightness())
        assertEquals(rev, statusRevision())
    }

    // ---- helpers -----------------------------------------------------------

    private fun op(id: String): HubApi.WriteContext =
        HubApi.WriteContext.newBuilder().setOpId(id).build()

    private fun day(year: Int, month: Int, day: Int): dcc.v0.DeviceCalendarCore.CalendarDate =
        dcc.v0.DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(year).setMonth(month).setDay(day)
            .build()

    private fun brightness(id: String, value: Int, baseRev: Long = 0): HubApi.SettingsWrite =
        HubApi.SettingsWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId(id).setBaseRev(baseRev))
            .setDesired(HubApi.DesiredSettings.newBuilder().setBrightness(value))
            .build()

    private fun statusRevision(): Long =
        HubApi.StatusSnapshot.parseFrom(lan.get(owner, "/status").second).revision

    private fun reportedBrightness(): Int =
        HubApi.StatusSnapshot.parseFrom(lan.get(owner, "/status").second).reported.brightness

    private fun pairDevice() {
        val wall = runBlocking { settings.identity() }
        val payload = PairingPayload(
            unitId = runBlocking { settings.unitId() },
            host = "127.0.0.1",
            port = port,
            wallSignKey = wall.publicIdentity().signKey,
            wallSealKey = wall.publicIdentity().sealKey,
            secret = runBlocking { settings.rotatePairingSecret() },
        )
        val request = Pairing.request(payload, owner, "test phone")
        val body = HubApi.PairRequest.newBuilder()
            .setUnitId(request.unitId)
            .setName(request.name)
            .setSignKey(request.phoneSignKey)
            .setSealKey(request.phoneSealKey)
            .setTimestamp(request.timestamp)
            .setProof(request.proof)
            .build()
        assertEquals(200, lan.post(owner, "/pair", body).first)
    }
}
