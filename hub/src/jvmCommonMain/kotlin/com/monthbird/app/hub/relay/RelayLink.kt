package com.monthbird.app.hub.relay

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.net.HubAddress

/**
 * The relay, as a hub that can be pointed at a parent while it is running.
 *
 * Why a wrapper rather than a client built once at start-up: pointing a hub at
 * its parent is a thing a person does in the settings page, and the process
 * serving `/status` at that moment is the same process. Requiring a restart
 * would mean the entry point cannot report whether the address it just accepted
 * actually works — and a tunnel URL that pairs but cannot connect is exactly the
 * failure a person needs told about immediately, not after a reboot.
 *
 * Thread safety is a single volatile reference to an immutable client. A request
 * that read the old client finishes against the old parent; the next one sees
 * the new. That is the only ordering that matters, because configuring a parent
 * is not a per-request operation and must never be observed half-applied.
 */
class RelayLink(private val identityProvider: suspend () -> DeviceIdentity) : RelayClient {

    @Volatile
    private var client: HttpRelayClient? = null

    /** The address currently configured, or blank. */
    @Volatile
    var address: String = ""
        private set

    /**
     * Points this hub at [address], replacing any previous parent.
     *
     * Returns false for an address or key material that cannot be used at all.
     * It does *not* test the link: reachability is a separate question with a
     * separate answer, and conflating them would make "the tunnel is down" look
     * like "the settings were rejected".
     */
    suspend fun configure(address: String, signKey: String, sealKey: String): Boolean {
        val parsed = HubAddress.parse(address) ?: return false
        if (signKey.isBlank() || sealKey.isBlank()) return false
        val next = HttpRelayClient(identityProvider(), parsed, signKey, sealKey)
        client = next
        this.address = address
        return true
    }

    /** Forgets the parent; this hub owns its calendar again. */
    fun clear() {
        client = null
        address = ""
    }

    /** True once [configure] has accepted a parent. */
    override fun isConfigured(): Boolean = client != null

    override fun parentReachable(): Boolean = client?.parentReachable() == true

    override fun send(request: RelayRequest): RelayResponse =
        client?.send(request) ?: RelayResponse.Failed("no parent is configured", 0)
}
