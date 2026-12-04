package com.monthbird.app.hub.lan

import com.monthbird.app.hub.render.TapOutcome
import com.monthbird.app.hub.render.TouchInjector
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi

/**
 * `POST /tap`: a remote screen's touch, replayed on the wall.
 *
 * A panel that can only display an image can still be *used* if it reports what
 * was touched and gets a new frame back. This route is the whole of that: it
 * takes a pixel and a frame identity, hands them to the host's [TouchInjector],
 * and answers whether anything changed.
 *
 * Three deliberate properties, each closing a way this goes wrong:
 *
 *  - **Coordinates, never action names.** An "open settings" message would let a
 *    client reach any screen it was never shown, including ones its role does
 *    not cover. A pixel can only be interpreted against the picture it arrived
 *    with.
 *  - **`scene_gen` is mandatory.** A slow packet measured against a frame that
 *    has since redrawn would otherwise land on whatever now occupies that pixel
 *    — a silent mis-tap on a control the user never saw.
 *  - **`changed: false` is a real answer.** Most stray touches hit nothing.
 *    Saying so lets a client skip a panel refresh, which on e-ink costs seconds
 *    and is worse than no feedback at all.
 *
 * The tap is a write for idempotency purposes — a retransmitting client must not
 * select two different days — but it is deliberately **not** a calendar
 * mutation: it does not bump the revision. Selecting a day is a local view
 * change, and bumping the revision would make every other controller re-fetch a
 * snapshot because someone looked at Tuesday.
 */
class TapRoutes(
    ctx: LanContext,
    private val injector: TouchInjector?,
) : Routes(ctx) {

    companion object {
        /**
         * Above any panel in the device matrix (4K is 4096). A coordinate this
         * large is a client bug or an attempt at overflow, not a touch.
         */
        const val MAX_COORD = 8192
    }

    fun tap(request: HubApi.TapRequest): LanResponse {
        val touch = injector ?: return Wire.error(
            LanResponse.INTERNAL_ERROR,
            "this host cannot accept remote input",
            protobuf = wantsProtobuf(),
        )

        // Role check: viewing a frame is a read, but driving the wall is not.
        // VIEWER is enough — a viewer is someone the owner paired to look at the
        // calendar, and paging months is looking. Editing stays elsewhere.
        denied(ControllerRole.VIEWER)?.let { return it }

        val x = request.x
        val y = request.y
        if (x !in 0..MAX_COORD || y !in 0..MAX_COORD) {
            return badRequest("coordinate out of range")
        }

        val sceneGen = request.sceneGen
        if (sceneGen.isBlank()) {
            // Not optional: without it the hub cannot tell a fresh tap from a
            // packet measured against a picture that is no longer on screen.
            return badRequest("scene_gen is required")
        }

        return when (val outcome = touch.tap(x, y, sceneGen)) {
            is TapOutcome.BadRequest -> badRequest(outcome.reason)

            is TapOutcome.Unavailable -> Wire.error(
                LanResponse.INTERNAL_ERROR, outcome.reason, protobuf = wantsProtobuf(),
            )

            is TapOutcome.Stale -> respond(
                HubApi.TapResponse.newBuilder()
                    .setOk(false)
                    .setSceneGen(outcome.currentSceneGen)
                    .setChanged(false)
                    .build()
            )

            is TapOutcome.Ok -> respond(
                HubApi.TapResponse.newBuilder()
                    .setOk(true)
                    .setSceneGen(outcome.sceneGen)
                    .setChanged(outcome.changed)
                    .build()
            )
        }
    }
}
