package com.monthbird.app.control

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Offline queue for controller content writes.
 *
 * The wall stays the authority, but a phone that walks out of Wi-Fi range must
 * not lose an event the user just typed. Each queued request keeps its `op_id`,
 * so replaying it is idempotent: if the wall already applied it, the retry
 * returns the original revision instead of creating a duplicate.
 *
 * Only durable user content is queued (events today). Settings and other
 * management actions stay online-only: replaying a stale brightness or role
 * change minutes later would be worse than asking the user again.
 */
class PendingOps(context: Context) {

    data class Op(
        val id: String,
        val host: String,
        val port: Int,
        val path: String,
        /** The exact request bytes, replayed verbatim on reconnect. */
        val body: ByteArray,
        val createdAt: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("host", host)
            .put("port", port)
            .put("path", path)
            .put("body", java.util.Base64.getEncoder().encodeToString(body))
            .put("created_at", createdAt)

        companion object {
            fun fromJson(o: JSONObject): Op? = runCatching {
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
                val host = o.optString("host").takeIf { it.isNotBlank() } ?: return null
                Op(
                    id = id,
                    host = host,
                    port = o.optInt("port", 8734),
                    path = o.optString("path").takeIf { it.isNotBlank() } ?: return null,
                    body = o.optString("body").let {
                        runCatching { java.util.Base64.getDecoder().decode(it) }
                            .getOrDefault(ByteArray(0))
                    },
                    createdAt = o.optLong("created_at", 0L),
                )
            }.getOrNull()
        }
    }

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun add(op: Op) {
        // A phone that stays offline for days must not grow the file without
        // bound; the oldest writes win the drop.
        val kept = (read().filterNot { it.id == op.id } + op).takeLast(MAX_OPS)
        write(kept)
    }

    @Synchronized
    fun forDevice(host: String, port: Int): List<Op> =
        read().filter { it.host == host && it.port == port }

    @Synchronized
    fun remove(id: String) {
        write(read().filterNot { it.id == id })
    }

    /** Forget everything queued for a wall the user no longer has bound. */
    @Synchronized
    fun removeFor(host: String, port: Int) {
        write(read().filterNot { it.host == host && it.port == port })
    }

    @Synchronized
    fun all(): List<Op> = read()

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_OPS).apply()
    }

    private fun read(): List<Op> {
        val raw = prefs.getString(KEY_OPS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(Op::fromJson)
            }
        }.getOrDefault(emptyList())
    }

    private fun write(ops: List<Op>) {
        val arr = JSONArray().apply { ops.forEach { put(it.toJson()) } }
        prefs.edit().putString(KEY_OPS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS = "pending_ops"
        private const val KEY_OPS = "ops"
        private const val MAX_OPS = 500
    }
}
