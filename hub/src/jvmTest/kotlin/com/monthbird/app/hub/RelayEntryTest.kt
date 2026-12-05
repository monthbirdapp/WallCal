package com.monthbird.app.hub

import com.monthbird.app.hub.host.HeadlessHub
import com.monthbird.app.pairing.PairingPayload
import dcc.v0.HubApi
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pointing a running hub at a parent, through the endpoint a person's screen
 * actually calls.
 *
 * The earlier [HubToHubTest] writes the three stored values directly, which
 * proves the *relay* works but not that a hub can be made into a relay by
 * someone standing in front of it. This test starts the child with no parent at
 * all and configures it the way the settings page does: hand it the parent's
 * pairing code over `POST /relay`, then use the child as a wall would.
 *
 * The failure modes are the point of the assertions:
 *
 *  - a code that does not parse changes nothing (a typo must not half-configure
 *    a box that then refuses every write for a reason nobody can explain);
 *  - a real code turns the *running* process into a relay, no restart;
 *  - the reply distinguishes "configured" from "working", because a tunnel URL
 *    that pairs and cannot connect is the failure most likely to happen in the
 *    field and the one a person most needs named.
 */
class RelayEntryTest {

    private lateinit var parentDir: File
    private lateinit var childDir: File
    private lateinit var parent: HeadlessHub
    private lateinit var child: HeadlessHub

    @BeforeTest
    fun start() {
        parentDir = File(System.getProperty("java.io.tmpdir"), "relay-parent-${UUID.randomUUID()}")
        childDir = File(System.getProperty("java.io.tmpdir"), "relay-child-${UUID.randomUUID()}")
        parent = HeadlessHub(parentDir, 0).start()
        // No parent configured: this is an ordinary hub that owns its calendar.
        child = HeadlessHub(childDir, 0).start()
    }

    @AfterTest
    fun stop() {
        runCatching { child.stop() }
        runCatching { parent.stop() }
        parentDir.deleteRecursively()
        childDir.deleteRecursively()
    }

    @Test
    fun aFreshHubIsNotARelayUntilItIsGivenACode() {
        val status = relayStatus()
        assertTrue(!status.configured, "a new hub owns its calendar")
        assertTrue(!status.reachable)
        assertEquals("", status.parentAddress)
    }

    @Test
    fun aGarbageCodeIsRefusedAndChangesNothing() {
        val code = pairToParent("this is not a pairing code")
        assertEquals(400, code.first)
        assertTrue(!relayStatus().configured, "a refused code must leave the hub as it was")
    }

    @Test
    fun aRealCodeTurnsTheRunningHubIntoARelay() {
        val code = pairToParent(parentCode())
        assertEquals(200, code.first, "pairing should succeed: ${code.second}")


        val status = relayStatus()
        assertTrue(status.configured, "the running hub must be routing now")
        assertTrue(status.reachable, "and it must have reached the parent")

        // The proof that it is a relay, not a copy: a write through the child
        // lands at the parent and is absent at the child.
        assertTrue(addEventAtChild("Swim"))
        val atParent = runBlocking { parent.store.localEventsSnapshot() }
        val atChild = runBlocking { child.store.localEventsSnapshot() }
        assertTrue(atParent.any { it.title == "Swim" }, "the parent owns the event")
        assertTrue(atChild.none { it.title == "Swim" }, "the child stored no second copy")
    }

    @Test
    fun clearingTheParentReturnsTheHubToOwningItsCalendar() {
        assertEquals(200, pairToParent(parentCode()).first)
        assertTrue(relayStatus().configured)

        val cleared: Int = post(
            "/relay/clear",
            HubApi.RelayClearRequest.getDefaultInstance().toByteArray(),
        ).first
        assertEquals(200, cleared)

        val status = relayStatus()
        assertTrue(!status.configured, "cleared means self-owning again")
        // And a write is applied here now, not forwarded.
        assertTrue(addEventAtChild("LocalOnly"))
        val atChild = runBlocking { child.store.localEventsSnapshot() }
        assertTrue(atChild.any { it.title == "LocalOnly" })
    }

    // ---- helpers -----------------------------------------------------------

    /** The parent's current pairing code, exactly as its screen would show it. */
    private fun parentCode(): String = runBlocking {
        val secret = parent.store.pairingSecret()
        val identity = parent.store.identity().publicIdentity()
        PairingPayload(
            unitId = parent.store.unitId(),
            host = "127.0.0.1",
            port = parent.boundPort,
            wallSignKey = identity.signKey,
            wallSealKey = identity.sealKey,
            secret = secret,
        ).encode()
    }

    /** Posts a code to the child's `/relay`; returns status and body text. */
    private fun pairToParent(code: String): Pair<Int, String> = post(
        "/relay",
        HubApi.RelayPairRequest.newBuilder().setPayload(code).build().toByteArray(),
    )

    private fun relayStatus(): HubApi.RelayStatus {
        val conn = connection(child.boundPort, "/relay", "GET")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        val status = conn.responseCode
        val bytes = (if (status < 400) conn.inputStream else conn.errorStream)
            ?.readBytes() ?: ByteArray(0)
        check(status in 200..299) { "GET /relay failed with $status" }
        return HubApi.RelayStatus.parseFrom(bytes)
    }

    private fun post(path: String, body: ByteArray): Pair<Int, String> {
        val conn = connection(child.boundPort, path, "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        conn.outputStream.use { it.write(body) }
        val status = conn.responseCode
        val bytes = (if (status < 400) conn.inputStream else conn.errorStream)
            ?.readBytes() ?: ByteArray(0)
        return status to String(bytes, Charsets.UTF_8)
    }

    private fun addEventAtChild(title: String): Boolean {
        val write = HubApi.EventWrite.newBuilder()
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setTitle(title)
                    .setKind("event")
                    .setDate(com.monthbird.app.hub.lan.WireMap.date(java.time.LocalDate.of(2026, 12, 10)))
                    .setAllDay(true)
            )
            .build()
        val conn = connection(child.boundPort, "/events", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.outputStream.use { it.write(write.toByteArray()) }
        val code = conn.responseCode
        (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes()
        return code in 200..299
    }

    private fun connection(port: Int, path: String, method: String): HttpURLConnection {
        val url = URI("http://127.0.0.1:$port$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 10_000
            setRequestProperty("Connection", "close")
        }
    }
}
