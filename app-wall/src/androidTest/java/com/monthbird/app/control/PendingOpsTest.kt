package com.monthbird.app.control

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dcc.v0.HubApi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Serialization and per-wall isolation of the offline write queue. */
@RunWith(AndroidJUnit4::class)
class PendingOpsTest {

    private val ops = PendingOps(ApplicationProvider.getApplicationContext())

    /** The queued body is the request message itself, replayed verbatim. */
    private fun body(id: String): ByteArray = HubApi.EventWrite.newBuilder()
        .setContext(HubApi.WriteContext.newBuilder().setOpId(id))
        .setAdd(HubApi.LocalEventInput.newBuilder().setId("e-$id").setTitle(id))
        .build()
        .toByteArray()

    private fun op(id: String, host: String, path: String = "/events") = PendingOps.Op(
        id = id,
        host = host,
        port = 8734,
        path = path,
        body = body(id),
        createdAt = 1L,
    )

    @Before
    fun setUp() {
        ops.clear()
    }

    @After
    fun tearDown() {
        ops.clear()
    }

    @Test
    fun queueKeepsOrderAndSeparatesWalls() {
        ops.add(op("a", "10.0.0.1"))
        ops.add(op("b", "10.0.0.1"))
        ops.add(op("c", "10.0.0.2"))

        assertEquals(listOf("a", "b"), ops.forDevice("10.0.0.1", 8734).map { it.id })
        assertEquals(listOf("c"), ops.forDevice("10.0.0.2", 8734).map { it.id })
        assertArrayEquals(body("a"), ops.forDevice("10.0.0.1", 8734).first().body)
    }

    @Test
    fun bytesSurviveTheRoundTripThroughDisk() {
        // A protobuf body is binary; a queue that stored it as text would
        // corrupt it the first time a control byte landed in a field value.
        val original = op("a", "10.0.0.1")
        ops.add(original)
        val restored = ops.forDevice("10.0.0.1", 8734).first()
        assertArrayEquals(original.body, restored.body)
        assertEquals("a", HubApi.EventWrite.parseFrom(restored.body).context.opId)
    }

    @Test
    fun removeOneAndRemoveForWall() {
        ops.add(op("a", "10.0.0.1"))
        ops.add(op("b", "10.0.0.1"))
        ops.add(op("c", "10.0.0.2"))

        ops.remove("a")
        assertEquals(listOf("b"), ops.forDevice("10.0.0.1", 8734).map { it.id })

        ops.removeFor("10.0.0.1", 8734)
        assertTrue(ops.forDevice("10.0.0.1", 8734).isEmpty())
        assertEquals(listOf("c"), ops.forDevice("10.0.0.2", 8734).map { it.id })
    }

    @Test
    fun sameOpIdReplacesInsteadOfDuplicating() {
        ops.add(op("a", "10.0.0.1"))
        ops.add(op("a", "10.0.0.1"))
        assertEquals(1, ops.all().count { it.id == "a" })
    }
}
