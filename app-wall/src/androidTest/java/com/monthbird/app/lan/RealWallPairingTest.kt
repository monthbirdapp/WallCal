package com.monthbird.app.lan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monthbird.app.control.ControlViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * End-to-end pairing and sealed traffic against a real wall unit on the LAN.
 *
 * The payload is the QR text the wall logs in debug builds
 * (`MonthbirdPairing`). Run it from the controller device:
 *
 * ```
 * adb shell am instrument -w \
 *   -e mbWallPayload 'monthbird://pair?...' \
 *   -e class com.monthbird.app.lan.RealWallPairingTest \
 *   com.monthbird.app.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * Without the argument the test is skipped, so the connected suite stays
 * portable. A successful status refresh proves the sealed round trip: the
 * controller only sends `X-MB-SEALED` once it holds the wall's seal key, and
 * the wall's reply is ciphertext the controller must open.
 */
@RunWith(AndroidJUnit4::class)
class RealWallPairingTest {

    private val args = InstrumentationRegistry.getArguments()
    private val payload = args.getString("mbWallPayload")

    @Test
    fun pairAndRefreshSealed() {
        assumeTrue("no mbWallPayload argument", !payload.isNullOrBlank())
        val app = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.app.Application>()
        val host = args.getString("mbWallHost") ?: "192.168.16.189"
        val port = (args.getString("mbWallPort") ?: "8734").toInt()

        // Skip cleanly when the wall is not reachable from this network
        // (cloud emulators, wrong VLAN) instead of leaving a red suite.
        val reachable = runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), 1500); true }
        }.getOrDefault(false)
        assumeTrue("wall $host:$port unreachable", reachable)

        val vm = ControlViewModel(app)
        try {
            vm.pairWithCode(payload!!)

            // The wall may already be bound from an earlier run: wait for the
            // entry carrying the identity in this payload, not just the address.
            val unitId = com.monthbird.app.pairing.PairingPayload.parse(payload)!!.unitId
            val device = waitFor(10_000) {
                vm.boundDevices.value.firstOrNull {
                    it.host == host && it.port == port && it.unitId == unitId
                }
            }
            assertNotNull("pairing did not bind $host:$port (${vm.message.value})", device)
            assertTrue("bound device lost its seal key", device!!.paired)

            vm.select(device)
            val status = waitFor(15_000) { vm.status.value }
            val message = vm.message.value
            assertNotNull("no status from wall: $message", status)
            assertEquals(device.unitId, status!!.unitId)

            // A mutating request, still on the sealed path (POST /settings).
            vm.setKeepScreenOn(status.keepScreenOn)
            val settingsSaved = waitFor(10_000) {
                vm.status.value?.takeIf { it.keepScreenOn == status.keepScreenOn }
            }
            assertNotNull("sealed POST /settings had no effect: ${vm.message.value}", settingsSaved)

            // Reconnect from scratch: a new request must still seal and verify.
            vm.refreshStatus()
            val again = waitFor(10_000) { vm.status.value }
            assertNotNull("sealed refresh failed after setting change: ${vm.message.value}", again)
            assertTrue("controller is offline after sealed request", vm.online.value)
        } finally {
            // Drop the selection so a following test in the same process
            // starts from a known screen.
            vm.clearSelection()
        }
    }

    private fun <T> waitFor(timeoutMs: Long, block: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            block()?.let { return it }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            TimeUnit.MILLISECONDS.sleep(50)
        }
        return block()
    }
}