package com.damon.wifiaudit.ui

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.damon.wifiaudit.ble.GattSnapshotSerializer
import com.damon.wifiaudit.ble.LightGattManager
import com.damon.wifiaudit.ble.AdvertisementParser
import com.damon.wifiaudit.ble.BeaconDecoder
import com.damon.wifiaudit.ble.DecodedBeacon
import com.damon.wifiaudit.ble.ParsedAdvertisement
import com.damon.wifiaudit.data.AppDatabase
import com.damon.wifiaudit.data.WifiSightingRecord
import com.damon.wifiaudit.data.entity.BleGattSnapshot
import com.damon.wifiaudit.data.entity.RssiHeatmapPoint
import com.damon.wifiaudit.scan.ScanStatusRepository
import com.damon.wifiaudit.util.MacOuiExtractor
import com.damon.wifiaudit.vendor.OuiVendorLookup
import com.damon.wifiaudit.watchdog.SurveillanceDeviceWatchdog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DeviceDetailViewModel(
    app: Application,
    private val mac: String,
    private val type: String
) : AndroidViewModel(app) {

    val db = AppDatabase.getInstance(app)

    // Classification — implemented via SurveillanceDeviceWatchdog, vendor rules, and encryption analysis
    private val _classification = MutableStateFlow<String?>(null)
    val classification: StateFlow<String?> = _classification.asStateFlow()

    // Heatmap collection
    private val _heatmapEnabled = MutableStateFlow(false)
    val heatmapEnabled: StateFlow<Boolean> = _heatmapEnabled.asStateFlow()

    private val _heatmapPoints = MutableStateFlow<List<RssiHeatmapPoint>>(emptyList())
    val heatmapPoints: StateFlow<List<RssiHeatmapPoint>> = _heatmapPoints.asStateFlow()

    // Parsed advertisement from the latest sighting
    private val _advertisement = MutableStateFlow<ParsedAdvertisement?>(null)
    val advertisement: StateFlow<ParsedAdvertisement?> = _advertisement.asStateFlow()

    // Decoded beacon format (Eddystone, AltBeacon, Tile, Ruuvi, etc.)
    private val _decodedBeacon = MutableStateFlow<DecodedBeacon?>(null)
    val decodedBeacon: StateFlow<DecodedBeacon?> = _decodedBeacon.asStateFlow()

    data class UiState(
        val name: String = "",
        val macAddress: String = "",
        val vendor: String? = null,
        val rssi: Int = 0,
        val encryption: String = "",
        val latitude: Double? = null,
        val longitude: Double? = null,
        val isFavorite: Boolean = false,
        val detectCount: Int = 0,
        val firstSeen: Long? = null,
        val lastSeen: Long? = null,
        val gattState: LightGattManager.State = LightGattManager.State.Disconnected,
        val services: List<LightGattManager.BleService> = emptyList(),
        /** True only while the underlying BLE connection remains available for live operations. */
        val gattError: String? = null,
        val hasHistoricGatt: Boolean = false,
        val isConnectable: Boolean = false,
        val txPower: Int? = null,
        val isGattLive: Boolean = false
    )

    private val _state = MutableStateFlow(UiState(macAddress = mac))
    val state: StateFlow<UiState> = _state.asStateFlow()

    var gattManager: LightGattManager? = null
        private set
    private var gattStateJob: Job? = null

    init {
        viewModelScope.launch {
            load()
            if (type == "BLE") {
                checkHistoricGatt()
                loadAdvertisementData()
                observeHeatmapPoints()
            }
        }
    }

    private suspend fun loadAdvertisementData() {
        val sighting = db.bleSightingDao().getLatestForMac(mac) ?: return
        val parsed = AdvertisementParser.parse(sighting.scanRecord)
        _advertisement.value = parsed
        _decodedBeacon.value = BeaconDecoder.decodeBytes(sighting.scanRecord)

        _state.value = _state.value.copy(
            isConnectable = parsed.isConnectable,
            txPower = parsed.txPowerLevel
                // ScanRecord reports TX_POWER_NOT_PRESENT as Int.MIN_VALUE.
                // Never surface that sentinel (or an implausible value) as dBm.
                ?.takeIf { it in -127..20 }
                ?: _state.value.txPower
        )
        updateClassification()
    }

    private fun observeHeatmapPoints() {
        viewModelScope.launch {
            db.rssiHeatmapDao().getPointsForMac(mac).collect { points ->
                _heatmapPoints.value = points
            }
        }
    }

    fun toggleHeatmap() {
        val newState = !_heatmapEnabled.value
        _heatmapEnabled.value = newState

        if (newState) {
            startHeatmapCollection()
        } else {
            stopHeatmapCollection()
        }
    }

    private var heatmapJob: Job? = null

    private fun startHeatmapCollection() {
        heatmapJob?.cancel()
        heatmapJob = viewModelScope.launch {
            while (isActive && _heatmapEnabled.value) {
                val snapshot = ScanStatusRepository.snapshot.value
                if (!snapshot.hasUsableLiveLocation()) {
                    delay(1_000)
                    continue
                }

                // Only plot a point while this exact device is present in the
                // current scan cycle. A detail screen opened from History must
                // never manufacture a heatmap by repeating its old location.
                val currentRssi = when (type) {
                    "WIFI" -> snapshot.wifiResults.firstOrNull {
                        it.BSSID.equals(mac, ignoreCase = true)
                    }?.level
                    "BLE" -> snapshot.bleDevices.firstOrNull {
                        it.macAddress.equals(mac, ignoreCase = true)
                    }?.rssi
                    else -> null
                }

                val latitude = snapshot.latitude
                val longitude = snapshot.longitude
                if (currentRssi != null && latitude != null && longitude != null) {
                    db.rssiHeatmapDao().insert(
                        RssiHeatmapPoint(
                            macAddress = mac,
                            rssi = currentRssi,
                            latitude = latitude,
                            longitude = longitude,
                            accuracy = snapshot.locationAccuracyMeters
                        )
                    )
                }
                delay(1_000)
            }
        }
    }

    private fun stopHeatmapCollection() {
        heatmapJob?.cancel()
    }

    fun clearHeatmap() {
        viewModelScope.launch {
            db.rssiHeatmapDao().clearForMac(mac)
        }
    }

    private suspend fun checkHistoricGatt() {
        val snap = db.bleGattSnapshotDao().getLatestForMac(mac)
        _state.value = _state.value.copy(hasHistoricGatt = snap != null)
    }

    private suspend fun load() {
        try {
            if (type == "BLE") {
                val list = db.bleSightingDao().getHistoryForMac(mac).first()
                val latest = list.firstOrNull() ?: return
                val dbVendor = db.ouiVendorDao().lookupVendor(MacOuiExtractor.extractOui(mac))
                _state.value = _state.value.copy(
                    name = latest.deviceName ?: "Unknown",
                    macAddress = latest.macAddress,
                    vendor = dbVendor ?: OuiVendorLookup.lookup(latest.macAddress),
                    rssi = latest.rssi,
                    latitude = latest.latitude,
                    longitude = latest.longitude,
                    detectCount = list.size,
                    firstSeen = list.minOfOrNull { it.timestamp },
                    lastSeen = list.maxOfOrNull { it.timestamp }
                )
            } else {
                val list = db.wifiSightingDao().getHistoryForBssid(mac).first()
                val latest = list.firstOrNull() ?: return
                val dbVendor = db.ouiVendorDao().lookupVendor(MacOuiExtractor.extractOui(mac))
                _state.value = _state.value.copy(
                    name = latest.ssid.ifBlank { "Hidden Network" },
                    macAddress = latest.bssid,
                    vendor = dbVendor ?: OuiVendorLookup.lookup(latest.bssid),
                    rssi = latest.rssi,
                    encryption = latest.encryption,
                    latitude = latest.latitude,
                    longitude = latest.longitude,
                    detectCount = list.size,
                    firstSeen = list.minOfOrNull { it.timestamp },
                    lastSeen = list.maxOfOrNull { it.timestamp }
                )
            }
            updateClassification()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updateClassification() {
        val st = _state.value
        val name = st.name
        val vendor = st.vendor
        val beaconType = _decodedBeacon.value?.type
        val encryption = st.encryption

        val watchdogMatch = if (type == "BLE") {
            SurveillanceDeviceWatchdog.classifyBle(name, vendor)
        } else {
            SurveillanceDeviceWatchdog.classifyWifi(name, vendor)
        }

        val result = when {
            watchdogMatch != null -> watchdogMatch.category.label
            !beaconType.isNullOrBlank() -> beaconType
            vendor?.contains("Espressif", ignoreCase = true) == true || vendor?.contains("Raspberry", ignoreCase = true) == true -> "IoT / Dev Hardware"
            vendor?.contains("Ring", ignoreCase = true) == true || vendor?.contains("Wyze", ignoreCase = true) == true || vendor?.contains("Arlo", ignoreCase = true) == true -> "Security Camera"
            vendor?.contains("Apple", ignoreCase = true) == true || vendor?.contains("Tile", ignoreCase = true) == true || vendor?.contains("Samsung", ignoreCase = true) == true -> "Tracker / Smart Tag"
            vendor?.contains("Sonos", ignoreCase = true) == true || vendor?.contains("Roku", ignoreCase = true) == true || vendor?.contains("Philips", ignoreCase = true) == true -> "Smart Home Media"
            vendor?.contains("TP-Link", ignoreCase = true) == true || vendor?.contains("Netgear", ignoreCase = true) == true || vendor?.contains("Cisco", ignoreCase = true) == true || vendor?.contains("Ubiquiti", ignoreCase = true) == true -> "Network Equipment"
            type == "WIFI" && encryption.isNotBlank() -> if (encryption == "OPEN") "Open Wi-Fi AP" else "$encryption Wi-Fi"
            type == "BLE" -> "BLE Device"
            else -> "Network Device"
        }

        _classification.value = result
    }

    @SuppressLint("MissingPermission")
    fun analyseDevice() {
        val current = _state.value.gattState
        if (current is LightGattManager.State.Connecting || current is LightGattManager.State.Discovering) {
            return // a discovery is already in progress
        }

        val bluetoothManager = getApplication<Application>()
            .getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
        val remoteDevice = bluetoothManager.adapter?.getRemoteDevice(mac) ?: return

        // A new analysis is an explicit refresh. Stop observing any prior manager
        // before replacing it, so a delayed disconnect callback cannot overwrite
        // a newly discovered GATT snapshot.
        gattStateJob?.cancel()
        gattManager?.release()
        _state.value = _state.value.copy(
            gattState = LightGattManager.State.Connecting,
            gattError = null,
            isGattLive = false
        )

        gattManager = LightGattManager(getApplication(), remoteDevice).apply {
            gattStateJob = viewModelScope.launch {
                state.collect { managerState ->
                    val previous = _state.value
                    val discoveredServices = (managerState as? LightGattManager.State.Ready)?.services

                    // Peripheral links commonly time out after service discovery.
                    // Keep the completed table on screen as a cached snapshot; only
                    // its live-operation status changes until the user refreshes it.
                    if (managerState is LightGattManager.State.Disconnected && previous.services.isNotEmpty()) {
                        _state.value = previous.copy(
                            gattState = LightGattManager.State.Ready(previous.services),
                            gattError = null,
                            isGattLive = false,
                            hasHistoricGatt = true
                        )
                    } else {
                        _state.value = previous.copy(
                            gattState = managerState,
                            gattError = (managerState as? LightGattManager.State.Error)?.msg,
                            services = discoveredServices ?: previous.services,
                            isGattLive = managerState is LightGattManager.State.Ready
                        )
                    }

                    if (discoveredServices != null) {
                        saveGattSnapshot(discoveredServices)
                    }
                }
            }
            connect()
        }
    }

    private fun saveGattSnapshot(services: List<LightGattManager.BleService>) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val json = GattSnapshotSerializer.toJson(services)
                db.bleGattSnapshotDao().insert(
                    BleGattSnapshot(
                        macAddress = mac,
                        deviceName = _state.value.name,
                        servicesJson = json,
                        serviceCount = services.size,
                        characteristicCount = services.sumOf { it.characteristics.size }
                    )
                )
                _state.value = _state.value.copy(hasHistoricGatt = true)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun loadHistoricGatt() {
        viewModelScope.launch(Dispatchers.IO) {
            val snap = db.bleGattSnapshotDao().getLatestForMac(mac) ?: return@launch
            val services = GattSnapshotSerializer.fromJson(snap.servicesJson)
            _state.value = _state.value.copy(
                services = services,
                gattState = LightGattManager.State.Ready(services),
                isGattLive = false,
                gattError = null
            )
        }
    }

    fun toggleFavorite() {
        _state.value = _state.value.copy(isFavorite = !_state.value.isFavorite)
    }

    /**
     * Ends the live GATT link when the detail screen leaves composition. The
     * ViewModel is activity-scoped, so onCleared() alone is too late: keeping
     * the link open would block another phone from connecting to the peripheral.
     * The discovered table stays on screen as a saved snapshot.
     */
    fun releaseGatt() {
        gattStateJob?.cancel()
        gattStateJob = null
        gattManager?.release()
        gattManager = null

        val current = _state.value
        _state.value = if (current.services.isNotEmpty()) {
            current.copy(
                gattState = LightGattManager.State.Ready(current.services),
                gattError = null,
                isGattLive = false,
                hasHistoricGatt = true
            )
        } else {
            current.copy(
                gattState = LightGattManager.State.Disconnected,
                gattError = null,
                isGattLive = false
            )
        }
    }

    override fun onCleared() {
        releaseGatt()
        super.onCleared()
    }
}
