package com.monthbird.app.hub.model

import org.json.JSONArray
import org.json.JSONObject

enum class CalendarKind { LOCAL, ICS;
    companion object {
        fun parse(raw: String?): CalendarKind =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL
    }
}

enum class CalendarState { MAIN, CHILD, SNAPSHOT;
    companion object {
        fun parse(raw: String?): CalendarState =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MAIN
    }
}

/** Per-calendar access; `ADMIN` may share/unbind, `EDIT` may write events. */
enum class CalendarAccess(val rank: Int) {
    READ(0), EDIT(1), ADMIN(2), OWNER(3);

    fun atLeast(other: CalendarAccess): Boolean = rank >= other.rank

    companion object {
        fun parse(raw: String?): CalendarAccess =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: READ
    }
}

/**
 * One node of the wall's calendar tree. The default "Family" node is the MAIN
 * calendar; ICS subscriptions and extra local calendars hang below it as CHILD
 * nodes. A child can never become a parent (depth is fixed at one).
 */
data class CalendarNode(
    val id: String,
    val name: String,
    val kind: CalendarKind,
    val state: CalendarState,
    val parentId: String? = null,
    /** Stable identity of the source; ICS URL hash today. Unique per wall. */
    val sourceKey: String = id,
    val url: String? = null,
    /** Member who bound the calendar; null for the wall-owned family root. */
    val ownerFp: String? = null,
    /**
     * Whether this calendar is shown on the shared wall. Phones always see
     * their own private calendars; nobody else does. Children follow their
     * parent, so the flag is only meaningful on MAIN nodes.
     */
    val onWall: Boolean = true,
    val colorIndex: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
) {
    /**
     * Only the family calendar is the root. A phone's own MAIN calendar is
     * top-level too (`parentId == null`), but it is not the household root:
     * it can be private, unbound by its owner, and does not grant editors
     * implicit write access.
     */
    val isRoot: Boolean get() = id == ROOT_ID && state == CalendarState.MAIN && parentId == null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("kind", kind.name.lowercase())
        .put("state", state.name.lowercase())
        .put("parent_id", parentId ?: "")
        .put("source_key", sourceKey)
        .put("url", url ?: "")
        .put("owner_fp", ownerFp ?: "")
        .put("on_wall", onWall)
        .put("color_index", colorIndex)
        .put("created_at", createdAt)
        .put("updated_at", updatedAt)
        .put("deleted", deleted)

    companion object {
        const val ROOT_ID = "family"
        const val MAX_NAME = 48

        fun root(now: Long = System.currentTimeMillis()): CalendarNode = CalendarNode(
            id = ROOT_ID,
            name = "Family",
            kind = CalendarKind.LOCAL,
            state = CalendarState.MAIN,
            parentId = null,
            sourceKey = ROOT_ID,
            ownerFp = null,
            colorIndex = 0,
            createdAt = now,
            updatedAt = now,
        )

        fun fromJson(o: JSONObject): CalendarNode? = runCatching {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            CalendarNode(
                id = id,
                name = o.optString("name").trim().take(MAX_NAME).ifEmpty { "Calendar" },
                kind = CalendarKind.parse(o.optString("kind")),
                state = CalendarState.parse(o.optString("state")),
                parentId = o.optString("parent_id").takeIf { it.isNotBlank() },
                sourceKey = o.optString("source_key").ifBlank { id },
                url = o.optString("url").takeIf { it.isNotBlank() },
                ownerFp = o.optString("owner_fp").takeIf { it.isNotBlank() },
                onWall = o.optBoolean("on_wall", true),
                colorIndex = o.optInt("color_index", 0).mod(MemberProfile.COLOR_COUNT),
                createdAt = o.optLong("created_at", 0L),
                updatedAt = o.optLong("updated_at", 0L),
                deleted = o.optBoolean("deleted", false),
            )
        }.getOrNull()

        fun listToJson(nodes: List<CalendarNode>): String =
            JSONArray().apply { nodes.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<CalendarNode> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * Effective wall visibility. The family root is always on the wall; a CHILD
 * follows its parent, so binding a calendar into a private MAIN keeps it
 * private and binding it into the family calendar makes it family-wide.
 */
fun CalendarNode.isOnWall(nodes: List<CalendarNode>): Boolean {
    if (isRoot) return true
    val parent = parentId?.let { id -> nodes.firstOrNull { it.id == id && !it.deleted } }
    return parent?.isOnWall(nodes) ?: onWall
}

/**
 * Whether [actorFp] may see this calendar at all.
 *
 * This is the visibility rule, not the edit rule: anyone paired to the wall
 * sees what the wall shows, plus their own private calendars. Another member's
 * private calendar is invisible even when a stale grant exists; grants only
 * decide read/edit on calendars that are already visible.
 *
 * A child has no owner of its own, so "mine" travels up the tree: the owner of
 * a private MAIN calendar must still see the feeds bound into it. Without that,
 * binding a calendar into your own private calendar would hide it from you.
 */
fun CalendarNode.isVisibleTo(actorFp: String?, nodes: List<CalendarNode>): Boolean {
    if (deleted) return false
    if (actorFp == null) return true // wall-local/bootstrap traffic
    if (isOnWall(nodes)) return true
    if (ownerFp != null && ownerFp == actorFp) return true
    val parent = parentId?.let { id -> nodes.firstOrNull { it.id == id && !it.deleted } }
    return parent?.isVisibleTo(actorFp, nodes) ?: false
}

/** A calendar shared to a user. Child calendars are grants of a different kind. */
data class CalendarGrant(    val calendarId: String,
    val granteeFp: String,
    val access: CalendarAccess,
    val grantedBy: String? = null,
    val createdAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("calendar_id", calendarId)
        .put("grantee_fp", granteeFp)
        .put("access", access.name.lowercase())
        .put("granted_by", grantedBy ?: "")
        .put("created_at", createdAt)

    companion object {
        fun fromJson(o: JSONObject): CalendarGrant? = runCatching {
            val calendarId = o.optString("calendar_id").trim()
            val grantee = o.optString("grantee_fp").trim()
            if (calendarId.isEmpty() || grantee.isEmpty()) return null
            CalendarGrant(
                calendarId = calendarId,
                granteeFp = grantee,
                access = CalendarAccess.parse(o.optString("access")),
                grantedBy = o.optString("granted_by").takeIf { it.isNotBlank() },
                createdAt = o.optLong("created_at", 0L),
            )
        }.getOrNull()

        fun listToJson(grants: List<CalendarGrant>): String =
            JSONArray().apply { grants.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<CalendarGrant> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * Effective access for one calendar. A direct grant wins; otherwise a grant on
 * the parent covers its children. The wall role is the ceiling for the tree:
 * OWNER/ADMIN manage, EDITOR edits their own or shared-edit calendars, VIEWER
 * only reads.
 */
fun effectiveCalendarAccess(
    node: CalendarNode,
    actorFp: String?,
    wallRole: com.monthbird.app.pairing.ControllerRole,
    grants: List<CalendarGrant>,
): CalendarAccess? {
    if (node.deleted) return null
    if (node.ownerFp != null && node.ownerFp == actorFp) {
        // Owning a node still cannot exceed the wall role (a viewer grant is
        // capped at READ, an editor at EDIT). Unbinding your own calendar is
        // handled separately by the server.
        return when (wallRole) {
            com.monthbird.app.pairing.ControllerRole.OWNER -> CalendarAccess.OWNER
            com.monthbird.app.pairing.ControllerRole.ADMIN -> CalendarAccess.ADMIN
            com.monthbird.app.pairing.ControllerRole.EDITOR -> CalendarAccess.EDIT
            com.monthbird.app.pairing.ControllerRole.VIEWER -> CalendarAccess.READ
        }
    }

    val direct = grants
        .filter { it.calendarId == node.id && it.granteeFp == actorFp }
        .maxByOrNull { it.access.rank }
    val inherited = node.parentId?.let { parent ->
        grants.filter { it.calendarId == parent && it.granteeFp == actorFp }
            .maxByOrNull { it.access.rank }
    }
    val granted = listOfNotNull(direct, inherited).maxByOrNull { it.access.rank }

    val byRole = when (wallRole) {
        com.monthbird.app.pairing.ControllerRole.OWNER,
        com.monthbird.app.pairing.ControllerRole.ADMIN -> CalendarAccess.ADMIN
        // Editors own the household timeline: the family root is editable.
        // Bound child calendars need an explicit EDIT grant.
        com.monthbird.app.pairing.ControllerRole.EDITOR ->
            if (node.isRoot) CalendarAccess.EDIT else CalendarAccess.READ
        com.monthbird.app.pairing.ControllerRole.VIEWER -> CalendarAccess.READ
    }
    val best = listOfNotNull(granted?.access, byRole).maxByOrNull { it.rank } ?: return null

    // Wall role is the ceiling: a shared EDIT cannot promote a VIEWER.
    return when (wallRole) {
        com.monthbird.app.pairing.ControllerRole.OWNER -> best
        com.monthbird.app.pairing.ControllerRole.ADMIN ->
            if (best.rank > CalendarAccess.ADMIN.rank) CalendarAccess.ADMIN else best
        com.monthbird.app.pairing.ControllerRole.EDITOR ->
            if (best.rank > CalendarAccess.EDIT.rank) CalendarAccess.EDIT else best
        com.monthbird.app.pairing.ControllerRole.VIEWER -> CalendarAccess.READ
    }
}
