package com.monthbird.app.hub

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.hub.host.HeadlessHub
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.RequestAuth
import dcc.v0.HubApi
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The knock-approve-enter lifecycle (SERVICE_MODEL 4.1), over real HTTP.
 *
 * A join with approval is only proven when three parties agree: the joiner's
 * proof, the admin's decision, and the poll that reads the result. Unit tests
 * of the store cannot show the routes answer each other; this drives a real
 * hub exactly the way the phone and the wall's dialog do.
 */
class JoinApprovalTest {

    private lateinit var dir: File
    private lateinit var hub: HeadlessHub
    private lateinit var owner: DeviceIdentity
    private lateinit var joiner: DeviceIdentity

    @BeforeTest
    fun start() {
        dir = File(System.getProperty("java.io.tmpdir"), "join-${UUID.randomUUID()}")
        hub = HeadlessHub(dir, 0).start()
        // One device already paired: the hub has an admin, so joins wait for
        // approval instead of the first-device-owns bootstrap rule.
        owner = DeviceIdentity.generate()
        joiner = DeviceIdentity.generate()
        val pub = owner.publicIdentity()
        runBlocking {
            hub.store.addPairedController(
                PairedController(
                    fingerprint = pub.fingerprint(),
                    signKey = pub.signKey,
                    sealKey = pub.sealKey,
                    name = "owner-phone",
                    pairedAt = System.currentTimeMillis() / 1000,
                    role = ControllerRole.OWNER,
                )
            )
        }
    }

    @AfterTest
    fun stop() {
        runCatching { hub.stop() }
        dir.deleteRecursively()
    }

    private fun post(path: String, body: ByteArray, signer: DeviceIdentity? = null): Pair<Int, ByteArray> {
        val url = URI("http://127.0.0.1:${hub.boundPort}$path").toURL()
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        // The default answer is JSON (LanResponse: old controllers keep
        // working); asking for protobuf is what makes the parse below valid.
        conn.setRequestProperty("Accept", "application/x-protobuf")
        if (signer != null) {
            val signed = RequestAuth.sign(signer, "POST", path, body)
            conn.setRequestProperty("x-mb-fp", signed.fingerprint)
            conn.setRequestProperty("x-mb-ts", signed.timestamp.toString())
            conn.setRequestProperty("x-mb-nonce", signed.nonce)
            conn.setRequestProperty("x-mb-sig", signed.signature)
        }
        conn.outputStream.write(body)
        val code = conn.responseCode
        val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes() ?: ByteArray(0)
        conn.disconnect()
        return code to bytes
    }

    /** A fresh knock from [identity]: proof over the hub's current QR secret. */
    private suspend fun knock(identity: DeviceIdentity, name: String): HubApi.JoinResponse {
        val secret = hub.store.pairingSecret()
        val wall = hub.store.identity().publicIdentity()
        val payload = PairingPayload(
            hub.store.unitId(), "", hub.boundPort, wall.signKey, wall.sealKey, secret,
        )
        val request = Pairing.request(payload, identity, name)
        val body = HubApi.JoinRequest.newBuilder()
            .setUnitId(request.unitId)
            .setName(request.name)
            .setSignKey(request.phoneSignKey)
            .setSealKey(request.phoneSealKey)
            .setTimestamp(request.timestamp)
            .setProof(request.proof)
            .build()
            .toByteArray()
        val (code, resp) = post("/join", body)
        assertEquals(200, code, "join must answer the door")
        return HubApi.JoinResponse.parseFrom(resp)
    }

    private fun status(pendingId: String): HubApi.JoinStatusResponse {
        val (_, resp) = post(
            "/join/status",
            HubApi.JoinStatusRequest.newBuilder().setPendingId(pendingId).build().toByteArray(),
        )
        return HubApi.JoinStatusResponse.parseFrom(resp)
    }

    private fun adminPost(path: String, body: ByteArray): Pair<Int, ByteArray> =
        post(path, body, signer = owner)

