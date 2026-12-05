package com.monthbird.app.lan

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.control.ControlViewModel
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.crypto.PublicIdentity
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.pairing.SignedRequest
import dcc.v0.HubApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Exercises the real HTTP surface: pair with a one-time secret, then prove
 * that unpaired and replayed requests are refused while signed requests work
 * and carry a wall signature.
 *
 * Requests are built as generated protobuf messages — the same classes the
 * controller sends — so a wire change breaks this test at compile time rather
 * than at the assertion.
 */
@RunWith(AndroidJUnit4::class)
class PairingAuthTest {

    private val port = 18734
    private val baseUrl = "http://127.0.0.1:$port"
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsStore.get(context)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private val lan by lazy { LanTestClient(baseUrl, client) }

    private lateinit var server: ControlServer

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setDeviceName("")
        }
        server = ControlServer(context, scope, port)
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setDeviceName("")
        }
    }

    @Test
    fun controllerPairsWithScannedPayloadAndTalksSigned() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val secret = runBlocking { settings.rotatePairingSecret() }
        val wallPublic = wall.publicIdentity()
        val payload = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )

        val vm = ControlViewModel(app)
        vm.pairAndBind(payload)
        waitUntil { vm.online.value }
        assertEquals(unitId, vm.status.value?.unitId)
        assertTrue(vm.selected.value?.paired == true)

        // A signed mutation must land on the wall too.
        vm.setKeepScreenOn(false)
        waitUntil { runBlocking { settings.keepScreenOnFlow.first() } == false }
        Thread.sleep(300)
        assertEquals(null, vm.message.value)
        vm.setKeepScreenOn(true)
    }

    @Test
    fun rolesAreAssignedAndEnforced() {
        val payloads = payloadFactory()
        val owner = DeviceIdentity.generate()
        val editor = DeviceIdentity.generate()
        pairDevice(payloads(), owner)
        pairDevice(payloads(), editor)

        val stored = runBlocking { settings.pairedControllers() }
        assertEquals(
            ControllerRole.OWNER,
            stored.first { it.fingerprint == owner.publicIdentity().fingerprint() }.role,
        )
        assertEquals(
            ControllerRole.EDITOR,
            stored.first { it.fingerprint == editor.publicIdentity().fingerprint() }.role,
        )

        // An editor may write calendar events but not change wall settings.
        val event = HubApi.EventWrite.newBuilder()
            .setContext(context())
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setId("e-role")
                    .setTitle("Roles")
                    .setKind("event")
                    .setDate(day(2026, 12, 10))
                    .setAllDay(false)
                    .setStartMinute(600)
            )
            .build()
        assertEquals(200, lan.post(editor, "/events", event).first)
        assertEquals(403, lan.post(editor, "/settings", brightness(80)).first)
        // Member list is readable by every paired controller (owner picker for
        // subscriptions); only role changes require admin.
        assertEquals(200, lan.get(editor, "/controllers").first)

        // The owner can promote the editor to admin, which unlocks settings.
        val promote = HubApi.RoleWrite.newBuilder()
            .setContext(context())
            .setFingerprint(editor.publicIdentity().fingerprint())
            .setRole(HubApi.ControllerRole.CONTROLLER_ROLE_ADMIN)
            .build()
        assertEquals(200, lan.post(owner, "/controllers/role", promote).first)
        assertEquals(200, lan.post(editor, "/settings", brightness(80)).first)
    }

    @Test
    fun profilesSubscriptionsAndDeviceName() {
        val payloads = payloadFactory()
        val owner = DeviceIdentity.generate()
        val other = DeviceIdentity.generate()
        pairDevice(payloads(), owner)
        pairDevice(payloads(), other)
        val ownerFp = owner.publicIdentity().fingerprint()
        val otherFp = other.publicIdentity().fingerprint()

        // Colours are unique per member, so pick free slots: earlier tests in
        // this process leave other paired members behind.
        val usedColors = runBlocking { settings.memberProfiles() }
            .filter { it.fingerprint != ownerFp && it.fingerprint != otherFp }
            .map { it.colorIndex }
            .toSet()
        val ownerColor = (0 until MemberProfile.COLOR_COUNT).first { it !in usedColors }
        val otherColor = (0 until MemberProfile.COLOR_COUNT)
            .first { it !in usedColors && it != ownerColor }

        // Per-wall appearance: name, avatar, family role, colour.
        assertEquals(
            200,
            lan.post(owner, "/profile", profile("Alice", "🐰", "Mom", ownerColor)).first,
        )
        assertEquals(
            200,
            lan.post(other, "/profile", profile("Bob", "", "Dad", otherColor)).first,
        )

        // A colour already held by another member is rejected, not silently
        // shared: two members with one colour break the timeline columns.
        assertEquals(
            400,
            lan.post(
                other, "/profile",
                HubApi.ProfileWrite.newBuilder().setContext(context())
                    .setColorIndex(ownerColor).build(),
            ).first,
        )

        // Wall device name: owner can rename, a plain editor cannot.
        assertEquals(200, lan.post(owner, "/device/name", rename("Kitchen")).first)
        assertEquals(403, lan.post(other, "/device/name", rename("Hallway")).first)

        // A subscription belongs to its owner and inherits that member colour.
        assertEquals(
            200,
            lan.post(
                owner, "/feeds",
                HubApi.FeedWrite.newBuilder()
                    .setContext(context())
                    .setUrl("http://127.0.0.1:1/work.ics")
                    .setName("Work")
                    .setOwnerFp(ownerFp)
                    .build(),
            ).first,
        )

        val status = statusOf(owner)
        assertEquals("Kitchen", status.deviceName)
        val ownerMember = status.membersList.first { it.fingerprint == ownerFp }
        assertEquals("Alice", ownerMember.displayName)
        assertEquals("Mom", ownerMember.familyRole)
        assertEquals(ownerColor, ownerMember.colorIndex)
        val otherMember = status.membersList.first { it.fingerprint == otherFp }
        assertEquals("Bob", otherMember.displayName)
        assertEquals(otherColor, otherMember.colorIndex)

        assertEquals(1, status.subscriptionsCount)
        assertEquals(ownerFp, status.getSubscriptions(0).ownerFp)
        assertEquals("Work", status.getSubscriptions(0).name)
        assertEquals(ownerColor, status.getSubscriptions(0).colorIndex)

        // The caller's own profile is echoed for the profile editor.
        assertEquals("Alice", status.me.displayName)
    }

    @Test
    fun calendarTreeBindingSharingAndRoles() {
        val payloads = payloadFactory()
        val owner = DeviceIdentity.generate()
        val editor = DeviceIdentity.generate()
        val viewer = DeviceIdentity.generate()
        pairDevice(payloads(), owner)
        pairDevice(payloads(), editor)
        pairDevice(payloads(), viewer)
        val editorFp = editor.publicIdentity().fingerprint()
        val viewerFp = viewer.publicIdentity().fingerprint()
        assertEquals(
            200,
            lan.post(
                owner, "/controllers/role",
                HubApi.RoleWrite.newBuilder().setContext(context())
                    .setFingerprint(viewerFp)
                    .setRole(HubApi.ControllerRole.CONTROLLER_ROLE_VIEWER)
                    .build(),
            ).first,
        )

        // Owner binds an ICS child under the family root.
        fun bindSchool() = bindRequest("School", HubApi.CalendarKind.CALENDAR_KIND_ICS)
            .setUrl("http://127.0.0.1:1/school.ics")
            .setParentId("family")
            .build()
        val (bindCode, bindBytes) = lan.post(owner, "/calendars/bind", bindSchool())
        assertEquals(200, bindCode)
        val school = HubApi.CalendarResponse.parseFrom(bindBytes).calendar
        val schoolId = school.id
        assertEquals(HubApi.CalendarState.CALENDAR_STATE_CHILD, school.state)
        assertEquals("family", school.parentId)
        assertEquals(HubApi.CalendarAccess.CALENDAR_ACCESS_OWNER, school.access)

        // The same source cannot be bound twice on one wall. A fresh request is
        // used because the op id travels inside the message: re-sending the
        // first one verbatim is a replay, which the gate answers with 200.
        assertEquals(409, lan.post(owner, "/calendars/bind", bindSchool()).first)

        // An editor may bind their own calendar below the family root.
        val editorBind = bindRequest("Editor local", HubApi.CalendarKind.CALENDAR_KIND_LOCAL)
            .setParentId("family")
            .build()
        val (editorCode, editorBytes) = lan.post(editor, "/calendars/bind", editorBind)
        assertEquals(200, editorCode)
        val editorCalendar = HubApi.CalendarResponse.parseFrom(editorBytes).calendar
        assertEquals(editorFp, editorCalendar.ownerFp)
        assertEquals(HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT, editorCalendar.access)

        // A child can never become a parent.
        assertEquals(
            400,
            lan.post(
                owner, "/calendars/bind",
                bindRequest("Nested", HubApi.CalendarKind.CALENDAR_KIND_LOCAL)
                    .setParentId(schoolId).build(),
            ).first,
        )

        // A viewer may not bind anything.
        assertEquals(
            403,
            lan.post(
                viewer, "/calendars/bind",
                bindRequest("Viewer local", HubApi.CalendarKind.CALENDAR_KIND_LOCAL)
                    .setParentId("family").build(),
            ).first,
        )

        // Owner shares the child with the editor (edit) and viewer (edit, but
        // the viewer's wall role caps it at READ).
        assertEquals(200, lan.post(owner, "/calendars/share", grant(schoolId, editorFp)).first)
        assertEquals(200, lan.post(owner, "/calendars/share", grant(schoolId, viewerFp)).first)

        assertEquals(
            HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT,
            calendarById(editor, schoolId)?.access,
        )
        assertEquals(
            HubApi.CalendarAccess.CALENDAR_ACCESS_READ,
            calendarById(viewer, schoolId)?.access,
        )

        // The editor cannot re-share: their effective access on the child is EDIT.
        assertEquals(403, lan.post(editor, "/calendars/share", grant(schoolId, viewerFp)).first)

        // The family root can never be unbound; a child can.
        assertEquals(
            403,
            lan.post(
                owner, "/calendars/unbind",
                HubApi.CalendarIdRequest.newBuilder().setContext(context()).setId("family").build(),
            ).first,
        )
        assertEquals(
            200,
            lan.post(
                owner, "/calendars/unbind",
                HubApi.CalendarIdRequest.newBuilder().setContext(context())
                    .setId(schoolId).build(),
            ).first,
        )
        assertNull(calendarById(owner, schoolId))
    }

    @Test
    fun revisionJournalSyncAndLive() {
        val owner = DeviceIdentity.generate()
        pairDevice(payloadFactory()(), owner)
        val ownerFp = owner.publicIdentity().fingerprint()

        val baseRev = statusOf(owner).revision
        val suffix = System.currentTimeMillis().toString().takeLast(8)
        val eventId = "e-sync-$suffix"
        val opId = "op-sync-$suffix"
        val add = HubApi.EventWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId(opId))
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setId(eventId)
                    .setTitle("Sync test")
                    .setKind("event")
                    .setDate(day(2026, 12, 10))
                    .setAllDay(true)
            )
            .build()
        val (addCode, addBytes) = lan.post(owner, "/events", add)
        assertEquals(200, addCode)
        val changedRev = HubApi.AckResponse.parseFrom(addBytes).revision
        assertEquals(baseRev + 1, changedRev)

        // Delta names the event and is not a snapshot.
        val sync = HubApi.SyncResponse.parseFrom(
            lan.get(owner, "/sync?since=$baseRev").second
        ).delta
        assertEquals(false, sync.snapshotRequired)
        assertEquals(changedRev, sync.revision)
        assertTrue(sync.changesList.any { it.entityId == eventId && it.action == "upsert" })

        // Replaying the same op id must not duplicate the event or bump again.
        val (replayCode, replayBytes) = lan.post(owner, "/events", add)
        assertEquals(200, replayCode)
        assertEquals(changedRev, HubApi.AckResponse.parseFrom(replayBytes).revision)
        val events = HubApi.EventListResponse.parseFrom(
            lan.get(owner, "/events").second
        ).eventsList.filter { it.id == eventId }
        assertEquals(1, events.size)
        assertEquals("family", events.first().calendarId)
        assertEquals(ownerFp, events.first().actorFp)

        // Already-changed long-poll returns immediately; an idle one times out.
        val liveNow = HubApi.LiveResponse.parseFrom(
            lan.get(owner, "/live?since=$baseRev&wait=3").second
        )
        assertTrue(liveNow.changed)
        val liveIdle = HubApi.LiveResponse.parseFrom(
            lan.get(owner, "/live?since=$changedRev&wait=1").second
        )
        assertTrue(!liveIdle.changed)
    }

    @Test
    fun anAssignedTaskCarriesTheMembersNameOnThePage() {
        // The whole chain a wall and a phone both rely on: pair, name the
        // member, create a task assigned to that fingerprint, then read the
        // occurrence page. The page must carry "Alice", not her fingerprint —
        // a controller drawing that page would otherwise show a hash.
        val owner = DeviceIdentity.generate()
        pairDevice(payloadFactory()(), owner)
        val ownerFp = owner.publicIdentity().fingerprint()

        val usedColors = runBlocking { settings.memberProfiles() }
            .filter { it.fingerprint != ownerFp }
            .map { it.colorIndex }
            .toSet()
        val color = (0 until MemberProfile.COLOR_COUNT).first { it !in usedColors }
        assertEquals(200, lan.post(owner, "/profile", profile("Alice", "", "Mom", color)).first)

        val suffix = System.currentTimeMillis().toString().takeLast(8)
        val listId = "shop-$suffix"

        // Create the list with the assignment in one write; the route applies
        // `assignee` exactly as the wall's own picker does.
        assertEquals(
            200,
            lan.post(
                owner, "/checklists",
                HubApi.ChecklistWrite.newBuilder()
                    .setContext(context())
                    .setId(listId)
                    .setTitle("Groceries")
                    .setKind("shopping")
                    .setDue("2026-12-10")
                    .setAssignee(ownerFp)
                    .build(),
            ).first,
        )

        val page = page(owner, "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC")
        val task = page.occurrencesList.firstOrNull { it.localId == listId }
        assertNotNull("assigned task missing from the page", task)
        assertEquals("task", task!!.localKind)
        assertEquals("Alice", task.taskAssigneeName)

        // And the list view agrees, so the picker can show the current owner.
        val lists = HubApi.ChecklistListResponse.parseFrom(lan.get(owner, "/checklists").second)
        assertEquals(ownerFp, lists.listsList.first { it.id == listId }.assignee)

        // Unassigning clears it on both surfaces.
        assertEquals(
            200,
            lan.post(
                owner, "/checklists",
                HubApi.ChecklistWrite.newBuilder()
                    .setContext(context())
                    .setId(listId)
                    .setAssignee("")
                    .build(),
            ).first,
        )
        val after = page(owner, "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC")
            .occurrencesList.first { it.localId == listId }
        assertEquals("", after.taskAssigneeName)
    }

    @Test
    fun localEventsUpsertUpdateDeleteAndExpandIntoAPage() {
        val owner = DeviceIdentity.generate()
        pairDevice(payloadFactory()(), owner)

        val suffix = System.currentTimeMillis().toString().takeLast(8)
        val id = "e-page-$suffix"
        fun event(title: String) = HubApi.LocalEventInput.newBuilder()
            .setId(id)
            .setTitle(title)
            .setKind("event")
            .setDate(day(2026, 12, 10))
            .setAllDay(true)
            .setCalendarId("family")
            .build()

        // Add: reaches the wall's in-memory snapshot before the disk write is
        // observable anywhere else, which is what makes the grid update in the
        // next frame.
        val add = HubApi.EventWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId("op-page-add-$suffix"))
            .setAdd(event("Page add"))
            .build()
        val started = System.nanoTime()
        val (addCode, addBytes) = lan.post(owner, "/events", add)
        val commitMs = (System.nanoTime() - started) / 1_000_000
        println("event commit over LAN: ${commitMs}ms")
        assertEquals(200, addCode)
        assertTrue("event commit took ${commitMs}ms", commitMs < 500)
        val revAfterAdd = HubApi.AckResponse.parseFrom(addBytes).revision
        assertTrue(
            "wall memory did not see the event immediately",
            settings.localEventsSnapshot().any { it.id == id },
        )

        // Update uses the same id and must not create a second row.
        val update = HubApi.EventWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId("op-page-update-$suffix"))
            .setAdd(event("Page update"))
            .build()
        val (updateCode, updateBytes) = lan.post(owner, "/events", update)
        assertEquals(200, updateCode)
        assertTrue(HubApi.AckResponse.parseFrom(updateBytes).revision > revAfterAdd)
        val stored = HubApi.EventListResponse.parseFrom(
            lan.get(owner, "/events").second
        ).eventsList.filter { it.id == id }
        assertEquals(1, stored.size)
        assertEquals("Page update", stored.first().title)

        // The range page returns the expanded row with provenance.
        val page = page(owner, "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC")
        assertEquals(com.monthbird.app.ics.OccurrenceExpander.VERSION, page.algo)
        val occurrences = page.occurrencesList.filter { it.localId == id }
        assertEquals(1, occurrences.size)
        assertEquals(10, occurrences.first().day.day)
        assertEquals(2026, occurrences.first().day.year)
        assertEquals("Page update", occurrences.first().title)

        // Delete removes it from both the store and the page.
        val remove = HubApi.EventWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId("op-page-remove-$suffix"))
            .setRemove(id)
            .build()
        assertEquals(200, lan.post(owner, "/events", remove).first)
        val afterDelete = page(owner, "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC")
        assertTrue(afterDelete.occurrencesList.none { it.localId == id })
    }

    @Test
    fun sealedRequestAndResponse() {
        val wall = runBlocking { settings.identity() }
        val wallPublic = wall.publicIdentity()
        val phone = DeviceIdentity.generate()
        pairDevice(payloadFactory()(), phone)
        val fp = phone.publicIdentity().fingerprint()

        // No colour here: this test is about transport sealing, and colours
        // are unique per member (earlier tests leave members behind).
        val plain = HubApi.ProfileWrite.newBuilder()
            .setContext(HubApi.WriteContext.newBuilder().setOpId("op-sealed"))
            .setDisplayName("Sealed")
            .build()
            .toByteArray()
        val requestCtx = SealedEnvelope.requestContext("POST", "/profile", fp)
        val wire = SealedEnvelope.wrap(
            phone.seal(wallPublic, plain, requestCtx),
        ).toByteArray(Charsets.UTF_8)
        val signed = RequestAuth.sign(phone, "POST", "/profile", wire)
        val builder = Request.Builder().url("$baseUrl/profile")
            .post(wire.toRequestBody("application/json".toMediaType()))
            .addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
                .addHeader("X-MB-SIG", signed.signature)
                .addHeader(SealedEnvelope.HEADER, "1")
                // The sealed payload is a protobuf message; without this the
                // hub would answer in JSON and the open() below would fail
                // with the confusing "ended unexpectedly" parse error.
                .addHeader("Accept", LanTestClient.PROTO)

        // Local crypto sanity: the wall identity must open what the phone seals.
        val sanityCipher = phone.seal(wallPublic, plain, requestCtx)
        assertNotNull(wall.open(sanityCipher, requestCtx))

        client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            assertEquals("sealed POST failed: $raw", 200, resp.code)
            assertEquals("1", resp.header(SealedEnvelope.HEADER))
            assertTrue("response must not expose plaintext", !raw.contains("Sealed"))
            val cipher = SealedEnvelope.ciphertext(raw)
            assertNotNull(cipher)
            val opened = phone.open(
                cipher!!,
                SealedEnvelope.responseContext("POST", "/profile", fp),
            ) ?: error("response did not open")
            assertEquals("Sealed", HubApi.ProfileResponse.parseFrom(opened).profile.displayName)
        }
    }

    @Test
    fun pairThenSignedRequestWorksAndReplayIsRejected() {
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = runBlocking { settings.identity() }.publicIdentity()
        val secret = runBlocking { settings.rotatePairingSecret() }
        val payload = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )

        val phone = DeviceIdentity.generate()
        val request = Pairing.request(payload, phone, "test phone")
        val pairBody = HubApi.PairRequest.newBuilder()
            .setUnitId(request.unitId)
            .setName(request.name)
            .setSignKey(request.phoneSignKey)
            .setSealKey(request.phoneSealKey)
            .setTimestamp(request.timestamp)
            .setProof(request.proof)
            .build()
        val (pairCode, pairBytes) = lan.post(phone, "/pair", pairBody)
        assertEquals(200, pairCode)
        assertTrue(HubApi.PairResponse.parseFrom(pairBytes).ok)
        assertTrue(
            runBlocking { settings.pairedControllers() }
                .any { it.fingerprint == phone.publicIdentity().fingerprint() }
        )

        // Once paired, an unsigned request is refused.
        val unsigned = client.newCall(Request.Builder().url("$baseUrl/status").get().build())
            .execute().use { it.code }
        assertEquals(401, unsigned)

        // Signed request succeeds and the wall signs its response.
        val signed = RequestAuth.sign(phone, "GET", "/status", ByteArray(0))
        val headers = mapOf(
            "X-MB-FP" to signed.fingerprint,
            "X-MB-TS" to signed.timestamp.toString(),
            "X-MB-NONCE" to signed.nonce,
            "X-MB-SIG" to signed.signature,
        )
        val (status, body) = getWithHeaders("/status", headers)
        assertEquals(200, status)
        assertEquals(unitId, HubApi.StatusSnapshot.parseFrom(body).unitId)
        assertTrue(verifyWallSignature(wallPublic, signed, body))

        // Same nonce again: replay refused.
        assertEquals(401, getWithHeaders("/status", headers).first)
    }

    // ---- helpers -----------------------------------------------------------

    /** A fresh pairing payload for a new phone; each call rotates the secret. */
    private fun payloadFactory(): () -> PairingPayload {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        return {
            PairingPayload(
                unitId = unitId,
                host = "127.0.0.1",
                port = port,
                wallSignKey = wallPublic.signKey,
                wallSealKey = wallPublic.sealKey,
                secret = runBlocking { settings.rotatePairingSecret() },
            )
        }
    }

    private fun context(): HubApi.WriteContext =
        HubApi.WriteContext.newBuilder()
            .setOpId(java.util.UUID.randomUUID().toString())
            .build()

    private fun day(year: Int, month: Int, day: Int): dcc.v0.DeviceCalendarCore.CalendarDate =
        dcc.v0.DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(year)
            .setMonth(month)
            .setDay(day)
            .build()

    private fun brightness(value: Int): HubApi.SettingsWrite =
        HubApi.SettingsWrite.newBuilder()
            .setContext(context())
            .setDesired(HubApi.DesiredSettings.newBuilder().setBrightness(value))
            .build()

    private fun profile(name: String, avatar: String, familyRole: String, color: Int): HubApi.ProfileWrite =
        HubApi.ProfileWrite.newBuilder()
            .setContext(context())
            .setDisplayName(name)
            .setAvatar(avatar)
            .setFamilyRole(familyRole)
            .setColorIndex(color)
            .build()

    private fun rename(name: String): HubApi.DeviceRenameRequest =
        HubApi.DeviceRenameRequest.newBuilder().setContext(context()).setName(name).build()

    private fun bindRequest(name: String, kind: HubApi.CalendarKind): HubApi.CalendarBindRequest.Builder =
        HubApi.CalendarBindRequest.newBuilder()
            .setContext(context())
            .setName(name)
            .setKind(kind)

    private fun grant(calendarId: String, grantee: String): HubApi.CalendarGrantRequest =
        HubApi.CalendarGrantRequest.newBuilder()
            .setContext(context())
            .setId(calendarId)
            .setGranteeFp(grantee)
            .setAccess(HubApi.CalendarAccess.CALENDAR_ACCESS_EDIT)
            .build()

    private fun statusOf(phone: DeviceIdentity): HubApi.StatusSnapshot =
        HubApi.StatusSnapshot.parseFrom(lan.get(phone, "/status").second)

    private fun page(phone: DeviceIdentity, path: String): HubApi.OccurrencePage {
        val (code, bytes) = lan.get(phone, path)
        assertEquals(200, code)
        return HubApi.OccurrencePage.parseFrom(bytes)
    }

    private fun calendarById(phone: DeviceIdentity, id: String): HubApi.CalendarNode? =
        HubApi.CalendarListResponse.parseFrom(lan.get(phone, "/calendars").second)
            .calendarsList.firstOrNull { it.id == id }

    private fun pairDevice(payload: PairingPayload, phone: DeviceIdentity) {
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

    private fun verifyWallSignature(
        wall: PublicIdentity,
        request: SignedRequest,
        body: ByteArray,
    ): Boolean {
        // Headers were read from the last response in getWithHeaders; the
        // payload mirrors HubRequestHandler.signature.
        val last = lastResponseHeaders ?: return false
        val ts = last["X-MB-WALL-TS"]?.toLongOrNull() ?: return false
        val sig = last["X-MB-WALL-SIG"] ?: return false
        val digest = RequestAuth.bodyHash(body)
        val payload = "$ts\n${request.nonce}\n$digest".toByteArray(Charsets.UTF_8)
        val bytes = runCatching { Base64.getUrlDecoder().decode(sig) }.getOrNull() ?: return false
        return DeviceIdentity.verifyWith(wall, payload, bytes)
    }

    private var lastResponseHeaders: Map<String, String>? = null

    private fun getWithHeaders(path: String, headers: Map<String, String>): Pair<Int, ByteArray> {
        val builder = Request.Builder().url("$baseUrl$path").get()
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        // Always ask for the schema's encoding, never a wildcard: the hub only
        // answers protobuf to a caller that says it can read it.
        builder.addHeader("Accept", LanTestClient.PROTO)
        return client.newCall(builder.build()).execute().use { resp ->
            lastResponseHeaders = resp.headers.names().associateWith { name ->
                resp.headers[name].orEmpty()
            }
            resp.code to (resp.body?.bytes() ?: ByteArray(0))
        }
    }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }
}
