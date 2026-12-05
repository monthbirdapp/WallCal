package com.monthbird.app.hub.host

import com.monthbird.app.hub.lan.HandledResponse
import com.monthbird.app.hub.lan.HubRequestHandler
import com.monthbird.app.hub.lan.LanContext
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * A hub with no UI: the same routes, the same wire format, no Android.
 *
 * This is what makes "the wall is a role, not a device" true in code. Run it on
 * a NAS or an always-on box, pair phones through the identical `/pair`
 * handshake, and the wall (or any display) is just another caller reading
 * `/occurrences`.
 *
 * Uses only the JDK's own HTTP server, so the headless binary has no dependency
 * the app does not already carry.
 */
class HeadlessHub(
    private val dir: File,
    private val port: Int = 8734,
    private val hostInfo: HostInfoDefaults = HostInfoDefaults(),
) {
    private val scope = SupervisorJob() + Dispatchers.Default
    private val appScope = CoroutineScope(scope)

    val store: FileHubStore = FileHubStore(dir)
    val journal: FileJournalStore = FileJournalStore(dir)
    private val handler: HubRequestHandler

    private var server: HttpServer? = null

    /** The port actually bound; differs from [port] only when 0 was asked. */
    var boundPort: Int = port
        private set

    init {
        // A stored parent is applied at start-up, through the same link that
        // `/relay` later reconfigures. Restoring it here rather than building a
        // one-shot client means a headless box and the wall app reach their
        // parent by exactly one code path, and a hub re-pointed at runtime keeps
        // working across a restart with no extra bookkeeping.
        val relay = com.monthbird.app.hub.relay.RelayLink { store.identity() }
        runBlocking {
            val parent = store.relayParentFlow.first()
            if (parent.isNotBlank()) {
                relay.configure(
                    address = parent,
                    signKey = store.relayParentSignKeyFlow.first(),
                    sealKey = store.relayParentSealKeyFlow.first(),
                )
            }
        }

        val context = LanContext(
            store = store,
            feeds = EmptyFeedSource(),
            media = FileMediaStore(File(dir, "screensaver")),
            host = hostInfo,
            journal = journal,
            appScope = appScope,
            relay = relay,
        )
        handler = HubRequestHandler(context, port)
    }

    /** Binds and starts accepting requests; call [stop] to release the port. */
    fun start(): HeadlessHub {
        val http = HttpServer.create(InetSocketAddress(port), 0)
        http.executor = Executors.newFixedThreadPool(4)
        http.createContext("/") { exchange -> exchange.handleWith(handler) }
        http.start()
        server = http
        boundPort = http.address.port
        return this
    }

    fun stop() {
        server?.stop(0)
        server = null
        appScope.cancel()
    }

    /** Opaque handles in one object so `main` can construct the whole hub. */
    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            val dir = File(args.firstOrNull { !it.startsWith("-") } ?: "hub-data")
            val port = args.getOrNull(1)?.toIntOrNull() ?: 8734
            dir.mkdirs()
            val hub = HeadlessHub(dir, port).start()
            println("monthbird hub on http://0.0.0.0:$port, data in ${dir.absolutePath}")

            // A box with no screen still has to be pairable, or a sub-hub can
            // never be pointed at it: the only way to join is a code, and a
            // headless hub that prints none is a hub nothing can join. Printed
            // to stdout rather than kept in a file, because the console this
            // process was started from is the only thing a person setting it up
            // is looking at.
            //
            // The LAN address is discovered rather than hard-coded to
            // 127.0.0.1: a sub-hub in the same house has to reach this one over
            // the network, and a loopback address in a QR code is a code that
            // works only on the machine that generated it.
            val lan = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
                    ?.hostAddress
            }.getOrNull() ?: "127.0.0.1"
            val code = kotlinx.coroutines.runBlocking {
                val public = hub.store.identity().publicIdentity()
                com.monthbird.app.pairing.PairingPayload(
                    unitId = hub.store.unitId(),
                    host = lan,
                    port = hub.boundPort,
                    wallSignKey = public.signKey,
                    wallSealKey = public.sealKey,
                    secret = hub.store.pairingSecret(),
                ).encode()
            }
            println("pairing code (single use, expires in 10 min):")
            println(code)

            // Press Enter for a fresh code.
            //
            // A pairing code is single-use by design, so a box with no screen
            // would otherwise be joinable exactly once per boot — and the second
            // device in a house is the normal case, not the exception. A daemon
            // thread rather than a loop in this method so the hub keeps serving
            // while it waits.
            Thread {
                val reader = System.`in`.bufferedReader()
                while (true) {
                    runCatching { reader.readLine() }.getOrNull() ?: break
                    val fresh = runCatching {
                        kotlinx.coroutines.runBlocking {
                            val public = hub.store.identity().publicIdentity()
                            com.monthbird.app.pairing.PairingPayload(
                                unitId = hub.store.unitId(),
                                host = lan,
                                port = hub.boundPort,
                                wallSignKey = public.signKey,
                                wallSealKey = public.sealKey,
                                secret = hub.store.rotatePairingSecret(),
                            ).encode()
                        }
                    }.getOrNull() ?: continue
                    println("pairing code (single use, expires in 10 min):")
                    println(fresh)
                }
            }.apply { isDaemon = true }.start()

            Runtime.getRuntime().addShutdownHook(Thread { hub.stop() })
        }
    }
}

