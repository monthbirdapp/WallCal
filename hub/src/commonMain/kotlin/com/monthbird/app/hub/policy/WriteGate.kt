package com.monthbird.app.hub.policy

/** The outcome of checking a write against the revision journal. */
sealed interface WriteGate {
    /** Apply the mutation; [opId] is recorded with it when present. */
    data class Proceed(val opId: String?) : WriteGate

    /**
     * This op id already produced a revision. The mutation must not be applied
     * again, and the caller answers with the revision it already got, so a
     * retried request is indistinguishable from the original.
     */
    data class Duplicate(val revision: Long) : WriteGate

    /**
     * The caller based its decision on a revision that is no longer current.
     * Somebody else changed the hub first, so the write is refused and the
     * caller is told the revision to reconcile against.
     */
    data class Conflict(val revision: Long) : WriteGate
}

/** What a gate needs to know about a write; keeps it free of JSON and transport. */
data class WriteIntent(val opId: String?, val baseRev: Long)

/**
 * Idempotency and optimistic concurrency for every mutation.
 *
 * Two mechanisms, deliberately separate:
 *
 * - `op_id` makes a *retry* safe. A phone that loses its response and resends
 *   must not create a second event. The journal remembers which op ids already
 *   produced a revision, so a repeat short-circuits.
 * - `base_rev` is *optimistic concurrency* for decisions, not for data. A
 *   management action ("unbind this calendar", "change this role") was chosen
 *   while looking at a particular revision; applying it against a newer one
 *   would silently discard someone else's change. Data-plane writes (events,
 *   settings) omit it and stay last-write-wins, which is what a calendar
 *   editor expects.
 *
 * Kept here, with no dependency on HTTP, so the rules can be tested for a
 * headless hub exactly as they run on the wall.
 */
object WriteGateKeeper {

    fun check(
        intent: WriteIntent,
        currentRevision: Long,
        alreadySeen: (String) -> Boolean,
    ): WriteGate {
        val opId = intent.opId?.takeIf { it.isNotBlank() }
        if (opId != null && alreadySeen(opId)) return WriteGate.Duplicate(currentRevision)
        if (intent.baseRev > 0 && intent.baseRev != currentRevision) {
            return WriteGate.Conflict(currentRevision)
        }
        return WriteGate.Proceed(opId)
    }
}
