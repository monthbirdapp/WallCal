package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire rendering for the LAN API. Every response shape lives here so the route
 * classes cannot drift into four slightly different spellings of the same
 * calendar or member.
 *
 * Rendering is deliberately dumb: it takes already-authorised data and writes
 * it out. Deciding what a caller may see is [com.monthbird.app.hub.policy
 * .AccessPolicy]'s job, and the redaction flags arrive pre-computed.
 */
object LanJson {

    fun calendar(
        node: CalendarNode,
        access: CalendarAccess,
        nodes: List<CalendarNode>,
        showUrl: Boolean,
    ): JSONObject = JSONObject()
        .put("id", node.id)
        .put("name", node.name)
        .put("kind", node.kind.name.lowercase())
        .put("state", node.state.name.lowercase())
        .put("parent_id", node.parentId ?: "")
        .put("source_key", node.sourceKey)
        // Feed URLs often carry a private token; only the owner or an admin of
        // this calendar receives it.
        .put("url", if (showUrl) node.url ?: "" else "")
        .put("owner_fp", node.ownerFp ?: "")
        .put("on_wall", node.isOnWall(nodes))
        .put("color_index", node.colorIndex)
        .put("access", access.name.lowercase())
        .put("created_at", node.createdAt)
        .put("updated_at", node.updatedAt)

    fun member(profile: MemberProfile, role: ControllerRole): JSONObject = JSONObject()
        .put("fingerprint", profile.fingerprint)
        .put("display_name", profile.displayName)
        .put("avatar", profile.avatar)
        .put("family_role", profile.familyRole)
        .put("color_index", profile.colorIndex)
        .put("role", role.name.lowercase())

    /** A paired controller with no profile yet still has to render. */
    fun fallbackProfile(controller: PairedController): MemberProfile = MemberProfile(
        fingerprint = controller.fingerprint,
        displayName = controller.name.ifBlank { "Member" },
        colorIndex = controller.fingerprint.hashCode().mod(MemberProfile.COLOR_COUNT),
        updatedAt = controller.pairedAt,
    )

    fun occurrences(list: List<Occurrence>): JSONArray =
        JSONArray().apply { list.forEach { put(occurrence(it)) } }

    fun occurrence(o: Occurrence): JSONObject = JSONObject()
        .put("uid", o.uid)
        .put("title", o.title)
        .put("day", o.day.toString())
        .put("all_day", o.allDay)
        .put("start", o.startInstant?.toString() ?: "")
        .put("end", o.endInstant?.toString() ?: "")
        .put("zone", o.zone?.id ?: "")
        .put("feed", o.feedIndex)
        .put("local_id", o.localId ?: "")
        .put("local_kind", o.localKind ?: "")
        .put("desc", o.description)
        .put("loc", o.location)

    fun events(list: List<LocalEvent>): JSONArray =
        JSONArray().apply { list.forEach { put(it.toJson()) } }
}
