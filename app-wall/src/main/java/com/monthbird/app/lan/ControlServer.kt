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

        /** Maps a hub status code onto NanoHTTPD's enum. */
        private fun statusOf(code: Int): Response.Status =
            Response.Status.entries.firstOrNull { it.requestStatus == code }
                ?: Response.Status.OK
    }

    private val settings = SettingsStore.get(context)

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
        ),
        port,
    )

    @Throws(IOException::class)
    fun startServing() {
        start(SOCKET_READ_TIMEOUT, false)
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
        val response = newFixedLengthResponse(
            statusOf(result.status),
            result.contentType,
            result.body.inputStream(),
            result.body.size.toLong(),
        )
        result.headers.forEach { (k, v) ->
            // NanoHTTPD already writes Content-Type and Content-Length from the
            // arguments above. Adding the handler's copies produces duplicate
            // headers on the wire, which is at best noise and at worst a reason
            // for a strict client to reject the response.
            if (!k.equals("Content-Type", ignoreCase = true) &&
                !k.equals("Content-Length", ignoreCase = true)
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
