package com.monthbird.app.hub

import com.monthbird.app.hub.host.HeadlessHub
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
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
 * Two real hubs: a parent that owns the calendar and a sub-hub that routes to it.
 *
 * This is the only test that can prove the model, because the thing being tested
 * is precisely that two processes agree. A unit test of the rules cannot show
 * that a write applied at one hub is visible at the other, nor that the sub-hub
 * failed to store it — which is the property the whole design exists for.
 *
 * The sub-hub is configured by writing the parent's address and its *pinned
 * identity* into the sub-hub's store, exactly as a person setting it up would.
 * Nothing here reaches inside either hub: both are ordinary HTTP servers.
 */
class HubToHubTest {

    private lateinit var parentDir: File
    private lateinit var childDir: File
    private lateinit var parent: HeadlessHub
    private lateinit var child: HeadlessHub

    @BeforeTest
    fun start() {
        parentDir = File(System.getProperty("java.io.tmpdir"), "parent-${UUID.randomUUID()}")
        childDir = File(System.getProperty("java.io.tmpdir"), "child-${UUID.randomUUID()}")
        parent = HeadlessHub(parentDir, 0).start()

        // The sub-hub must know the parent's public identity before it starts:
        // it verifies every reply against those keys, and learning them per
        // request would mean trusting whatever answered.
        val parentIdentity = runBlocking { parent.store.identity().publicIdentity() }
        val childStore = com.monthbird.app.hub.host.FileHubStore(childDir)
        runBlocking {
            childStore.setRelayParent(
                address = "127.0.0.1:${parent.boundPort}",
                signKey = parentIdentity.signKey,
                sealKey = parentIdentity.sealKey,
            )
        }
        child = HeadlessHub(childDir, 0).start()

        // The sub-hub is a *client* of the parent, so the parent must have
        // paired it exactly like a phone. This is a real setup step, not test
        // scaffolding: without it the parent has no key to verify the child's
        // signature, and every relayed request is a 401. It is also what limits
        // the damage — a child is one more trusted device, with a role, not an
        // implicit administrator.
        val childIdentity = runBlocking { child.store.identity() }
        runBlocking {
            parent.store.addPairedController(
                PairedController(
                    fingerprint = childIdentity.publicIdentity().fingerprint(),
                    signKey = childIdentity.publicIdentity().signKey,
                    sealKey = childIdentity.publicIdentity().sealKey,
                    name = "sub-hub",
                    pairedAt = System.currentTimeMillis() / 1000,
                    role = ControllerRole.OWNER,
                )
            )
        }
    }

    @AfterTest
    fun stop() {
        runCatching { child.stop() }
        runCatching { parent.stop() }
        parentDir.deleteRecursively()
        childDir.deleteRecursively()
    }

    @Test
    fun aWriteThroughTheChildIsAppliedAtTheParent() {
        // The child's own store must not hold the event afterwards. Both facts
        // matter: applied upstream (one truth) and absent locally (no second
        // copy).
        val created = addEventAtChild("Dentist")
        assertTrue(created, "the child should have forwarded the write")

        val atParent = runBlocking { parent.store.localEventsSnapshot() }
        assertTrue(atParent.any { it.title == "Dentist" }, "the parent must own the event")

        val atChild = runBlocking { child.store.localEventsSnapshot() }
        assertTrue(atChild.none { it.title == "Dentist" }, "the child must not store a second copy")
    }

    @Test
    fun aReadThroughTheChildIsServedAndCached() {
        // Seed the parent directly, then read through the child twice.
        assertTrue(addEventAtChild("Soccer"))
        val first = eventsAtChild()
        val second = eventsAtChild()
        assertTrue(first.any { it.title == "Soccer" })
        // The same answer twice means the cache served the second read; this
        // does not assert *that* it was cached (that is RelayPolicy's job), only
        // that caching never changes the answer.
        assertEquals(first.map { it.title }, second.map { it.title })
    }

    @Test
    fun aWriteIsRefusedRatherThanQueuedWhenTheParentIsGone() {
        parent.stop()
        // Give the child one failed attempt so its liveness flag reflects the
        // parent being gone rather than a stale success.
        eventsAtChild()

        val refused = addEventAtChild("ShouldNotExist")
        assertTrue(!refused, "a write with no parent must be refused")

        // Nothing was stored anywhere, and nothing was queued for later: the
        // child's store is empty of it after a restart of the parent would also
        // not carry it, because a queue does not exist.
        val atChild = runBlocking { child.store.localEventsSnapshot() }
        assertTrue(atChild.none { it.title == "ShouldNotExist" })
    }

    // ---- helpers -----------------------------------------------------------

    /** Posts an event *through the child*; true when it was accepted. */
    private fun addEventAtChild(title: String): Boolean {
        val write = HubApi.EventWrite.newBuilder()
            .setAdd(
                HubApi.LocalEventInput.newBuilder()
                    .setTitle(title)
                    .setKind("event")
                    .setDate(com.monthbird.app.hub.lan.WireMap.date(java.time.LocalDate.of(2026, 12, 9)))
                    .setAllDay(true)
            )
            .build()
        val conn = connection("/events", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        conn.outputStream.use { it.write(write.toByteArray()) }
        val code = conn.responseCode
        // Drain: a POST whose reply is not read keeps the connection in a state
        // the next request on it would misparse.
        (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes()
        return code in 200..299
    }

    private fun eventsAtChild(): List<HubApi.LocalEvent> {
        val conn = connection("/events", "GET")
        // Parsed as protobuf, so it must ask for protobuf: a blank Accept means
        // JSON here, exactly as it does on a hub that owns its calendar.
        conn.setRequestProperty("Accept", "application/x-protobuf")
        val code = conn.responseCode
        val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes()
            ?: ByteArray(0)
        if (code !in 200..299) return emptyList()
        return runCatching { HubApi.EventListResponse.parseFrom(bytes).eventsList }
            .getOrDefault(emptyList())
    }

    /**
     * A short-lived connection, unauthenticated.
     *
     * Short-lived because the child and parent both keep state per connection
     * and a reused one would let a previous request's caller leak into the next
     * — the exact bug the per-thread request state exists to prevent.
     */
    private fun connection(path: String, method: String): HttpURLConnection {
        val url = URI("http://127.0.0.1:${child.boundPort}$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("Connection", "close")
        }
    }
}
