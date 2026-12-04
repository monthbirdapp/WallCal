package com.monthbird.app.hub.render

/**
 * A calendar frame the host produced, ready to be served as bytes.
 *
 * Deliberately not a bitmap type: `:hub/jvmCommonMain` and `:core` must not see
 * `android.graphics.Bitmap` or `java.awt.image`, so the host hands back the
 * already-encoded document plus the identifiers a cache needs.
 */
class RenderedFrame(
    val bytes: ByteArray,
    val contentType: String,
    /**
     * Identifies everything that went into the pixels, including size, palette
     * and container: the cache key. Two requests with the same [cacheKey] must
     * produce identical bytes.
     */
    val cacheKey: String,
    /**
     * The wall's display identity, independent of size/palette/format.
     *
     * This is what a following `/tap` must quote back, and it is deliberately
     * *not* [cacheKey]: a client that fetched an 800x480 mono frame and a client
     * that fetched a 1280x800 colour frame are looking at the same moment of the
     * same wall, and a tap from either must be accepted. Folding the panel
     * parameters into the tap identity would make a display's own resolution
     * change invalidate every pending tap.
     */
    val sceneGen: String,
)

/**
 * Why the host could not render, in terms the transport can turn into a status.
 *
 * [BadRequest] is the caller's fault (impossible size, unknown format);
 * [Unavailable] means this host has no renderer at all — a headless JVM without
 * a `Graphics2D` port, or the Android app before its view tree exists.
 */
sealed interface RenderFailure {
    data class BadRequest(val reason: String) : RenderFailure
    data class Unavailable(val reason: String) : RenderFailure
}

/**
 * The outcome of one render.
 *
 * Not `kotlin.Result`: a failure here is a *typed* reason the route turns into
 * 400 vs 500, and `Result.failure` only carries `Throwable`. Making the reason
 * an exception just to fit that type would lose the distinction at the call
 * site and tempt every handler into `getOrThrow`.
 */
sealed interface FrameOutcome {
    data class Ok(val frame: RenderedFrame) : FrameOutcome
    data class Failed(val reason: RenderFailure) : FrameOutcome
}

/**
 * Renders one month for one request.
 *
 * Implemented by the host that actually owns a renderer — the Android app (an
 * offscreen `View`, which reproduces the wall's own `onDraw` pixel for pixel)
 * or a JVM host (a `Graphics2D` port with the same `MonthGridLayout` geometry).
 * The route knows only this interface, which is what keeps `GET /render`
 * transport- and platform-neutral, and why a third host can be added without
 * touching the route table.
 *
 * The implementation is called **off the request thread that must not block on
 * Android's main looper**: an offscreen `View` must be measured and drawn on the
 * main thread, so implementations are responsible for marshalling and may
 * block the calling thread. The route treats a miss as a normal response.
 */
interface FrameRenderer {

    /**
     * @param widthPx  target panel width in pixels, already resolved from
     *                 `w`/`h` query parameters or the host's own panel size
     * @param heightPx target panel height
     * @param palette  palette id from `RENDER_PLUGIN.md` §5.1, or null for the
     *                 device's own colours (RGB passthrough)
     * @param format   `png` or `rle` (see `RENDER_PLUGIN.md` §5)
     * @return the encoded frame, or the reason it cannot be produced
     */
    fun render(
        widthPx: Int,
        heightPx: Int,
        palette: String?,
        format: String,
    ): FrameOutcome

    /** Formats this host can emit, for `GET /render`'s error message. */
    val formats: Set<String>

    /**
     * The panel this host would render at when the request omits `w`/`h`.
     *
     * Null when the host has no panel of its own (a container has no screen):
     * the route then requires explicit dimensions rather than guessing, because
     * a guessed size produces a frame that looks fine and is wrong for every
     * device that asked for it.
     */
    val defaultSize: Pair<Int, Int>? get() = null

    /**
     * The wall's current display identity, or null before anything is drawn.
     *
     * Cheap and read on every `/render`, because it belongs in the cache key: a
     * day selection or a month swipe changes what the frame looks like without
     * moving the data revision, so a cache keyed on the revision alone would
     * serve the previous selection forever.
     */
    fun currentSceneGen(): String? = null

    /** True when a palette id would be honoured; RGB-only hosts return false. */
    fun supports(palette: String?): Boolean = palette == null
}

/** Shared validation, so every host rejects the same sizes and formats. */
object RenderLimits {

    /** 8192 is above every panel in the device matrix, including 4K frames. */
    const val MAX_PIXELS_PER_SIDE = 8192

    /**
     * 4096x4096 at 4 bytes is 64 MB. A 4K panel at 4K RGBA is 33 MB, so this
     * allows the largest plausible frame while refusing a request that would
     * exhaust a low-end device's heap before it is even encoded.
     */
    const val MAX_PIXEL_COUNT = 4096 * 4096

    fun validate(widthPx: Int, heightPx: Int): RenderFailure? = when {
        widthPx <= 0 || heightPx <= 0 ->
            RenderFailure.BadRequest("w and h must be positive")
        widthPx > MAX_PIXELS_PER_SIDE || heightPx > MAX_PIXELS_PER_SIDE ->
            RenderFailure.BadRequest("panel side must be <= $MAX_PIXELS_PER_SIDE")
        widthPx.toLong() * heightPx > MAX_PIXEL_COUNT ->
            RenderFailure.BadRequest("panel pixel count too large")
        else -> null
    }

    val FORMATS = setOf("png", "rle")
}
