package com.damon.wifiaudit.scan

import android.net.wifi.ScanResult
import com.damon.wifiaudit.ble.BleDeviceInfo
import com.damon.wifiaudit.ble.TargetClassifier
import com.damon.wifiaudit.data.BleSighting
import com.damon.wifiaudit.data.LocationFix
import com.damon.wifiaudit.data.WardrivingRepository
import com.damon.wifiaudit.data.WifiSighting
import com.damon.wifiaudit.vendor.DeviceModelLookup
import com.damon.wifiaudit.vendor.OuiVendorLookup

class ScanCycleCoordinator(
    val repository: WardrivingRepository
) {
    suspend fun commitCycle(
        sessionId: Long,
        latitude: Double,
        longitude: Double,
        altitude: Double,
        wifiResults: List<ScanResult>,
        bleResults: List<BleDeviceInfo>
    ) {
        val location = LocationFix(
            sessionId = sessionId,
            latitude = latitude,
            longitude = longitude,
            altitude = altitude,
            timestamp = System.currentTimeMillis()
        )

        val wifiSightings = wifiResults.map { r ->
            WifiSighting(
                locationId = 0,
                ssid = r.SSID.ifBlank { "<hidden>" },
                bssid = r.BSSID,
                rssi = r.level,
                frequency = r.frequency,
                encryption = parseEncryption(r.capabilities),
                deviceModel = DeviceModelLookup.identify(r)
            )
        }

        val bleSightings = bleResults.map { d ->
            val identifiedModel = DeviceModelLookup.identify(d)
            BleSighting(
                locationId = 0,
                macAddress = d.macAddress,
                deviceName = d.deviceName ?: identifiedModel,
                rssi = d.rssi,
                txPower = d.txPowerLevel,
                proximityUuid = d.iBeaconUuid,
                iBeaconMajor = d.iBeaconMajor,
                iBeaconMinor = d.iBeaconMinor,
                deviceModel = identifiedModel,
                scanRecord = d.rawBytes
            )
        }

        repository.recordFix(location, wifiSightings, bleSightings)

        saveTargets(wifiResults, bleResults, latitude, longitude)
    }

    /**
     * Persists targets from a scan without a usable GPS fix. Surveillance
     * devices are worth recording indoors, where no location is available —
     * the target row simply carries no coordinates.
     */
    suspend fun commitTargetsOnly(
        wifiResults: List<ScanResult>,
        bleResults: List<BleDeviceInfo>
    ) {
        saveTargets(wifiResults, bleResults, null, null)
    }

    private suspend fun saveTargets(
        wifiResults: List<ScanResult>,
        bleResults: List<BleDeviceInfo>,
        latitude: Double?,
        longitude: Double?
    ) {
        wifiResults.forEach { r ->
            val vendor = OuiVendorLookup.lookup(r.BSSID)
            val classification = TargetClassifier.classifyWifi(r.SSID, vendor) ?: return@forEach
            repository.processAndSaveTargetDevice(
                macAddress = r.BSSID.uppercase(),
                deviceName = classification.label,
                category = classification.category,
                rssi = r.level,
                latitude = latitude,
                longitude = longitude,
                vendor = vendor,
                source = "WIFI"
            )
        }

        bleResults.forEach { d ->
            val classification = TargetClassifier.classify(d) ?: return@forEach
            repository.processAndSaveTargetDevice(
                macAddress = d.macAddress.uppercase(),
                deviceName = classification.label,
                category = classification.category,
                rssi = d.rssi,
                latitude = latitude,
                longitude = longitude,
                vendor = classification.vendor ?: d.vendorName,
                source = "BLE"
            )
        }
    }

    private fun parseEncryption(capabilities: String): String = when {
        capabilities.contains("WPA3") -> "WPA3"
        capabilities.contains("WPA2") -> "WPA2"
        capabilities.contains("WPA") -> "WPA"
        capabilities.contains("WEP") -> "WEP"
        capabilities.contains("ESS") && !capabilities.contains("WPA") -> "OPEN"
        else -> "UNKNOWN"
    }
}