/**
 * Reads the body as declared by Content-Length.
 *
 * Same rule as the Android transport: read the whole body or a keep-alive
 * connection mis-parses the next request.
 */
private fun HttpExchange.handleWith(handler: HubRequestHandler) {
    try {
        val declared = requestHeaders.getFirst("Content-Length")?.toLongOrNull() ?: 0L
        val body = if (declared > 0L) {
            if (declared > HubRequestHandler.MAX_BODY_BYTES) {
                respond(
                    HandledResponse(
                        413,
                        """{"error":"body too large"}""".toByteArray(Charsets.UTF_8),
                        "application/json",
                        emptyMap(),
                    )
                )
                return
            }
            requestBody.readNBytes(declared.toInt())
        } else {
            ByteArray(0)
        }
        val headers = requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.first() }
        val path = requestURI.path.ifEmpty { "/" }
        val params = requestURI.rawQuery
            ?.split('&')
            ?.mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else pair.substring(0, idx).decode() to pair.substring(idx + 1).decode()
            }
            ?.toMap()
            ?: emptyMap()
        val result = handler.handle(requestMethod, path, headers, body, params)
        respond(result)
    } catch (e: Exception) {
        respond(
            HandledResponse(
                500,
                """{"error":${quote(e.message ?: "internal error")}}""".toByteArray(Charsets.UTF_8),
                "application/json",
                emptyMap(),
            )
        )
    } finally {
        close()
    }
}

private fun HttpExchange.respond(result: HandledResponse) {
    val bytes = result.body
    // The handler already set Content-Type in result.headers; setting it twice
    // would make JDK HttpServer throw on duplicate keys.
    result.headers.forEach { (k, v) -> responseHeaders.set(k, v) }
    if (requestMethod == "HEAD") {
        sendResponseHeaders(result.status, -1)
        return
    }
    sendResponseHeaders(result.status, bytes.size.toLong())
    responseBody.write(bytes)
}

private fun String.decode(): String =
    java.net.URLDecoder.decode(this, Charsets.UTF_8)

private fun quote(raw: String): String =
    org.json.JSONObject.quote(raw)

/** A headless box has no panel; these are the defaults the wall reports. */
class HostInfoDefaults(
    override val panelWidthDp: Int = 1280,
    override val panelHeightDp: Int = 800,
    override val defaultBrightness: Int = 80,
) : com.monthbird.app.hub.lan.HostInfo {
    override val bootTimeMillis: Long = System.currentTimeMillis()
}
