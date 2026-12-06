package com.monthbird.app.hub.lan

import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi

/**
 * The route table, with the authorisation requirement stated next to each
 * entry. This is the whole API surface in one place: a reader can see every
 * endpoint, the message it accepts, and the minimum role it needs without
 * opening seven files.
 *
 * The body arrives as bytes and leaves this class as a [LanResponse]; the only
 * place bytes become a message is [Wire.decode], and the only place a message
 * becomes bytes is [Wire.respond]. That is why there is exactly one schema.
 */
class LanRouter(private val ctx: LanContext, private val port: Int) {

    private val pairing = PairingRoutes(ctx, port)
    private val joins = JoinRoutes(ctx, port)
    private val calendars = CalendarRoutes(ctx)
    private val events = EventRoutes(ctx)
    private val occurrences = OccurrenceRoutes(ctx)
    private val controllers = ControllerRoutes(ctx)
    private val usersRoutes = UserRoutes(ctx)
    private val settings = SettingsRoutes(ctx)
    private val screens = ScreenRoutes(ctx)
    private val relayAdmin = RelayAdminRoutes(
        ctx,
        ctx.relay,
        com.monthbird.app.hub.relay.RelayBinder(
            store = ctx.store,
            link = ctx.relay,
            identity = { ctx.store.identity() },
        ),
    )
    private val status = StatusRoutes(ctx)
    private val hub = HubRoutes(ctx)
    private val render = RenderRoutes(ctx, ctx.renderer)
    private val taps = TapRoutes(ctx, ctx.touch)
    private val tables = TableRoutes(ctx)
    private val checklists = ChecklistRoutes(ctx)
    private val media = MediaRoutes(ctx, ctx.frames)

