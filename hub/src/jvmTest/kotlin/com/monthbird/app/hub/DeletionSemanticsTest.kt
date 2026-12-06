package com.monthbird.app.hub

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.hub.host.HeadlessHub
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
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
 * Deletion has four meanings and only two are reachable without an account
 * service (SERVICE_MODEL 4.2): a device leaves by itself, an admin removes a
 * device, an admin deletes a user and everything that acted for it. The
 * fourth (unbind-from-account) belongs to the account service, batch 6.
 *
 * Over real HTTP, signed like the controllers sign.
 */
class DeletionSemanticsTest {

    private lateinit var dir: File
    private lateinit var hub: HeadlessHub
    private lateinit var owner: DeviceIdentity
    private lateinit var editor: DeviceIdentity

    @BeforeTest
    fun start() {
        dir = File(System.getProperty("java.io.tmpdir"), "del-${UUID.randomUUID()}")
        hub = HeadlessHub(dir, 0).start()
        owner = DeviceIdentity.generate()
        editor = DeviceIdentity.generate()
        runBlocking {
            listOf(owner to ControllerRole.OWNER, editor to ControllerRole.EDITOR).forEach { (id, role) ->
                val pub = id.publicIdentity()
                hub.store.addPairedController(
                    PairedController(
                        fingerprint = pub.fingerprint(),
                        signKey = pub.signKey,
                        sealKey = pub.sealKey,
                        name = "phone",
                        pairedAt = System.currentTimeMillis() / 1000,
                        role = role,
                    )
                )
            }
            hub.store.upsertUser(
                UserNode(
                    id = "u1",
                    name = "Mom",
                    isAdmin = true,
                    devices = listOf(editor.publicIdentity().fingerprint()),
                    primaryDevice = editor.publicIdentity().fingerprint(),
                )
            )
        }
    }

    @AfterTest
    fun stop() {
        runCatching { hub.stop() }
        dir.deleteRecursively()
    }

    private fun signedPost(identity: DeviceIdentity, path: String, body: ByteArray): Pair<Int, ByteArray> {
        val conn = URI("http://127.0.0.1:${hub.boundPort}$path").toURL()
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        val signed = RequestAuth.sign(identity, "POST", path, body)
        conn.setRequestProperty("x-mb-fp", signed.fingerprint)
        conn.setRequestProperty("x-mb-ts", signed.timestamp.toString())
        conn.setRequestProperty("x-mb-nonce", signed.nonce)
        conn.setRequestProperty("x-mb-sig", signed.signature)
        conn.outputStream.write(body)
        val code = conn.responseCode
        val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes() ?: ByteArray(0)
        conn.disconnect()
        return code to bytes
    }

    private fun removeBody(fp: String): ByteArray =
        HubApi.ControllerRemoveRequest.newBuilder().setFingerprint(fp).build().toByteArray()

    @Test
    fun aDeviceCanLeaveByItself() = runBlocking {
        val editorFp = editor.publicIdentity().fingerprint()
        val (code, _) = signedPost(editor, "/controllers/remove", removeBody(editorFp))
        assertEquals(200, code, "leaving is the device's own act")
        assertTrue(hub.store.pairedControllers().none { it.fingerprint == editorFp })
        // The owner, who never consented to be removed, still stands.
        assertTrue(hub.store.pairedControllers().any { it.fingerprint == owner.publicIdentity().fingerprint() })
    }

    @Test
    fun anEditorCannotRemoveSomeoneElse() = runBlocking {
        val ownerFp = owner.publicIdentity().fingerprint()
        val (code, _) = signedPost(editor, "/controllers/remove", removeBody(ownerFp))
        assertTrue(code >= 400, "removing someone else is an admin act")
        assertTrue(hub.store.pairedControllers().any { it.fingerprint == ownerFp })
    }

    @Test
    fun deletingAUserClosesEveryDoorItHeld() = runBlocking {
        val editorFp = editor.publicIdentity().fingerprint()
        val autoPass = true
        runBlocking { hub.store.addAutoApproveFp(editorFp) }
        val (code, bytes) = signedPost(
            owner, "/users/delete",
            HubApi.UserIdRequest.newBuilder().setUserId("u1").build().toByteArray(),
        )
        assertEquals(200, code)
        assertTrue(HubApi.UserOpResponse.parseFrom(bytes).ok)
        assertEquals(emptyList<UserNode>(), hub.store.users())
        assertTrue(
            hub.store.pairedControllers().none { it.fingerprint == editorFp },
            "the user's device must not keep its membership",
        )
        assertTrue(
            hub.store.autoApproveFps().none { it == editorFp },
            "the user's device must not keep its auto pass",
        )
    }
}
