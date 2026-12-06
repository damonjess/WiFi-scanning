package com.damon.wifiaudit.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BleScanManager(private val context: Context) {

    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // BLE tracker and spoofing detectors — shared state across scan sessions
    val trackerDetector = BleTrackerDetector()
    val spoofingDetector = BleSpoofingDetector()

    private val _devices = MutableStateFlow<Map<String, BleDeviceInfo>>(emptyMap())
    val devices: StateFlow<Map<String, BleDeviceInfo>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            upsertDevice(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { upsertDevice(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w("BleScanManager", "Scan failed with code $errorCode")
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun upsertDevice(result: ScanResult) {
        try {
            val record = result.scanRecord
            val iBeacon = IBeaconParser.parse(record)
            val decoded = BeaconDecoder.decode(record)

            val txPower = record?.txPowerLevel?.takeIf { it != Int.MIN_VALUE }
            val mac = result.device.address ?: "00:00:00:00:00:00"
            val now = System.currentTimeMillis()
            val existing = _devices.value[mac]

            val info = BleDeviceInfo(
                macAddress = mac,
                deviceName = try { record?.deviceName ?: result.device.name } catch (_: SecurityException) { null },
                rssi = result.rssi,
                txPowerLevel = txPower,
                serviceUuids = try { record?.serviceUuids?.map { it.uuid.toString() } ?: emptyList() } catch (_: Exception) { emptyList() },
                iBeaconMajor = iBeacon?.major,
                iBeaconMinor = iBeacon?.minor,
                iBeaconUuid = iBeacon?.uuid,
                beaconType = decoded?.type,
                beaconPayload = decoded?.summary,
                firstSeenMillis = existing?.firstSeenMillis ?: now,
                lastSeenMillis = now,
                manufacturerFromAdv = parseManufacturerData(record),
                rawBytes = record?.bytes,
                isConnectable = result.isConnectable
            )

            val updatedMap = _devices.value.toMutableMap().apply {
                put(info.macAddress, info)
                if (size > 500) {
                    val cutoff = System.currentTimeMillis() - 300_000L
                    entries.removeIf { it.value.lastSeenMillis < cutoff }
                }
            }
            _devices.value = updatedMap

            // Feed sighting into tracker detector
            trackerDetector.recordSighting(
                macAddress = info.macAddress,
                deviceName = info.deviceName,
                manufacturerFromAdv = info.manufacturerFromAdv,
                serviceUuids = info.serviceUuids,
                iBeaconUuid = info.iBeaconUuid,
                iBeaconMajor = info.iBeaconMajor,
                iBeaconMinor = info.iBeaconMinor,
                beaconType = info.beaconType,
                rssi = info.rssi
            )

            // Feed into spoofing detector
            spoofingDetector.recordDevice(info)
        } catch (e: Exception) {
            Log.e("BleScanManager", "Error processing BLE scan result", e)
        }
    }

    private fun parseManufacturerData(record: ScanRecord?): String? {
        if (record == null) return null
        val bytes = record.bytes ?: return null
        
        var offset = 0
        while (offset < bytes.size) {
            val length = bytes[offset].toInt() and 0xFF
            if (length == 0) break
            if (offset + 1 >= bytes.size) break
            
            val type = bytes[offset + 1].toInt() and 0xFF
            if (type == 0xFF && length >= 3 && offset + 2 + length - 1 <= bytes.size) {
                val companyId = (bytes[offset + 2].toInt() and 0xFF) or 
                               ((bytes[offset + 3].toInt() and 0xFF) shl 8)
                return BleUuidResolver.companyName(companyId)
            }
            offset += 1 + length
        }
        return null
    }

    /** Caller must have already confirmed BLUETOOTH_SCAN (API31+) / ACCESS_FINE_LOCATION (pre-31). */
    @SuppressLint("MissingPermission")
    fun startScan() {
        // Load the full company and GATT name databases on first scan
        BleUuidResolver.initCompanyIds(context)
        BleUuidResolver.initGattNames(context)

        val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return
        if (_isScanning.value) return

        val settings = BleScanSettings.foreground()

        try {
            scanner.startScan(null, settings, scanCallback)
            _isScanning.value = true
        } catch (e: SecurityException) {
            Log.e("BleScanManager", "Missing BLE scan permission", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return
        try {
            scanner.stopScan(scanCallback)
        } catch (e: SecurityException) {
            // permission revoked mid-scan
        } finally {
            _isScanning.value = false
        }
    }

    fun clearResults() {
        _devices.value = emptyMap()
    }

    /**
     * Profile a BLE device's GATT services.
     * User-triggered — connects to the device and enumerates all services,
     * characteristics, and their properties.
     */
    @SuppressLint("MissingPermission")
    suspend fun profileDevice(macAddress: String): BleGattProfiler.GattProfile? {
        val device = bluetoothAdapter?.getRemoteDevice(macAddress) ?: return null
        val knownName = _devices.value[macAddress]?.deviceName
        val profiler = BleGattProfiler(context)
        return profiler.profileDevice(device, knownName)
    }

    /**
     * Get any tracker alerts detected from cross-session analysis.
     */
    fun getTrackerAlerts(): List<BleTrackerDetector.TrackerAlert> {
        return trackerDetector.detectTrackers()
    }

    /**
     * Get any spoofing alerts detected from pattern analysis.
     */
    fun getSpoofingAlerts(): List<BleSpoofingDetector.SpoofingAlert> {
        return spoofingDetector.detectSpoofing()
    }

    /**
     * Clean up old tracker history (devices not seen in 24h).
     */
    fun cleanupTrackerHistory() {
        trackerDetector.cleanupOldEntries()
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true
}
