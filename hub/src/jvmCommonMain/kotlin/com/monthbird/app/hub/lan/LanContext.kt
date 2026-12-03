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
) {
    /** Filled by the host for the duration of one request. */
    var caller: Caller? = null
    var body: String = ""
    var rawBody: ByteArray = ByteArray(0)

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
