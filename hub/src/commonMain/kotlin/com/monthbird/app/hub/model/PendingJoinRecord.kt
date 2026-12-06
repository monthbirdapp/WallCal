package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * One device asking at the door (SERVICE_MODEL 4.1). It carries everything
 * the hub needs to admit it later — the keys the caller registered and the
 * fingerprint they hash to — so approval never needs the caller online.
 *
 * It is a pending record, not a member: until an admin approves, nothing in
 * the hub answers to it, and it expires ([TTL_MS]) so a code screenshot shown
 * around a living room cannot knock forever.
 */
data class PendingJoinRecord(
    val pendingId: String,
    val fingerprint: String,
    val signKey: String,
    val sealKey: String,
    val name: String,
    val requestedAt: Long,
    /** "" while undecided, then "approved" or "rejected"; the record is kept
     *  until picked up or expired so the caller's poll sees the decision. */
    val state: String = "",
    /** The role the admin granted; meaningful only when state = approved. */
    val grantedRole: String = "",
) {
    fun isExpired(now: Long): Boolean = now - requestedAt > TTL_MS

    fun toJson(): JSONObject = JSONObject()
        .put("pending_id", pendingId)
        .put("fingerprint", fingerprint)
        .put("sign_key", signKey)
        .put("seal_key", sealKey)
        .put("name", name)
        .put("requested_at", requestedAt)
        .put("state", state)
        .put("granted_role", grantedRole)

    companion object {
        const val TTL_MS = 30 * 60 * 1000L

        fun fromJson(o: JSONObject): PendingJoinRecord? = runCatching {
            val id = o.optString("pending_id").trim()
            val fp = o.optString("fingerprint").trim()
            if (id.isEmpty() || fp.isEmpty()) return null
            PendingJoinRecord(
                pendingId = id,
                fingerprint = fp,
                signKey = o.optString("sign_key").trim(),
                sealKey = o.optString("seal_key").trim(),
                name = o.optString("name").trim().take(MemberProfile.MAX_NAME).ifEmpty { "Device" },
                requestedAt = o.optLong("requested_at", 0L),
                state = o.optString("state").trim(),
                grantedRole = o.optString("granted_role").trim(),
            )
        }.getOrNull()

        fun listToJson(items: List<PendingJoinRecord>): String =
            JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<PendingJoinRecord> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }
    }
}
