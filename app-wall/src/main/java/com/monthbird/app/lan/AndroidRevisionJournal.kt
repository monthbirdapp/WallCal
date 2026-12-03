package com.monthbird.app.lan

import com.monthbird.app.data.RevisionJournal
import com.monthbird.app.hub.lan.RevisionJournalPort
import com.monthbird.app.hub.lan.SyncPage

/**
 * The existing SharedPreferences-backed journal, exposed through the port the
 * routes use. The storage stays where it is; only the interface is new.
 */
class AndroidRevisionJournal(private val journal: RevisionJournal) : RevisionJournalPort {

    override fun current(): Long = journal.current()

    override fun seen(opId: String): Boolean = journal.seen(opId)

    override fun record(
        type: String,
        entityId: String,
        action: String,
        actorFp: String?,
        opId: String?,
    ): Long = journal.record(type, entityId, action, actorFp, opId)

    override fun since(sinceRev: Long): SyncPage {
        val result = journal.since(sinceRev)
        return SyncPage(
            revision = result.revision,
            snapshotRequired = result.snapshotRequired,
            changes = result.changes.map {
                SyncPage.Change(
                    rev = it.rev,
                    opId = it.opId,
                    actorFp = it.actorFp,
                    type = it.type,
                    entityId = it.entityId,
                    action = it.action,
                    timestamp = it.timestamp,
                )
            },
        )
    }

    override fun waitUntil(afterRev: Long, timeoutMs: Long): Long? =
        journal.waitUntil(afterRev, timeoutMs)
}
