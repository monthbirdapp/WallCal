package com.monthbird.app.data

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a wall can honestly say about its own connectivity.
 *
 * Frame hardware has no system status bar, so the app has to draw this itself.
 * Three deliberate limits keep it permission-cheap and truthful:
 *
 *  - **No SSID.** Reading the network name needs `ACCESS_FINE_LOCATION` on
 *    Android 8.1+, because it can be used to locate the device. A wall does
 *    not need the name to be useful, only whether it is connected, so the
 *    name is never read and the location permission is never requested.
 *  - **No signal strength.** RSSI is likewise location-adjacent and varies by
 *    vendor; "connected / not connected" is what a user acts on.
 *  - **Bluetooth reports the adapter, not pairings.** `BLUETOOTH_CONNECT` is a
 *    runtime permission on Android 12+; asking for it to show "off/on" would
 *    be a poor trade, so only the toggle state is read, and only when the
 *    permission is already held or the API does not require it.
 *
 * Everything here is read-only observation. Nothing writes system state, so
 * none of it needs a privileged signature.
 */
object Connectivity {

    /** Connectivity as the wall shows it: enough to answer "is anything wrong?" */
    data class State(
        /** A network is up and reports internet capability. */
        val online: Boolean = false,
        /** The active network is Wi-Fi (as opposed to ethernet or cellular). */
        val wifi: Boolean = false,
        /** Bluetooth radio is on; false when unknown or unpermitted. */
        val bluetooth: Boolean = false,
        /** Bluetooth state could not be read (permission or missing radio). */
        val bluetoothUnknown: Boolean = true,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var registered: ConnectivityManager.NetworkCallback? = null

    /**
     * Starts observing. Idempotent; call from the wall's composition and
     * [stop] when it leaves. Deliberately not a lifecycle-aware singleton with
     * its own scope: the wall process lives for months, and a leaked callback
     * would keep the radio awake for no one.
     */
    fun start(context: Context) {
        if (registered != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val app = context.applicationContext

        fun snapshot(): State = readNow(app)

        // Seed immediately so the first frame is not blank, then let the
        // callback correct it: a registration deliverable can be a second late.
        _state.value = snapshot()

        val callback = object : ConnectivityManager.NetworkCallback() {
            // Every one of these changes what the icon should say, and the
            // wall re-reads the whole state rather than patching a flag — the
            // set is small and a partial update is how icons drift.
            override fun onAvailable(network: Network) {
                _state.value = snapshot()
            }

            override fun onLost(network: Network) {
                _state.value = snapshot()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                _state.value = snapshot()
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { registered = callback }
    }

    fun stop(context: Context) {
        val callback = registered ?: return
        registered = null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(callback) }
    }

    /**
     * Connectivity right now, without the observer.
     *
     * [state] is fed by a callback that only runs once something has called
     * [start] — normally the status bar. The self-check can be opened on a page
     * where the status bar has never been composed, and reading the stale
     * default there reported a connected panel as offline. A diagnostic that
     * asks "is there a network" must ask the system, not a cache that may never
     * have been filled.
     */
    fun readNow(context: Context): State {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return State()
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val bt = bluetoothOn(context.applicationContext)
        return State(online = online, wifi = wifi, bluetooth = bt ?: false, bluetoothUnknown = bt == null)
    }

    /**
     * Adapter state, or null when it cannot be read.
     *
     * Android 12 made `isEnabled` require `BLUETOOTH_CONNECT`, so the call is
     * guarded rather than allowed to throw: a wall showing a stale Bluetooth
     * icon is better than one that crashes on launch.
     */
    private fun bluetoothOn(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_CONNECT,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return runCatching {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter?.isEnabled ?: false
        }.getOrNull()
    }
}