    @Test
    fun knockWaitsForApprovalThenEnters() = runBlocking {
        // --- knock: proved the code, but waits -----------------------------
        val first = knock(joiner, "living-room-phone")
        assertEquals(true, first.ok)
        assertTrue(first.pendingId.isNotEmpty(), "a hub with an admin must not admit silently")
        assertEquals(joiner.publicIdentity().fingerprint().take(8), first.shortFp)
        assertEquals("pending", status(first.pendingId).state)

        // --- the admin sees the same short code ----------------------------
        val (listCode, listBytes) = adminPost("/joins/pending", ByteArray(0))
        val (_, approveBytes0) = adminPost(
            "/joins/approve",
            HubApi.ApproveRequest.newBuilder()
                .setPendingId(first.pendingId)
                .setApprove(true)
                .setRemember(true)
                .setRole(HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR)
                .build().toByteArray(),
        )
        assertTrue(HubApi.ApproveResponse.parseFrom(approveBytes0).ok, "approve must succeed")
        val list = HubApi.PendingListResponse.parseFrom(listBytes)
        assertEquals(1, list.itemsCount)
        assertEquals(first.pendingId, list.itemsList[0].pendingId)
        assertEquals(first.shortFp, list.itemsList[0].shortFp)

        // --- approve + remember --------------------------------------------
        val (_, approveBytes) = adminPost(
            "/joins/approve",
            HubApi.ApproveRequest.newBuilder()
                .setPendingId(first.pendingId)
                .setApprove(true)
                .setRemember(true)
                .setRole(HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR)
                .build().toByteArray(),
        )
        assertTrue(HubApi.ApproveResponse.parseFrom(approveBytes).ok)

        // --- the poll now admits -------------------------------------------
        val done = status(first.pendingId)
        assertEquals("approved", done.state)
        assertEquals(HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR, done.role)
        assertEquals(hub.store.unitId(), done.unitId)
    }

    @Test
    fun rememberedFingerprintIsAutoAdmittedAndRevocationReasks() = runBlocking {
        // Approve one knock with remember = true.
        val first = knock(joiner, "phone-a")
        adminPost(
            "/joins/approve",
            HubApi.ApproveRequest.newBuilder()
                .setPendingId(first.pendingId)
                .setApprove(true)
                .setRemember(true)
                .setRole(HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR)
                .build().toByteArray(),
        )
        assertTrue(status(first.pendingId).state == "approved")

        // Same keys knock again: straight in, no pending record.
        val second = knock(joiner, "phone-a")
        assertTrue(second.pendingId.isEmpty(), "remembered device passes without asking")
        assertEquals(HubApi.ControllerRole.CONTROLLER_ROLE_EDITOR, second.role)

        // Revoke the pass: the next knock waits again (fail-closed).
        val (_, revokeBytes) = adminPost(
            "/joins/auto/remove",
            HubApi.AutoApproveRequest.newBuilder()
                .setFingerprint(joiner.publicIdentity().fingerprint())
                .build().toByteArray(),
        )
        assertTrue(HubApi.ApproveResponse.parseFrom(revokeBytes).ok)
        // Still paired: the membership stands (SERVICE_MODEL 3.5 revokes the
        // future pass, not the existing entry). Removal is a separate act.
        val stillIn = knock(joiner, "phone-a")
        assertTrue(stillIn.pendingId.isEmpty(), "a paired device keeps its membership")
        // After the device is removed, the revoked pass means: asked again.
        runBlocking {
            hub.store.removePairedController(joiner.publicIdentity().fingerprint())
        }
        val third = knock(joiner, "phone-a")
        assertTrue(third.pendingId.isNotEmpty(), "removed + revoked: the device is asked again")
    }

    @Test
    fun declineKeepsTheDoorShut() = runBlocking {
        val knock1 = knock(joiner, "phone-b")
        adminPost(
            "/joins/approve",
            HubApi.ApproveRequest.newBuilder()
                .setPendingId(knock1.pendingId)
                .setApprove(false)
                .build().toByteArray(),
        )
        assertEquals("rejected", status(knock1.pendingId).state)
        assertEquals(0, hub.store.pairedControllers()
            .count { it.fingerprint == joiner.publicIdentity().fingerprint() })
    }
}
