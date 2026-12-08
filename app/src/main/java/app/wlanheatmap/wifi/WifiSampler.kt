package app.wlanheatmap.wifi

import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.location.LocationManagerCompat

data class WifiReading(val rssiDbm: Int, val linkSpeedMbps: Int, val ssid: String?)

/**
 * Liest Signalstärke und Linkgeschwindigkeit des verbundenen WLANs.
 * Ab Android 12 über einen NetworkCallback (der alte WifiManager-Weg liefert dort oft nur
 * Platzhalterwerte), sonst über WifiManager.connectionInfo.
 */
class WifiSampler(context: Context) {
    private val app = context.applicationContext
    private val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val location = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    @Volatile
    private var latest: WifiInfo? = null

    private val callback: ConnectivityManager.NetworkCallback? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    (caps.transportInfo as? WifiInfo)?.let { latest = it }
                }

                override fun onLost(network: Network) {
                    latest = null
                }
            }
        } else {
            null
        }

    init {
        callback?.let {
            runCatching {
                connectivity.registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                    it,
                )
            }
        }
    }

    fun close() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
    }

    @Suppress("DEPRECATION")
    fun read(): WifiReading? {
        val info = latest ?: wifiManager.connectionInfo ?: return null
        val rssi = info.rssi
        if (rssi <= -127 || rssi >= 0) return null
        val ssid = info.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        return WifiReading(rssi, info.linkSpeed, ssid)
    }

    /** Warum gerade kein Messwert kommt – für die Anzeige im Scan-Tab. */
    fun problem(): String = when {
        !wifiManager.isWifiEnabled -> "WLAN ist ausgeschaltet"
        !LocationManagerCompat.isLocationEnabled(location) ->
            "Standort ist aus – Android liefert dann keine WLAN-Werte"
        else -> "Nicht mit einem WLAN verbunden"
    }
}
