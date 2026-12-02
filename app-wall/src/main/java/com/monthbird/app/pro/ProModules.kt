package com.monthbird.app.pro

import com.monthbird.app.pro.api.LicenseRepository
import com.monthbird.app.pro.api.ProModule
import com.monthbird.app.pro.api.TunnelProvider
import java.util.ServiceLoader

/**
 * The only place the open app touches the closed Pro artifact — and even here
 * it only sees interfaces from `:pro-api`.
 *
 * The `play` build loads an implementation through META-INF/services when
 * `com.monthbird:pro` is on the classpath. Every other build (and `play`
 * without the artifact) gets [NoProModule], so Pro entry points stay hidden
 * and the free app keeps working.
 */
object ProModules {
    val module: ProModule? by lazy {
        runCatching {
            ServiceLoader.load(ProModule::class.java, ProModule::class.java.classLoader)
                .firstOrNull()
        }.getOrNull()
    }

    val available: Boolean get() = module != null

    val license: LicenseRepository by lazy {
        module?.licenseRepository() ?: NoProModule.licenseRepository()
    }

    /**
     * Embedded fabric client, when this build ships one. Null in the open
     * build: the controller then only offers LAN and manual endpoints.
     */
    val tunnel: TunnelProvider? get() = module?.tunnelProvider()
}

private object NoProModule {
    fun licenseRepository(): LicenseRepository = object : LicenseRepository {
        // No Pro artifact: nothing is entitled, and no Pro code exists to use.
        override val isPro: Boolean = false
    }
}
