package app.wlanheatmap.wifi

import android.content.Context
import android.net.wifi.WifiManager

data class WifiReading(val rssiDbm: Int, val linkSpeedMbps: Int, val ssid: String?)

/** Liest Signalstärke und Linkgeschwindigkeit des aktuell verbundenen WLANs. */
class WifiSampler(context: Context) {
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    @Suppress("DEPRECATION")
    fun read(): WifiReading? {
        val info = wifiManager.connectionInfo ?: return null
        val rssi = info.rssi
        if (rssi <= -127 || rssi > 0) return null
        val ssid = info.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        return WifiReading(rssi, info.linkSpeed, ssid)
    }
}
