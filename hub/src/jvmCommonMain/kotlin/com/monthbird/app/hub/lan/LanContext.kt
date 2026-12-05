package com.monthbird.app.hub.lan

import com.monthbird.app.hub.policy.WriteGate
import com.monthbird.app.hub.policy.WriteGateKeeper
import com.monthbird.app.hub.policy.WriteIntent
import com.monthbird.app.pairing.ControllerRole
import kotlinx.coroutines.CoroutineScope

/**
 * Everything a route needs, expressed as ports.
 *
 * This object is what makes the routes portable: it holds no Android type, no
 * HTTP type and no file path. The host supplies a [HubStore], a [FeedSource],
 * a [MediaStore] and a journal; the routes above it are then identical whether
 * they run inside the wall app or in a headless process.
 */
class LanContext(
    val store: HubStore,
    val feeds: FeedSource,
    val media: MediaStore,
    val host: HostInfo,
    val journal: RevisionJournalPort,
    val appScope: CoroutineScope,
    /** Re-schedule reminders; null when the host has no alarm capability. */
    val onRemindersChanged: (suspend () -> Unit)? = null,
    /**
     * Renders a month to an image, or null when this host cannot.
     *
     * Null is a normal state, not a misconfiguration: a headless JVM host has no
     * view tree, and a `Graphics2D` port does not exist yet. `GET /render` then
     * answers "unavailable" rather than 404 — a controller can tell "this hub
     * cannot draw" from "this hub predates the endpoint".
     */
    val renderer: com.monthbird.app.hub.render.FrameRenderer? = null,
    /**
     * Delivers a remote tap into the host's view tree, or null when the host has
     * no tree to deliver it to.
     *
     * Separate from [renderer] on purpose: a JVM rasteriser can draw a frame and
     * still have nowhere to dispatch a touch, and `/tap` must answer that plainly
     * instead of appearing to accept input it drops.
     */
    val touch: com.monthbird.app.hub.render.TouchInjector? = null,
    /**
     * Frames of a playing clip, or null when this host cannot decode video.
     *
     * The third display tier: a screen with a JPEG decoder but no H.264 gets its
     * video from here rather than playing a file it cannot read. Null is the
     * honest answer for a headless JVM host, and `/media/stream` then refuses
     * instead of opening a stream that would never produce a frame.
     */
    val frames: com.monthbird.app.hub.media.FrameSource? = null,
    /**
     * Fan-out of "the wall's display state changed".
     *
     * Always present: a host that never publishes (a headless hub with no
     * display) simply leaves it empty, and a `/stream` subscriber then waits
     * rather than being told about changes that are not happening.
     */
    val scenes: SceneBus = SceneBus(),

    /**
     * Which panels have spoken recently.
     *
     * Shared by the screen routes and the host's request handler: the handler
     * touches it on every successful authenticated request so liveness is
     * observed traffic rather than a flag a panel wrote about itself.
     */
    val screens: ScreenPresence = ScreenPresence(),

    /**
     * The parent this hub mirrors, or null when this hub owns its calendar.
     *
     * Null is the normal case and the reason this is a port rather than a
     * setting: a hub that owns data has no relay at all, and every relay branch
     * would need a null check if this were a flag.
     *
     * A non-null value means this hub is a *router*: reads come from the
     * parent's cache, writes go to the parent, and nothing shared is stored
     * here. The rules are `RelayPolicy`; this object is only the wire.
     *
     * The concrete type is [com.monthbird.app.hub.relay.RelayLink] rather than
     * the [com.monthbird.app.hub.relay.RelayClient] interface, because `/relay`
     * changes the parent of a *running* hub. A client fixed at start-up would
     * make pointing a sub-hub at its parent require a restart, and `/relay`
     * could not then honestly report whether the address it just accepted
     * actually works.
     *
     * Always present, never nullable: a hub that owns its calendar has an
     * unconfigured link rather than no link, so the request path asks one
     * question (`isConfigured`) instead of testing two nulls, and `/relay` has
     * something to configure. [RelayLink.send] on an unconfigured link answers
     * "no parent", which is the truth.
     */
    val relay: com.monthbird.app.hub.relay.RelayLink,
) {
    /**
     * The authenticated caller for the request being served.
     *
     * Per-thread, not per-hub. A hub handles requests concurrently, and one of
     * them (`/live`) deliberately blocks for up to 25 seconds; a single shared
     * slot meant that a long poll started by phone A could have its caller and
     * `Accept` overwritten by phone B's request, and the reply would then be
     * encoded for the wrong client. Both transports serve each request on one
     * thread, so a thread-local is exactly the right scope.
     */
    private val request = ThreadLocal<RequestState>()

    /** Opens the state for one request; the host calls this before routing. */
    fun beginRequest(caller: Caller?, accept: String, rawBody: ByteArray) {
        request.set(RequestState(caller, accept, rawBody))
    }

    /** Closes it again. Must run even when the route throws. */
    fun endRequest() {
        request.remove()
    }

    private fun state(): RequestState? = request.get()

    var caller: Caller?
        get() = state()?.caller
        set(value) {
            val current = state() ?: RequestState(null, "", ByteArray(0))
            request.set(current.copy(caller = value))
        }

    /** The request body as raw bytes: the only form a message can be decoded from. */
    val rawBody: ByteArray get() = state()?.rawBody ?: ByteArray(0)

    /** Records the unsealed body once the host has it. */
    fun setRawBody(body: ByteArray) {
        val current = state() ?: RequestState(null, "", ByteArray(0))
        request.set(current.copy(rawBody = body))
    }

    /**
     * The request's `Accept`, whether or not the caller is paired.
     *
     * Kept apart from [Caller] because the bootstrap window (no controller
     * paired yet) must honour it too: an unpaired display asking for protobuf
     * is a normal client, not an anonymous special case.
     */
    val accept: String get() = state()?.accept.orEmpty()

    /** True when this request asked for protobuf. */
    fun wantsProtobuf(): Boolean = OccurrencePageCodec.wantsProtobuf(accept)

    private data class RequestState(
        val caller: Caller?,
        val accept: String,
        val rawBody: ByteArray,
    )

    fun revision(): Long = journal.current()

    /** No paired controller means bootstrap mode: the caller is the owner. */
    fun role(): ControllerRole = caller?.role ?: ControllerRole.OWNER

    fun bump(
        type: String = "state",
        entityId: String = "",
        action: String = "update",
        opId: String? = null,
    ) = journal.record(type, entityId, action, caller?.fingerprint, opId)

    /**
     * Idempotency and optimism for every mutation. The rules live in
     * [WriteGateKeeper]; this only adapts a request to them.
     */
    fun gate(opId: String?, baseRev: Long): WriteGate = WriteGateKeeper.check(
        intent = WriteIntent(opId, baseRev),
        currentRevision = revision(),
        alreadySeen = journal::seen,
    )
}

/** The journal operations the routes use. Implemented per host. */
interface RevisionJournalPort {
    fun current(): Long
    fun seen(opId: String): Boolean
    fun record(
        type: String,
        entityId: String,
        action: String,
        actorFp: String?,
        opId: String? = null,
    ): Long

    fun since(sinceRev: Long): SyncPage

    /** Blocks until the revision passes [afterRev] or the timeout expires. */
    fun waitUntil(afterRev: Long, timeoutMs: Long): Long?
}

/** One page of the change journal. */
data class SyncPage(
    val revision: Long,
    val snapshotRequired: Boolean,
    val changes: List<Change>,
) {
    data class Change(
        val rev: Long,
        val opId: String?,
        val actorFp: String?,
        val type: String,
        val entityId: String,
        val action: String,
        val timestamp: Long,
    )
}