    /**
     * Dispatches one request.
     *
     * @param params query parameters with repeated keys already collapsed
     * @param body the unsealed request body, empty for GET
     */
    fun route(
        method: String,
        pathRaw: String,
        params: Map<String, String>,
        body: ByteArray,
    ): LanResponse {
        val path = pathRaw.trimEnd('/')
        return when {
            method == "POST" && path == "/pair" ->
                decode(body, HubApi.PairRequest.getDefaultInstance()) { pairing.pair(it) }
            // Join-with-approval (SERVICE_MODEL 4.1). /join and its status
            // poll are open routes: the knock proves the QR secret, and the
            // pending id it receives is itself the capability to poll. The
            // admin surfaces are admin-gated like every other "who is
            // allowed in" question.
            method == "POST" && path == "/join" ->
                decode(body, HubApi.JoinRequest.getDefaultInstance()) { joins.join(it) }
            method == "POST" && path == "/join/status" ->
                decode(body, HubApi.JoinStatusRequest.getDefaultInstance()) { joins.status(it) }
            method == "POST" && path == "/joins/pending" ->
                denied(ControllerRole.ADMIN) ?: joins.pendingList()
            method == "POST" && path == "/joins/approve" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.ApproveRequest.getDefaultInstance(),
                ) { joins.approve(it) }
            method == "GET" && path == "/joins/auto" ->
                denied(ControllerRole.ADMIN) ?: joins.autoApproveList()
            method == "POST" && path == "/joins/auto/remove" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.AutoApproveRequest.getDefaultInstance(),
                ) { joins.autoApproveRemove(it) }
            method == "GET" && path == "/status" -> status.status()
            method == "GET" && path == "/sync" -> hub.sync(params)
            method == "GET" && path == "/live" -> hub.live(params)
            method == "GET" && path == "/occurrences" -> occurrences.page(params)
            method == "GET" && path == "/controllers" -> controllers.list()
            // Users: the household's people. Writes are admin - a person
            // added or removed changes who the household is, which is a bigger
            // act than editing an event.
            method == "GET" && path == "/users" -> usersRoutes.list()
            method == "POST" && path == "/users" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.UserUpsertRequest.getDefaultInstance(),
                ) { usersRoutes.upsert(it) }
            method == "POST" && path == "/users/pin" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.UserPinRequest.getDefaultInstance(),
                ) { usersRoutes.setPin(it) }
            method == "POST" && path == "/users/delete" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.UserIdRequest.getDefaultInstance(),
                ) { usersRoutes.delete(it) }
            method == "POST" && path == "/controllers/role" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.RoleWrite.getDefaultInstance(),
                ) { controllers.setRole(it) }
            // No admin gate here: leaving is the device's own act
            // (SERVICE_MODEL 4.2); ControllerRoutes.remove separates the
            // self-leave from the admin-removes-someone-else case.
            method == "POST" && path == "/controllers/remove" ->
                decode(
                    body, HubApi.ControllerRemoveRequest.getDefaultInstance(),
                ) { controllers.remove(it) }
            method == "POST" && path == "/profile" ->
                decode(body, HubApi.ProfileWrite.getDefaultInstance()) {
                    controllers.updateProfile(it)
                }
            method == "POST" && path == "/device/name" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.DeviceRenameRequest.getDefaultInstance(),
                ) { controllers.renameDevice(it) }
            method == "GET" && path == "/calendars" -> calendars.list()
            method == "POST" && path == "/calendars/bind" ->
                decode(body, HubApi.CalendarBindRequest.getDefaultInstance()) {
                    calendars.bind(it)
                }
            method == "POST" && path == "/calendars/unbind" ->
                decode(body, HubApi.CalendarIdRequest.getDefaultInstance()) {
                    calendars.unbind(it)
                }
            method == "POST" && path == "/calendars/share" ->
                decode(body, HubApi.CalendarGrantRequest.getDefaultInstance()) {
                    calendars.share(it)
                }
            method == "POST" && path == "/calendars/revoke" ->
                decode(body, HubApi.CalendarGrantRequest.getDefaultInstance()) {
                    calendars.revoke(it)
                }
            method == "POST" && path == "/calendars/visibility" ->
                decode(body, HubApi.CalendarVisibilityWrite.getDefaultInstance()) {
                    calendars.visibility(it)
                }
            method == "POST" && path == "/settings" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.SettingsWrite.getDefaultInstance(),
                ) { settings.apply(it) }
            method == "POST" && path == "/feeds" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.FeedWrite.getDefaultInstance(),
                ) { settings.feeds(it) }
            // Screens: a panel announcing itself, and the reads/writes a
            // controller uses to drive one panel's own settings.
            //
            // Reading the list is a viewer capability — it is what the wall
            // already shows. Registering is not privileged either: it is a panel
            // saying "I am here", and the caller must already be authenticated to
            // reach this line. Changing a panel's settings is an admin act,
            // because it changes a device in someone's house.
            method == "GET" && path == "/screens" -> screens.list()
            method == "POST" && path == "/screens" ->
                decode(body, HubApi.ScreenRegister.getDefaultInstance()) { screens.register(it) }
            method == "POST" && path == "/screens/settings" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.ScreenSettingsWrite.getDefaultInstance(),
                ) { screens.settings(it) }
            method == "POST" && path == "/screens/remove" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.ScreenIdRequest.getDefaultInstance(),
                ) { screens.remove(it) }
            // Pointing this hub at a parent, or forgetting one. Admin, because
            // it aims every screen in this house at another household's data:
            // an editor changing a calendar is not the same act as an editor
            // re-homing the box.
            method == "GET" && path == "/relay" -> relayAdmin.status()
            method == "POST" && path == "/relay" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.RelayPairRequest.getDefaultInstance(),
                ) { relayAdmin.pair(it) }
            method == "POST" && path == "/relay/clear" ->
                denied(ControllerRole.ADMIN) ?: decode(
                    body, HubApi.RelayClearRequest.getDefaultInstance(),
                ) { relayAdmin.clear(it) }
            method == "GET" && path == "/events" -> events.list()
            method == "POST" && path == "/events" ->
                denied(ControllerRole.EDITOR) ?: decode(
                    body, HubApi.EventWrite.getDefaultInstance(),
                ) { events.apply(it) }
            method == "POST" && path == "/photo" ->
                denied(ControllerRole.ADMIN) ?: hub.photo()
            method == "POST" && path == "/message" ->
                denied(ControllerRole.EDITOR) ?: decode(
                    body, HubApi.MessageWrite.getDefaultInstance(),
                ) { hub.message(it) }
            method == "POST" && path == "/refresh" ->
                denied(ControllerRole.ADMIN) ?: hub.refresh()
            // Pixels for a screen that cannot paint. Requires a paired caller by
            // the same rule as every other read: a frame contains the family's
            // calendar, so it is not an open route.
            method == "GET" && path == "/render" -> render.render(params)
            // A remote screen's touch, replayed on the wall's own view tree.
            method == "POST" && path == "/tap" ->
                decode(body, HubApi.TapRequest.getDefaultInstance()) { taps.tap(it) }
            // Tables: content, not a projection. Read is a viewer capability
            // (it is on the wall); writing is an editor's.
            method == "GET" && path == "/tables" -> tables.list()
            method == "POST" && path == "/tables" ->
                decode(body, HubApi.TableWrite.getDefaultInstance()) { tables.write(it) }
            method == "POST" && path == "/tables/cell" ->
                decode(body, HubApi.TableCellWrite.getDefaultInstance()) { tables.writeCell(it) }
            // Checklists. Same capability split as tables, and the same reason:
            // a list on the wall is readable by anyone let in to look.
            method == "GET" && path == "/checklists" -> checklists.list()
            method == "POST" && path == "/checklists" ->
                decode(body, HubApi.ChecklistWrite.getDefaultInstance()) { checklists.write(it) }
            method == "POST" && path == "/checklists/item" ->
                decode(body, HubApi.ChecklistItemWrite.getDefaultInstance()) { checklists.writeItem(it) }
            method == "POST" && path == "/checklists/close" ->
                decode(body, HubApi.ChecklistClose.getDefaultInstance()) { checklists.close(it) }
            // Video for a screen with no H.264 decoder. The stream itself is
            // answered in HubRequestHandler (it has no length); this route only
            // carries the question "what would you play".
            method == "GET" && path == "/media/clips" -> media.clips()
            else -> Wire.error(
                LanResponse.NOT_FOUND,
                "unknown route",
                protobuf = ctx.wantsProtobuf(),
            )
        }
    }

    /** Routes that never require authentication. */
    fun isOpen(path: String): Boolean {
        val p = path.trimEnd('/')
        return p.startsWith("/pair") || p == "/join" || p == "/join/status"
    }

    /** Does this request need a signed caller? */
    fun requiresAuth(path: String, pairedCount: Int): Boolean =
        !isOpen(path) && pairedCount > 0

    /**
     * Decodes the body into the message this route expects, then runs the
     * handler. A body that is neither valid protobuf nor a shape the schema
     * recognises is a 400 here, once, instead of in every handler.
     */
    private inline fun <T : com.google.protobuf.Message> decode(
        body: ByteArray,
        prototype: T,
        block: (T) -> LanResponse,
    ): LanResponse {
        val decoded = Wire.decode(body, prototype)
        return when (decoded) {
            is Wire.Decoded.Bad -> Wire.error(
                LanResponse.BAD_REQUEST,
                decoded.reason,
                protobuf = ctx.wantsProtobuf(),
            )
            is Wire.Decoded.Ok -> block(decoded.message)
        }
    }

    private fun denied(min: ControllerRole): LanResponse? {
        val role = ctx.caller?.role ?: ControllerRole.OWNER
        return if (role.atLeast(min)) null
        else Wire.error(
            LanResponse.FORBIDDEN,
            "requires ${min.name.lowercase()} role",
            protobuf = ctx.wantsProtobuf(),
        )
    }
}
