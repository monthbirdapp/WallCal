package com.monthbird.app.hub.lan

import com.monthbird.app.hub.render.FrameRenderer
import com.monthbird.app.hub.render.RenderFailure
import com.monthbird.app.hub.render.RenderLimits
import com.monthbird.app.hub.render.RenderedFrame

/**
 * `GET /render`: the pixels of the calendar, for a screen that cannot paint.
 *
 * This is the endpoint the whole "thin client" tier hangs on — a 512 KB
 * microcontroller or a jailed e-reader needs a bitmap, not a protobuf graph and
 * certainly not an ICS parser. Everything above the frame is the existing
 * protocol: the caller is authenticated exactly like a controller, and the
 * bytes travel through the same `LanResponse` path as a protobuf page.
 *
 * The route intentionally knows nothing about layout. It asks the host's
 * [FrameRenderer] for a frame and serves the bytes; on Android that renderer
 * draws the *real* `MonthGridView` offscreen, so the image is the wall's own
 * frame rather than a second implementation that drifts.
 *
 * Query parameters:
 *
 * | name      | meaning |
 * |-----------|---------|
 * | `w`, `h`  | panel pixels; default to the host's own panel size |
 * | `format`  | `png` (default) or `rle` |
 * | `palette` | palette id from `RENDER_PLUGIN.md` §5.1; absent = device colours |
 *
 * Caching is a keyed byte store inside the route, not a promise from the
 * renderer: the key includes the renderer's own `contentKey` **and** the size,
 * palette and format, because the same month at the same revision produces
 * different bytes for each combination. Omitting any of them is how a renderer
 * ends up serving a 1-bit image to a colour panel, or a 480p frame to a 1080p
 * one, from a cache that thought they were the same thing.
 */
class RenderRoutes(
    private val ctx: LanContext,
    private val renderer: FrameRenderer?,
) {
    companion object {
        /** 24 frames is enough to hold a month at a few panel sizes. */
        const val MAX_CACHED = 24

        const val PNG = "image/png"
        /** RLE is a byte stream with its own header, not an image format. */
        const val RLE = "application/vnd.monthbird.rle"
    }

    /** Access-order map: the eldest entry is the least recently requested. */
    private val cache = object : LinkedHashMap<String, RenderedFrame>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RenderedFrame>) =
            size > MAX_CACHED
    }

    fun render(params: Map<String, String>): LanResponse {
        val frames = renderer ?: return Wire.error(
            LanResponse.INTERNAL_ERROR,
            "this host has no renderer",
            protobuf = ctx.wantsProtobuf(),
        )

        // Defaults come from the renderer's own panel, not from a constant: a
        // controller that omits w/h wants the panel it is looking at. A host
        // with no panel of its own (a container) must be asked explicitly.
        val defaultSize = frames.defaultSize
        val widthPx = params["w"]?.toIntOrNull() ?: defaultSize?.first
            ?: return bad("missing w (this hub has no default panel size)")
        val heightPx = params["h"]?.toIntOrNull() ?: defaultSize?.second
            ?: return bad("missing h (this hub has no default panel size)")
        RenderLimits.validate(widthPx, heightPx)?.let { return failure(it) }

        val format = params["format"]?.lowercase() ?: "png"
        if (format !in RenderLimits.FORMATS) {
            return bad("unknown format '$format'; this hub emits ${frames.formats.sorted()}")
        }
        if (format !in frames.formats) {
            return bad("format '$format' not supported by this hub; it emits ${frames.formats.sorted()}")
        }

        val palette = params["palette"]?.lowercase()?.takeIf { it.isNotBlank() }
        if (!frames.supports(palette)) {
            return bad("palette '$palette' not supported by this hub")
        }

        // Look up with a provisional key first: the content key only becomes
        // known after rendering, so check the cheapest possible identity (size,
        // palette, format, revision) before spending a render on it.
        val provisional = "${ctx.revision()}|$widthPx,$heightPx|${palette ?: "rgb"}|$format"
        synchronized(cache) { cache[provisional] }?.let { return serve(it) }

        val result = frames.render(widthPx, heightPx, palette, format)
        val frame = when (result) {
            is com.monthbird.app.hub.render.FrameOutcome.Failed -> return failure(result.reason)
            is com.monthbird.app.hub.render.FrameOutcome.Ok -> result.frame
        }

        // The definitive key includes the renderer's content key, so a month
        // change, a selection change or a layout change invalidates it even
        // when the revision has not moved.
        val key = "$provisional|${frame.contentKey}"
        synchronized(cache) {
            cache[key] = frame
            // Keep the provisional alias so repeated identical requests skip the
            // render call itself; both entries share one byte array.
            cache[provisional] = frame
        }
        return serve(frame)
    }

    private fun serve(frame: RenderedFrame): LanResponse = LanResponse(
        status = LanResponse.OK,
        body = frame.bytes,
        contentType = frame.contentType,
        headers = mapOf(
            // A frame is a pure function of (state, size, palette, format), so
            // a thin client may keep it until the revision changes.
            "Cache-Control" to "private, max-age=0, must-revalidate",
            "ETag" to "\"${frame.contentKey.hashCode().toUInt().toString(16)}\"",
        ),
    )

    private fun bad(reason: String) = Wire.error(
        LanResponse.BAD_REQUEST,
        reason,
        protobuf = ctx.wantsProtobuf(),
    )

    private fun failure(reason: RenderFailure): LanResponse = when (reason) {
        is RenderFailure.BadRequest -> bad(reason.reason)
        is RenderFailure.Unavailable -> Wire.error(
            LanResponse.INTERNAL_ERROR,
            reason.reason,
            protobuf = ctx.wantsProtobuf(),
        )
    }
}
