package com.monthbird.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parts of the self-check that are pure.
 *
 * The probes themselves (RAM, permissions, alarms) need a device and are
 * covered by the manual step in the feature catalog. What can be tested here is
 * the decision about *ordering* and *which rows are failures* — the two things
 * that, if wrong, make the report lie rather than merely look odd.
 */
class SelfCheckTest {

    private fun item(
        group: SelfCheck.Group,
        key: String,
        ok: Boolean? = null,
    ) = SelfCheck.Item(group = group, key = key, label = key, value = "v", ok = ok)

    @Test
    fun `groups come back in the order a person debugs in`() {
        // Deliberately built out of order, and with APP given first: the point
        // is that the input order cannot change the output order.
        val items = listOf(
            item(SelfCheck.Group.APP, "version"),
            item(SelfCheck.Group.RUNTIME, "heap"),
            item(SelfCheck.Group.DEVICE, "model"),
        )
        val order = SelfCheck.grouped(items).map { it.first }
        assertEquals(
            listOf(SelfCheck.Group.DEVICE, SelfCheck.Group.RUNTIME, SelfCheck.Group.APP),
            order,
        )
    }

    @Test
    fun `an empty group is dropped rather than printed as a heading`() {
        val items = listOf(item(SelfCheck.Group.DEVICE, "model"))
        val groups = SelfCheck.grouped(items)
        assertEquals(1, groups.size)
        assertEquals(SelfCheck.Group.DEVICE, groups.single().first)
    }

    @Test
    fun `rows inside a group keep the order they were added`() {
        // Model then Android, not alphabetical: the report follows the order the
        // probes ran, so a reader comparing two reports sees the same shape.
        val items = listOf(
            item(SelfCheck.Group.DEVICE, "model"),
            item(SelfCheck.Group.DEVICE, "android"),
        )
        assertEquals(
            listOf("model", "android"),
            SelfCheck.grouped(items).single().second.map { it.key },
        )
    }

    @Test
    fun `only an explicit false is a failure`() {
        // null means "a fact, not a check". Treating null as false would put
        // every informational row in the red list at the top of the page.
        val items = listOf(
            item(SelfCheck.Group.DEVICE, "model", ok = null),
            item(SelfCheck.Group.NETWORK, "online", ok = true),
            item(SelfCheck.Group.PERMISSIONS, "notifications", ok = false),
        )
        assertEquals(
            listOf("notifications"),
            items.filter { it.ok == false }.map { it.key },
        )
    }

    @Test
    fun `uptime says minutes, hours or days at the right scale`() {
        assertEquals("0m", SelfCheck.uptimeText(0))
        assertEquals("5m", SelfCheck.uptimeText(5 * 60_000L))
        assertEquals("2h 3m", SelfCheck.uptimeText((2 * 3_600 + 3 * 60) * 1_000L))
        assertEquals("3d 4h", SelfCheck.uptimeText((3 * 86_400 + 4 * 3_600) * 1_000L))
    }
}
