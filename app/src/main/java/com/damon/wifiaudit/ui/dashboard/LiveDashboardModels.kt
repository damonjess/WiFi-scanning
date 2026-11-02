package com.damon.wifiaudit.ui.dashboard

data class NearbyWifi(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val channel: Int,
    val security: String
)

data class SignalSample(val timestampMillis: Long, val rssi: Int)

data class LiveDashboardState(
    val connected: Boolean = false,
    val validatedInternet: Boolean = false,
    val ssid: String? = null,
    val bssid: String? = null,
    val rssi: Int? = null,
    val frequencyMhz: Int? = null,
    val channel: Int? = null,
    val linkSpeedMbps: Int? = null,
    val rxLinkSpeedMbps: Int? = null,
    val txLinkSpeedMbps: Int? = null,
    val ipAddress: String? = null,
    val gateway: String? = null,
    val dnsServers: List<String> = emptyList(),
    val downstreamMbps: Double = 0.0,
    val upstreamMbps: Double = 0.0,
    val nearby: List<NearbyWifi> = emptyList(),
    val signalHistory: List<SignalSample> = emptyList(),
    val lastUpdatedMillis: Long? = null,
    val error: String? = null
)
