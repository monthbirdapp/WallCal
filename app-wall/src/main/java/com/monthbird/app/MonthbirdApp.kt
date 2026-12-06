package com.monthbird.app

import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.monthbird.app.data.RefreshWorker
import com.monthbird.app.lan.ControlServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class MonthbirdApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The wall is normally the foreground app, but on a shared or low-RAM
     * device it can sit in the background while another app runs. Parsed feeds
     * and expanded pages are pure caches, so hand them back under pressure and
     * rebuild them when the wall is visible again.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            com.monthbird.app.data.IcsRepository.get(this).releaseCaches()
        }
    }

    private lateinit var nsdManager: NsdManager

    override fun onCreate() {
        super.onCreate()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "feed-refresh",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build(),
        )

        com.monthbird.app.data.CrashReporter.install(this)

        // Only the wall unit serves the LAN control API. Role is picked at
        // first run and stable afterwards, so a synchronous read is safe here.
        val (role, onboardingDone, language) = runCatching {
            kotlinx.coroutines.runBlocking {
                val settings = com.monthbird.app.data.SettingsStore.get(this@MonthbirdApp)
                Triple(
                    settings.roleFlow.first(),
                    settings.onboardingDoneFlow.first(),
                    settings.languageFlow.first(),
                )
            }
        }.getOrNull() ?: Triple(null, false, "")

        // Hand the synchronously-read values to the UI (COLD_START §4): the
        // first composition already knows what this device is, so the role
        // picker and the wizard cannot flash before the store answers. null
        // here means the read itself failed, and the UI falls back to holding
        // the splash until the flow emits.
        com.monthbird.app.data.PrestagedState.record(
            role.orEmpty(), onboardingDone,
        )

        // Per-app language: AppCompat persists it across restarts on API<33,
        // but re-assert here so the first frames after a crash/restart match.
        if (!language.isNullOrEmpty()) {
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags(language)
            )
        }
        if (role == ROLE_WALL) startLanControl()
        applyHomeAlias(role == ROLE_WALL)
        com.monthbird.app.data.ReminderScheduler.onAppEvent(this)
    }

    /**
     * What [onCreate] read before any UI existed. `null` until onCreate runs
     * or when the read failed — the distinction the ownership three-state
     * needs: "not read yet" must hold the splash, never show a picker.
     */
    /**
     * Called when the role is (re-)chosen mid-session: starts the LAN control
     * API if now a wall unit, no-op if already serving or still a controller.
     */
    fun ensureLanControl(wall: Boolean) {
        applyHomeAlias(wall)
        if (wall && !lanStarted) startLanControl()
        if (!wall) stopLanControl()
    }

    @Volatile
    private var lanStarted = false
    private var controlServer: ControlServer? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    /**
     * Home-screen eligibility is an activity-alias so it can be toggled at
     * runtime: wall role = eligible as desktop; controller role = hidden from
     * the home picker.
     */
    fun applyHomeAlias(wall: Boolean) {
        runCatching {
            packageManager.setComponentEnabledSetting(
                android.content.ComponentName(this, "com.monthbird.app.WallLauncherAlias"),
                if (wall) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        }
    }

    /** Brings up the LAN control API and advertises it over mDNS. */
    private fun startLanControl() {
        lanStarted = true
        val server = ControlServer(this, appScope)
        runCatching { server.startServing() }
            .onFailure {
                android.util.Log.w("Monthbird", "control server failed to start", it)
                lanStarted = false
                return
            }
        controlServer = server

        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply {
            serviceName = "Monthbird"
            serviceType = SERVICE_TYPE
            setPort(ControlServer.DEFAULT_PORT)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    /** Role switch back to controller: stop serving and stop advertising. */
    private fun stopLanControl() {
        if (!lanStarted) return
        lanStarted = false
        registrationListener?.let { runCatching { nsdManager.unregisterService(it) } }
        registrationListener = null
        runCatching { controlServer?.stop() }
        if (ControlServer.current === controlServer) ControlServer.current = null
        controlServer = null
    }

    companion object {
        const val SERVICE_TYPE = "_monthbird._tcp."
        /** Owns the calendar and serves it. */
        const val ROLE_WALL = "wall"
        /** A phone with a user identity, driving one or more walls. */
        const val ROLE_CONTROL = "control"
        /**
         * Shows a hub's calendar and owns none of it.
         *
         * The only difference from a controller is that a controller has a user
         * identity and drives several walls, while a mirror *is* the screen being
         * driven. Everything else — pairing, signing, the same protocol, the same
         * settings coming from the hub — is identical, which is why this is a role
         * rather than a second app.
         */
        const val ROLE_DISPLAY = "display"
    }
}

