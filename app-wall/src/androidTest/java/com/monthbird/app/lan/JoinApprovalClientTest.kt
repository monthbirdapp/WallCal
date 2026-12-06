package com.monthbird.app.lan

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.control.ControlViewModel
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.PairingPayload
import dcc.v0.HubApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The phone half of join-with-approval (SERVICE_MODEL 4.1), against a real
 * in-process server: with an admin present, [ControlViewModel.pairAndBind]
 * must wait at the door — surfacing the short code — and enter only when the
 * admin approves. The hub-side lifecycle has its own JVM test; this one
 * proves the client's join → poll → bind path.
 */
@RunWith(AndroidJUnit4::class)
class JoinApprovalClientTest {

    private val port = 18735
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsStore.get(context)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private lateinit var server: ControlServer
    private lateinit var admin: DeviceIdentity

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setDeviceName("")
            // An admin already holds the wall, so a knock must wait.
            admin = DeviceIdentity.generate()
            val pub = admin.publicIdentity()
            settings.addPairedController(
                PairedController(
                    fingerprint = pub.fingerprint(),
                    signKey = pub.signKey,
                    sealKey = pub.sealKey,
                    name = "admin-phone",
                    pairedAt = System.currentTimeMillis() / 1000,
                    role = ControllerRole.OWNER,
                )
            )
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
    fun joinWaitsThenEntersWhenApproved() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val secret = runBlocking { settings.pairingSecret() }
        val wallPublic = wall.publicIdentity()
        val joinerFp = runBlocking {
            val joiner = DeviceIdentity.generate()
            // The joiner's identity: pairAndBind uses the app's own store
            // identity, so the "joiner" here is this device's second persona.
            // Instead of a second identity, prove the flow with the store
            // identity itself; the admin-side approval in this test approves
            // whatever fingerprint knocked.
            joiner.publicIdentity() // unused, kept for clarity
            settings.identity().publicIdentity().fingerprint()
        }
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

        // The knock landed: a pending join exists and the phone says it waits.
        waitUntil(15_000) {
            runBlocking { settings.pendingJoins().isNotEmpty() }
        }
        val knock = runBlocking { settings.pendingJoins().single() }
        assertTrue(knock.fingerprint.isNotEmpty())
        // The knock exists before the client has parsed the reply, so wait
        // for the short code to surface rather than racing the response.
        waitUntil { vm.message.value.orEmpty().contains(knock.fingerprint.take(8)) }

        // The admin approves from the wall side.
        runBlocking {
            settings.addPairedController(
                PairedController(
                    fingerprint = knock.fingerprint,
                    signKey = knock.signKey,
                    sealKey = knock.sealKey,
                    name = knock.name,
                    pairedAt = System.currentTimeMillis() / 1000,
                    role = ControllerRole.EDITOR,
                )
            )
            settings.upsertPendingJoin(knock.copy(state = "approved", grantedRole = "EDITOR"))
        }

        waitUntil(15_000) { vm.online.value }
        assertTrue(vm.selected.value?.paired == true)
    }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(200)
        }
        org.junit.Assert.fail("condition not met within ${timeoutMs}ms")
    }
}
