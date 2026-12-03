package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * One ICS subscription on the wall. [ownerFingerprint] is the member who added
 * it; null means the family/public calendar (no individual owner). A user can
 * own several subscriptions; the wall groups them by owner for display.
 *
 * This is also the future `Calendar(kind=ICS, owner=member)` node: [id] is
 * stable across renames, [url] is the source key.
 */
data class FeedSubscription(
    val id: String,
    val url: String,
    val name: String = "",
    val ownerFingerprint: String? = null,
    val colorIndex: Int = 0,
    val addedAt: Long = 0L,
) {
    val displayName: String
        get() = name.ifBlank { url.substringAfterLast('/').ifBlank { url } }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("url", url)
        .put("name", name)
        .put("owner_fingerprint", ownerFingerprint ?: "")
        .put("color_index", colorIndex)
        .put("added_at", addedAt)

    companion object {
        const val MAX_NAME = 48

        fun idFor(url: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(url.trim().toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }

        fun create(
            url: String,
            name: String = "",
            ownerFingerprint: String? = null,
            colorIndex: Int = 0,
            now: Long = System.currentTimeMillis(),
        ): FeedSubscription? {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return null
            return FeedSubscription(
                id = idFor(trimmed),
                url = trimmed,
                name = name.trim().take(MAX_NAME),
                ownerFingerprint = ownerFingerprint?.takeIf { it.isNotBlank() },
                colorIndex = colorIndex.mod(MemberProfile.COLOR_COUNT),
                addedAt = now,
            )
        }

        fun listToJson(feeds: List<FeedSubscription>): String =
            JSONArray().apply { feeds.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<FeedSubscription> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val url = o.optString("url").trim()
                    if (url.isEmpty()) return@mapNotNull null
                    FeedSubscription(
                        id = o.optString("id").ifBlank { idFor(url) },
                        url = url,
                        name = o.optString("name").trim().take(MAX_NAME),
                        ownerFingerprint = o.optString("owner_fingerprint")
                            .takeIf { it.isNotBlank() },
                        colorIndex = o.optInt("color_index", 0).mod(MemberProfile.COLOR_COUNT),
                        addedAt = o.optLong("added_at", 0L),
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}
