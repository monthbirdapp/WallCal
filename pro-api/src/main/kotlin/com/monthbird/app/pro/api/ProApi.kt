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
}
