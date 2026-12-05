package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.data.ReminderScheduler
import com.monthbird.app.data.RevisionJournal
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.lan.HubRequestHandler
import com.monthbird.app.hub.lan.LanContext
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import java.io.IOException

/**
 * The Android host of the hub: a NanoHTTPD adapter around [HubRequestHandler].
 *
 * All the security and routing lives in `:hub`; this class only moves bytes
 * between NanoHTTPD and that handler, so a headless process serves exactly the
 * same behaviour.
 */
class ControlServer(
    private val context: Context,
    private val appScope: CoroutineScope,
    port: Int = DEFAULT_PORT,
) : NanoHTTPD(port) {

    companion object {
        const val DEFAULT_PORT = 8734

        /**
         * The running server, so the wall's own settings page can configure the
         * parent it is serving with.
         *
         * The page and `/relay` must drive the *same* link: a settings page that
         * built its own would store the parent and leave the serving handler on
         * the old one, which is the half-applied state the binder exists to
         * prevent. Null when this device is not serving (a phone controller).
         */
        @Volatile
        var current: ControlServer? = null
            internal set

        /** Maps a hub status code onto NanoHTTPD's enum. */
        private fun statusOf(code: Int): Response.Status =
            Response.Status.entries.firstOrNull { it.requestStatus == code }
                ?: Response.Status.OK
    }

    private val settings = SettingsStore.get(context)

    /**
     * The parent link, restored from the store and re-pointed by `/relay`.
     *
     * Built here rather than inside the handler because the *running* handler
     * must be the one a `/relay` write configures: restoring the parent into a
     * fresh client and leaving the serving handler on the old one would make the
     * entry point's own success reply describe a process that is not serving.
     */
    val relay = com.monthbird.app.hub.relay.RelayLink {
        SettingsStore.get(context).identity()
    }.also { link ->
        kotlinx.coroutines.runBlocking {
            val address = settings.relayParentFlow.first()
            if (address.isNotBlank()) {
                link.configure(
                    address = address,
                    signKey = settings.relayParentSignKeyFlow.first(),
                    sealKey = settings.relayParentSealKeyFlow.first(),
                )
            }
        }
    }

    /**
     * The hub's fan-out of display changes, shared with `/stream`.
     *
     * One instance for the whole server: subscribers hang off it, and the wall
     * publishes to it through [com.monthbird.app.ui.WallSnapshot.listener].
     */
    private val scenes = com.monthbird.app.hub.lan.SceneBus()

    private val handler = HubRequestHandler(
        LanContext(
            store = AndroidHubStore(context, settings),
            feeds = AndroidFeedSource(context),
            media = AndroidMediaStore(context),
            host = AndroidHostInfo(context),
            journal = AndroidRevisionJournal(RevisionJournal.get(context)),
            appScope = appScope,
            onRemindersChanged = { ReminderScheduler.reschedule(context) },
            // GET /render draws this app's own month grid offscreen, so a remote
            // panel receives the wall's real frame rather than a second
            // implementation of it.
            renderer = AndroidFrameRenderer(context),
            // /tap replays a remote touch through the same view tree, so the
            // 48dp padding and press feedback apply without a second hit test.
            touch = AndroidTouchInjector(context),
            // A display with a JPEG decoder but no H.264 gets the clip as
            // frames from here. Same files as the local screensaver, so the
            // remote screen and the wall show the same slideshow.
            frames = AndroidFrameSource(context),
            scenes = scenes,
            relay = relay,
        ),
        port,
    )

    init {
        // The wall tells the hub when its display changes; `/stream` carries
        // that to remote screens so they redraw on the event rather than on a
        // timer. Set once here: it is a property of the running server, not of
        // any request.
        com.monthbird.app.ui.WallSnapshot.listener = { scene -> scenes.publish(scene) }
    }

    @Throws(IOException::class)
    fun startServing() {
        setAsyncRunner(connectionRunner)
        start(SOCKET_READ_TIMEOUT, false)
        current = this
    }

    /**
     * Turns off Nagle's algorithm on every accepted connection.
     *
     * NanoHTTPD writes the status line and headers, then the body, as separate
     * writes and never sets `TCP_NODELAY`, so the second write can sit in the
     * kernel waiting for the peer to acknowledge the first. Setting it costs
     * nothing and removes one class of stall where a response is a few KB.
     */
    override fun createClientHandler(
        finalAccept: java.net.Socket,
        inputStream: java.io.InputStream,
    ): ClientHandler {
        runCatching { finalAccept.tcpNoDelay = true }
        return super.createClientHandler(finalAccept, inputStream)
    }

    /**
     * Runs each connection on a reused thread instead of a fresh one.
     *
     * NanoHTTPD's default runner calls `new Thread(...)` for every accepted
     * socket. On the low-end reference panel that is tens of milliseconds of
     * thread creation *before* the request is read — a cost no amount of
     * profiling inside `serve()` will show, because it happens before `serve()`
     * is ever called. Measured: `serve()` itself spent 8–20 ms on a cached
     * frame while the client waited 40–70 ms for the first byte, and the second
     * request on the same connection was instant. A browser opens four to six
     * connections and then reconnects, so this was paid repeatedly.
     *
     * A small fixed pool is the right shape here: the hub is not a public web
     * server, connections are few and long-lived, and unbounded threads on a
     * 1 GB panel are a worse failure than a queued request.
     */
    private val connectionPool = java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
        Thread(r, "monthbird-lan").apply { isDaemon = true }
    }

    private val connectionRunner = object : AsyncRunner {
        override fun exec(clientHandler: ClientHandler) {
            runCatching { connectionPool.execute(clientHandler) }
        }

        override fun closed(clientHandler: ClientHandler) { /* nothing to release */ }

        override fun closeAll() {
            connectionPool.shutdownNow()
        }
    }

    /**
     * The bound port.
     *
     * Not always [DEFAULT_PORT]: constructing with port 0 asks the OS for a free
     * one, which is what a test must do on a device whose wall is already
     * serving 8734.
     */
    val boundPort: Int get() = listeningPort

    override fun serve(session: IHTTPSession): Response {
        val rawBody = if (session.method == Method.POST) readRequestBytes(session) else ByteArray(0)
        val headers = session.headers.mapValues { it.value }
        val result = handler.handle(
            method = session.method.name,
            pathRaw = session.uri,
            headers = headers,
            rawBody = rawBody,
            params = session.parameters.mapValues { it.value.first() },
        )
        // A stream has no length. Chunked encoding is what HTTP offers for that,
        // and NanoHTTPD will emit the chunk framing itself — a fixed-length
        // response around an endless body would just hang the client after the
        // first chunk's worth of bytes.
        val stream = result.stream
        val response = if (stream != null) {
            newChunkedResponse(statusOf(result.status), result.contentType, stream)
        } else {
            newFixedLengthResponse(
                statusOf(result.status),
                result.contentType,
                result.body.inputStream(),
                result.body.size.toLong(),
            )
        }
        result.headers.forEach { (k, v) ->
            // NanoHTTPD already writes Content-Type and Content-Length from the
            // arguments above. Adding the handler's copies produces duplicate
            // headers on the wire, which is at best noise and at worst a reason
            // for a strict client to reject the response. A chunked response has
            // no Content-Length at all, so only Content-Type is filtered there.
            if (!k.equals("Content-Type", ignoreCase = true) &&
                (stream != null || !k.equals("Content-Length", ignoreCase = true))
            ) {
                response.addHeader(k, v)
            }
        }
        return response
    }

    /**
     * Reads exactly Content-Length bytes: readBytes() waits for EOF, which
     * never arrives on a keep-alive connection.
     */
    private fun readRequestBytes(session: IHTTPSession): ByteArray {
        val declared = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (declared <= 0L) return ByteArray(0)
        if (declared > HubRequestHandler.MAX_BODY_BYTES) throw IOException("body too large")
        val bytes = ByteArray(declared.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = session.inputStream.read(bytes, read, bytes.size - read)
            if (n < 0) break
            read += n
        }
        if (read != bytes.size) throw IOException("incomplete body")
        return bytes
    }
}
