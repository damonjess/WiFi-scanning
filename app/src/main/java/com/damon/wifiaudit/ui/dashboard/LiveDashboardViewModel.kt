package com.damon.wifiaudit.ui.dashboard

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import kotlin.math.round

class LiveDashboardViewModel(app: Application) : AndroidViewModel(app) {
    private val context = app.applicationContext
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val _state = MutableStateFlow(LiveDashboardState())
    val state: StateFlow<LiveDashboardState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            var previousRx = TrafficStats.getTotalRxBytes()
            var previousTx = TrafficStats.getTotalTxBytes()
            var previousAt = System.nanoTime()
            while (isActive) {
                val now = System.nanoTime()
                val rx = TrafficStats.getTotalRxBytes()
                val tx = TrafficStats.getTotalTxBytes()
                val seconds = (now - previousAt) / 1_000_000_000.0
                val down = if (previousRx >= 0 && rx >= previousRx && seconds > 0) (rx - previousRx) * 8.0 / seconds / 1_000_000.0 else 0.0
                val up = if (previousTx >= 0 && tx >= previousTx && seconds > 0) (tx - previousTx) * 8.0 / seconds / 1_000_000.0 else 0.0
                previousRx = rx; previousTx = tx; previousAt = now
                refresh(down, up)
                delay(1_000)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun refresh(down: Double, up: Double) {
        val network = connectivity.activeNetwork
        val caps = network?.let(connectivity::getNetworkCapabilities)
        val lp = network?.let(connectivity::getLinkProperties)
        val info = caps?.transportInfo as? WifiInfo
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val rssi = info?.rssi?.takeUnless { it == -127 }
        val now = System.currentTimeMillis()
        val history = if (rssi != null) (_state.value.signalHistory + SignalSample(now, rssi)).takeLast(300) else _state.value.signalHistory

        val nearby = if (hasWifiPermission()) {
            try { wifi.scanResults.map(::toNearby).sortedByDescending { it.rssi } } catch (_: SecurityException) { emptyList() }
        } else emptyList()

        _state.value = LiveDashboardState(
            connected = isWifi,
            validatedInternet = validated,
            ssid = info?.ssid?.removeSurrounding("\"")?.takeUnless { it == WifiManager.UNKNOWN_SSID },
            bssid = info?.bssid,
            rssi = rssi,
            frequencyMhz = info?.frequency?.takeIf { it > 0 },
            channel = info?.frequency?.takeIf { it > 0 }?.let(::frequencyToChannel),
            linkSpeedMbps = info?.linkSpeed?.takeIf { it >= 0 },
            rxLinkSpeedMbps = info?.rxLinkSpeedMbps?.takeIf { it >= 0 },
            txLinkSpeedMbps = info?.txLinkSpeedMbps?.takeIf { it >= 0 },
            ipAddress = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress,
            gateway = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress,
            dnsServers = lp?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty(),
            downstreamMbps = round(down * 10) / 10,
            upstreamMbps = round(up * 10) / 10,
            nearby = nearby,
            signalHistory = history,
            lastUpdatedMillis = now,
            error = if (!hasWifiPermission()) "Nearby Wi-Fi permission is required for scan results" else null
        )
    }

    private fun hasWifiPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun toNearby(result: ScanResult): NearbyWifi = NearbyWifi(
        ssid = result.SSID.ifBlank { "Hidden network" },
        bssid = result.BSSID,
        rssi = result.level,
        frequencyMhz = result.frequency,
        channel = frequencyToChannel(result.frequency),
        security = when {
            result.capabilities.contains("WPA3") || result.capabilities.contains("SAE") -> "WPA3"
            result.capabilities.contains("WPA2") -> "WPA2"
            result.capabilities.contains("WPA") -> "WPA"
            result.capabilities.contains("WEP") -> "WEP"
            else -> "Open"
        }
    )

    private fun frequencyToChannel(mhz: Int): Int = when {
        mhz == 2484 -> 14
        mhz in 2412..2472 -> (mhz - 2407) / 5
        mhz in 5000..5895 -> (mhz - 5000) / 5
        mhz in 5955..7115 -> (mhz - 5950) / 5
        else -> 0
    }
}
