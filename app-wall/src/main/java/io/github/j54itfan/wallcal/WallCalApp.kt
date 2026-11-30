package io.github.monthbirdapp.wallcal

import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.monthbirdapp.wallcal.data.RefreshWorker
import io.github.monthbirdapp.wallcal.lan.ControlServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.TimeUnit

class WallCalApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var nsdManager: NsdManager

    override fun onCreate() {
        super.onCreate()
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(6, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "feed-refresh",
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )

        startLanControl()
    }

    /** Brings up the LAN control API and advertises it over mDNS. */
    private fun startLanControl() {
        val server = ControlServer(this, appScope)
        runCatching { server.startServing() }
            .onFailure { android.util.Log.w("WallCal", "control server failed to start", it); return }

        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply {
            serviceName = "WallCal"
            serviceType = SERVICE_TYPE
            setPort(ControlServer.DEFAULT_PORT)
        }
        nsdManager.registerService(
            info,
            NsdManager.PROTOCOL_DNS_SD,
            object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            },
        )
    }

    companion object {
        const val SERVICE_TYPE = "_wallcal._tcp."
    }
}
