package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * How one controller user appears on one wall. Name, avatar, family role and
 * colour are per-wall: the same person can look different (and hold a different
 * role) on another wall. The controller keeps its own default profile locally.
 */
data class MemberProfile(
    val fingerprint: String,
    val displayName: String,
    /** Short emoji or text avatar; empty means "use the first letter". */
    val avatar: String = "",
    /** Free-form family role shown on the wall (Dad, Mom, Child, ...). */
    val familyRole: String = "",
    val colorIndex: Int = 0,
    val updatedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("fingerprint", fingerprint)
        .put("display_name", displayName)
        .put("avatar", avatar)
        .put("family_role", familyRole)
        .put("color_index", colorIndex)
        .put("updated_at", updatedAt)

    companion object {
        const val MAX_NAME = 32
        const val MAX_AVATAR = 8
        const val MAX_ROLE = 24
        const val COLOR_COUNT = 6

        fun fromJson(o: JSONObject): MemberProfile? = runCatching {
            val fp = o.optString("fingerprint").trim()
            if (fp.isEmpty()) return null
            MemberProfile(
                fingerprint = fp,
                displayName = o.optString("display_name").trim().take(MAX_NAME).ifEmpty { "Member" },
                avatar = o.optString("avatar").trim().take(MAX_AVATAR),
                familyRole = o.optString("family_role").trim().take(MAX_ROLE),
                colorIndex = o.optInt("color_index", 0).mod(COLOR_COUNT),
                updatedAt = o.optLong("updated_at", 0L),
            )
        }.getOrNull()

        fun listToJson(profiles: List<MemberProfile>): String =
            JSONArray().apply { profiles.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<MemberProfile> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }

        /** Colour for a new member: first unused slot, wrapping after the palette. */
        fun nextColor(existing: List<MemberProfile>): Int {
            val used = existing.map { it.colorIndex }.toSet()
            return (0 until COLOR_COUNT).firstOrNull { it !in used } ?: (existing.size % COLOR_COUNT)
        }

        /** True when another member already owns [color]; each member keeps a unique colour. */
        fun isColorTaken(
            existing: List<MemberProfile>,
            color: Int,
            exceptFingerprint: String? = null,
        ): Boolean = existing.any {
            it.fingerprint != exceptFingerprint && it.colorIndex == color
        }
    }
}
