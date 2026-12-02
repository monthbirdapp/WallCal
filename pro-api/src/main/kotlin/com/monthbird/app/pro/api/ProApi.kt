package com.monthbird.app.pro.api

/**
 * What the open app may know about a paid module.
 *
 * Implementations live in the closed `com.monthbird:pro` artifact, which is
 * loaded through [java.util.ServiceLoader] only in the `play` channel. When the
 * artifact is absent the app falls back to its free behaviour and hides every
 * Pro entry point, so this module must stay free of Android types.
 */
interface LicenseRepository {
    /** True when the current install is entitled to Pro features. */
    val isPro: Boolean
}

/** One entry point per closed feature set; the app only sees this interface. */
interface ProModule {
    /** Stable identifier, useful for logs and diagnostics. */
    val id: String

    fun licenseRepository(): LicenseRepository

    /**
     * Fabric client (EasyTier in Pro), or null when this build does not ship
     * one. The open app can still reach a wall through a user-run tunnel; it
     * just has no embedded client to start.
     */
    fun tunnelProvider(): TunnelProvider? = null
}

/**
 * Transport-shaped seam for the closed fabric client. The open app only asks
 * for a local endpoint; it never sees EasyTier types, keys or configuration
 * beyond what the user typed.
 */
interface TunnelProvider {
    fun state(): TunnelState

    /** Idempotent; starts or rejoins the group. */
    fun start(config: TunnelConfig)

    fun stop()

    /**
     * Local `host:port` that reaches one wall, or null while the fabric is not
     * ready or the wall is not a member. The app probes LAN first and falls
     * back to this endpoint.
     */
    fun endpointFor(unitId: String): String?
}

enum class TunnelState { STOPPED, STARTING, RUNNING, ERROR }

data class TunnelConfig(
    /** Group name plus secret, the fabric credential; never the pairing key. */
    val group: String,
    val secret: String,
    /** This device's hostname inside the fabric. */
    val selfHostname: String,
    /** User-supplied shared node / relay, e.g. `tcp://relay.example:11010`. */
    val peer: String? = null,
    /** Optional static virtual address; null lets the fabric allocate one. */
    val ipv4: String? = null,
)
