package com.monthbird.app.hub.relay

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.crypto.PublicIdentity
import com.monthbird.app.hub.lan.HubStore
import com.monthbird.app.net.HubAddress
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import dcc.v0.HubApi
import java.net.HttpURLConnection
import java.net.URI

/**
 * The one implementation of "point this hub at a parent".
 *
 * Extracted from the `/relay` route because the wall's own settings page needs
 * exactly the same steps, and a second copy of a five-step handshake is a second
 * copy that will disagree — most likely about which state is committed when the
 * third step fails. The route and the page both call [bind]; neither owns the
 * rules.
 *
 * The steps are ordered so that a failure at any point leaves the hub owning its
 * own calendar:
 *
 *  1. parse the parent's code (a malformed code changes nothing);
 *  2. post the pairing proof and read the parent's answer (a refusal or an
 *     unreachable parent changes nothing);
 *  3. check the answer came from the hub the code names (a mismatch changes
 *     nothing, and is the case pinning exists for);
 *  4. store the address and the parent's identity, then apply it to the running
 *     process;
 *  5. ask one real question and report whether it worked.
 *
 * Step 5 can fail after a successful step 4 — that is a tunnel URL that pairs
 * but cannot connect, and it is a usable configuration with a link problem, not
 * a refusal. Reporting the two separately is the whole reason this class returns
 * a result object rather than a boolean.
 */
class RelayBinder(
    private val store: HubStore,
    private val link: RelayLink,
    private val identity: suspend () -> DeviceIdentity,
    private val post: (HubAddress, ByteArray) -> PostResult = ::postPairBody,
) {

    sealed interface Result {
        /**
         * The parent is stored and the running hub is routing to it.
         *
         * [reachable] false means the first request did not get through: the
         * configuration stands, and the caller says in its own words what that
         * means (reads serve the last copy, writes are refused).
         */
        data class Bound(
            val label: String,
            val reachable: Boolean,
        ) : Result

        /**
         * Nothing was changed; [reason] says what to fix.
         *
         * A typed reason rather than a sentence: this layer has no locale and
         * no business choosing one. Returning English prose made the wall show
         * an English error inside a Chinese settings page, which is exactly the
         * kind of leak a state-layer-is-UI-agnostic rule is supposed to prevent.
         * The HTTP route and the settings page each render the same reason in
         * their own language.
         */
        data class Refused(val reason: Reason, val detail: String = "") : Result
    }

    /** Why a bind did not happen. Each maps to one localized sentence. */
    enum class Reason {
        /** The text is not a `monthbird://pair?` code. */
        NOT_A_CODE,
        /** The override address does not parse. */
        BAD_ADDRESS,
        /** Nothing answered at that address. [detail] is the origin. */
        UNREACHABLE,
        /** Something answered, but not with a pairing reply. */
        UNREADABLE,
        /** The parent refused the proof — usually an expired, single-use code. */
        REFUSED,
        /** The hub that answered is not the one the code names. */
        WRONG_HUB,
    }

    suspend fun bind(payloadText: String, addressOverride: String = ""): Result {
        val payload = PairingPayload.parse(payloadText.trim())
            ?: return Result.Refused(Reason.NOT_A_CODE)

        // The override replaces *where* to connect — typically the parent's
        // tunnel URL — and never the identity. An address typed by hand cannot
        // prove it belongs to the keys in the code, and an unverified key is
        // what the relay must not pin.
        val address = if (addressOverride.isBlank()) {
            HubAddress.lan(payload.host, payload.port)
        } else {
            HubAddress.parse(addressOverride.trim())
                ?: return Result.Refused(Reason.BAD_ADDRESS)
        }

        val self = identity()
        val request = Pairing.request(payload, self, name = "sub-hub")
        val body = HubApi.PairRequest.newBuilder()
            .setUnitId(request.unitId)
            .setName(request.name)
            .setSignKey(request.phoneSignKey)
            .setSealKey(request.phoneSealKey)
            .setTimestamp(request.timestamp)
            .setProof(request.proof)
            .build()
            .toByteArray()

        val reply = when (val posted = post(address, body)) {
            is PostResult.Unreachable -> return Result.Refused(Reason.UNREACHABLE, address.origin())
            is PostResult.RefusedBy -> return Result.Refused(Reason.REFUSED, posted.status.toString())
            is PostResult.Answered -> runCatching {
                HubApi.PairResponse.parseFrom(posted.body)
            }.getOrNull() ?: return Result.Refused(Reason.UNREADABLE)
        }
        if (!reply.ok) return Result.Refused(Reason.REFUSED, "")
        val expected = PublicIdentity(payload.wallSignKey, payload.wallSealKey).fingerprint()
        if (reply.wallFp.isNotEmpty() && reply.wallFp != expected) {
            return Result.Refused(Reason.WRONG_HUB)
        }

        val stored = address.toString().removeSuffix("/")
        store.setRelayParent(
            address = stored,
            signKey = payload.wallSignKey,
            sealKey = payload.wallSealKey,
        )
        link.configure(stored, payload.wallSignKey, payload.wallSealKey)

        val probe = link.send(RelayRequest("GET", "/status", "", emptyMap(), ByteArray(0), false))
        val reachable = probe is RelayResponse.Ok && probe.status in 200..299
        return Result.Bound(
            label = "${reply.unitId.take(8)} · ${address.origin()}",
            reachable = reachable,
        )
    }

    /** Forgets the parent. Returns true when one was configured. */
    suspend fun clear(): Boolean {
        val had = runCatching { link.isConfigured() }.getOrDefault(false)
        store.clearRelayParent()
        link.clear()
        return had
    }
}

/**
 * Posts a pairing proof, in the clear.
 *
 * Not [HttpRelayClient]: that client requires a configured parent — which does
 * not exist yet — and seals bodies, while this is the one bootstrap message that
 * must be readable before any key exchange. A body is drained even on failure so
 * the connection is not left half-read.
 */
fun postPairBody(address: HubAddress, body: ByteArray): PostResult = runCatching {
    val conn = (URI(address.url("/pair")).toURL().openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 5_000
        readTimeout = 10_000
        doOutput = true
        setRequestProperty("Content-Type", "application/x-protobuf")
        setRequestProperty("Accept", "application/x-protobuf")
    }
    conn.outputStream.use { it.write(body) }
    val code = conn.responseCode
    val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.readBytes()
    // A refusal is an answer. Reporting every non-2xx as "unreachable" told a
    // person to check their network when the real problem was an expired code —
    // the wrong diagnosis is worse than no diagnosis, because it sends them to
    // fix something that is not broken.
    if (code in 200..299) PostResult.Answered(bytes ?: ByteArray(0))
    else PostResult.RefusedBy(code)
}.getOrElse {
    // Logged as well as swallowed: the caller can only say "unreachable", and
    // an Android app has no console, so without this the one diagnostic that
    // explains a failed pairing (a TLS policy, a proxy, a refused socket) is
    // gone by the time anyone looks. A JVM host prints to its own console.
    println("MonthbirdRelay: pairing POST to " + address.url("/pair") + " failed: " + it)
    PostResult.Unreachable
}

/** What came back from the parent's `/pair`, keeping refusal and silence apart. */
sealed interface PostResult {
    /** A 2xx with the pairing reply. */
    data class Answered(val body: ByteArray) : PostResult

    /** The parent answered but not with success; the code is usually spent. */
    data class RefusedBy(val status: Int) : PostResult

    /** Nothing answered at all: DNS, socket, TLS, timeout. */
    data object Unreachable : PostResult
}
