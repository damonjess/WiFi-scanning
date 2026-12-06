package com.damon.wifiaudit.ble

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.damon.wifiaudit.data.AppDatabase
import com.damon.wifiaudit.data.WardrivingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class BleScanViewModel(application: Application) : AndroidViewModel(application) {

    private val scanManager = BleScanManager(application)
    private val repository = WardrivingRepository(AppDatabase.getInstance(application))

    val isScanning: StateFlow<Boolean> = scanManager.isScanning

    val deviceList: StateFlow<List<BleDeviceInfo>> = scanManager.devices
        .map { map -> map.values.sortedByDescending { it.rssi } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Classify and persist targets on Dispatchers.IO, throttled per device.
        // This path works without a GPS fix, unlike the geotagged sighting write.
        viewModelScope.launch(Dispatchers.IO) {
            val processedMacs = mutableMapOf<String, Long>()
            scanManager.devices.collect { map ->
                val now = System.currentTimeMillis()
                map.values.forEach { device ->
                    val mac = device.macAddress.uppercase()
                    val lastSaved = processedMacs[mac] ?: 0L
                    if (now - lastSaved > 10_000L) {
                        val classification = TargetClassifier.classify(device)
                        if (classification != null) {
                            processedMacs[mac] = now
                            try {
                                repository.processAndSaveTargetDevice(
                                    macAddress = mac,
                                    deviceName = classification.label,
                                    category = classification.category,
                                    rssi = device.rssi,
                                    latitude = null,
                                    longitude = null,
                                    vendor = classification.vendor ?: device.vendorName,
                                    source = "BLE"
                                )
                            } catch (e: Exception) {
                                android.util.Log.w("BleScanViewModel", "Failed to persist target $mac", e)
                            }
                        }
                    }
                }
            }
        }
    }

    fun startScanning() {
        if (!scanManager.isBluetoothEnabled()) return
        scanManager.startScan()
    }

    fun stopScanning() {
        scanManager.stopScan()
    }

    fun clearResults() {
        scanManager.clearResults()
    }

    override fun onCleared() {
        super.onCleared()
        scanManager.stopScan()
    }
}
