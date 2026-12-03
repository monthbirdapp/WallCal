package com.monthbird.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Wall-side change journal backing `/sync` and `/live`. The revision counter
 * lives in the same `lan` preferences file as before, so upgrading keeps the
 * current number. Entries are a ring; a controller that falls behind the ring
 * is told to take a full snapshot instead.
 */
class RevisionJournal private constructor(context: Context) {

    companion object {
        private const val PREFS = "lan"
        private const val KEY_REVISION = "lan.revision"
        private const val KEY_JOURNAL = "lan.journal"
        private const val MAX_ENTRIES = 2000

        @Volatile
        private var instance: RevisionJournal? = null

        fun get(context: Context): RevisionJournal =
            instance ?: synchronized(this) {
                instance ?: RevisionJournal(context.applicationContext).also { instance = it }
            }
    }

    data class Change(
        val rev: Long,
        val opId: String?,
        val actorFp: String?,
        val type: String,
        val entityId: String,
        val action: String,
        val timestamp: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("rev", rev)
            .put("op_id", opId ?: "")
            .put("actor_fp", actorFp ?: "")
            .put("type", type)
            .put("entity_id", entityId)
            .put("action", action)
            .put("timestamp", timestamp)

        companion object {
            fun fromJson(o: JSONObject): Change = Change(
                rev = o.optLong("rev", 0L),
                opId = o.optString("op_id").takeIf { it.isNotBlank() },
                actorFp = o.optString("actor_fp").takeIf { it.isNotBlank() },
                type = o.optString("type", "state"),
                entityId = o.optString("entity_id"),
                action = o.optString("action", "update"),
                timestamp = o.optLong("timestamp", 0L),
            )
        }
    }

    data class SinceResult(
        val revision: Long,
        val snapshotRequired: Boolean,
        val changes: List<Change>,
    )

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Object()

    fun current(): Long = prefs.getLong(KEY_REVISION, 0L)

    /** True when this op id already produced a revision (idempotent retry). */
    fun seen(opId: String): Boolean = synchronized(lock) {
        read().any { it.opId == opId }
    }

    /**
     * Appends one change and bumps the revision. A repeated [opId] is a no-op:
     * the caller must check [seen] before applying its mutation.
     */
    fun record(
        type: String,
        entityId: String,
        action: String,
        actorFp: String?,
        opId: String? = null,
    ): Long = synchronized(lock) {
        val journal = read()
        if (opId != null && journal.any { it.opId == opId }) return current()
        val rev = current() + 1
        val change = Change(
            rev = rev,
            opId = opId,
            actorFp = actorFp,
            type = type,
            entityId = entityId,
            action = action,
            timestamp = System.currentTimeMillis() / 1000,
        )
        val trimmed = (journal + change).takeLast(MAX_ENTRIES)
        prefs.edit()
            .putLong(KEY_REVISION, rev)
            .putString(KEY_JOURNAL, toJson(trimmed))
            .apply()
        lock.notifyAll()
        rev
    }

    fun since(sinceRev: Long): SinceResult = synchronized(lock) {
        val journal = read()
        val current = current()
        if (sinceRev < 0 || sinceRev > current) {
            return SinceResult(current, snapshotRequired = true, changes = emptyList())
        }
        if (sinceRev == current) return SinceResult(current, false, emptyList())
        val earliest = journal.firstOrNull()?.rev
        if (earliest != null && sinceRev < earliest - 1) {
            return SinceResult(current, snapshotRequired = true, changes = emptyList())
        }
        SinceResult(
            revision = current,
            snapshotRequired = false,
            changes = journal.filter { it.rev > sinceRev },
        )
    }

    /** Blocks until the revision passes [afterRev] or the timeout expires. */
    fun waitUntil(afterRev: Long, timeoutMs: Long): Long? = synchronized(lock) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (current() <= afterRev) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            runCatching { lock.wait(remaining) }
        }
        current()
    }

    private fun read(): List<Change> {
        val raw = prefs.getString(KEY_JOURNAL, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { Change.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun toJson(changes: List<Change>): String =
        JSONArray().apply { changes.forEach { put(it.toJson()) } }.toString()
}
