package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * One person of the household, as the service model defines it: a user owns
 * zero or more devices and outlives every one of them (SERVICE_MODEL 4.1).
 * A user with no paired device is the local administrator — created with just
 * a name and a colour, no phone required (SERVICE_MODEL 4.3).
 *
 * The PIN, when present, is stored only as [pinBlob]: the hub sealed it to its
 * own identity, so the plaintext never touches storage. The threat model is a
 * child poking the panel, not an attacker with storage access — recovery is
 * deliberately possible (phone-side reset, or the encrypted-blob-by-email
 * fallback) because a PIN nobody can recover is a wall nobody can unlock.
 */
data class UserNode(
    val id: String,
    val name: String,
    val colorIndex: Int = 0,
    val isAdmin: Boolean = false,
    /** Fingerprints of the devices acting for this user. */
    val devices: List<String> = emptyList(),
    /** The one device that speaks for this user on approval questions. */
    val primaryDevice: String = "",
    /** Hub-sealed PIN; empty means no PIN. Never a plaintext, never a hash. */
    val pinBlob: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("color_index", colorIndex)
        .put("is_admin", isAdmin)
        .put("devices", JSONArray(devices))
        .put("primary_device", primaryDevice)
        .put("pin_blob", pinBlob)
        .put("created_at", createdAt)
        .put("updated_at", updatedAt)

    companion object {
        const val MAX_NAME = 32
        const val COLOR_COUNT = MemberProfile.COLOR_COUNT

        fun fromJson(o: JSONObject): UserNode? = runCatching {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            val devices = mutableListOf<String>()
            val arr = o.optJSONArray("devices")
            if (arr != null) for (i in 0 until arr.length()) {
                val d = arr.optString(i).trim()
                if (d.isNotEmpty()) devices += d
            }
            UserNode(
                id = id,
                name = o.optString("name").trim().take(MAX_NAME).ifEmpty { "Member" },
                colorIndex = o.optInt("color_index", 0).mod(COLOR_COUNT),
                isAdmin = o.optBoolean("is_admin", false),
                devices = devices,
                primaryDevice = o.optString("primary_device").trim(),
                pinBlob = o.optString("pin_blob").trim(),
                createdAt = o.optLong("created_at", 0L),
                updatedAt = o.optLong("updated_at", 0L),
            )
        }.getOrNull()

        fun listToJson(users: List<UserNode>): String =
            JSONArray().apply { users.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<UserNode> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }

        /** Colour for a new user: first unused slot, wrapping after the palette. */
        fun nextColor(existing: List<UserNode>): Int {
            val used = existing.map { it.colorIndex }.toSet()
            return (0 until COLOR_COUNT).firstOrNull { it !in used } ?: existing.size % COLOR_COUNT
        }
    }
}
