package com.damon.wifiaudit.scan

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult as BleScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.damon.wifiaudit.ble.BleDeviceInfo
import com.damon.wifiaudit.ble.BeaconDecoder
import com.damon.wifiaudit.ble.BleScanSettings
import com.damon.wifiaudit.ble.IBeaconParser
import com.damon.wifiaudit.data.AppDatabase
import com.damon.wifiaudit.data.WardrivingRepository
import com.damon.wifiaudit.vendor.OuiVendorLookup
import com.damon.wifiaudit.watchdog.SurveillanceDeviceWatchdog
import com.google.android.gms.location.*
import kotlinx.coroutines.*

class WardrivingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var wifiManager: WifiManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var scanScheduler: ThrottleAwareScanScheduler
    private lateinit var coordinator: ScanCycleCoordinator
    private var bluetoothManager: BluetoothManager? = null

    private var currentSessionId: Long = -1L
    @Volatile private var lastKnownLocation: Location? = null
    // Targets are persisted even without a GPS fix, but at a slower cadence so
    // the database is not hammered while no location is available.
    @Volatile private var lastTargetsOnlySave = 0L
    private var lastCommittedLocation: Location? = null
    private var lastCommitTimestamp: Long = 0L
    // BLE callbacks arrive on binder threads while the commit loop iterates
    // this map on Dispatchers.IO — must be concurrent to avoid CMEs.
    private val bleDeviceMap = java.util.concurrent.ConcurrentHashMap<String, BleDeviceInfo>()
    private val alertedDevices = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // ---- Wi-Fi ----
    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scanScheduler.onScanResultsReceived()
            if (!hasFineLocation()) {
                android.util.Log.w("WardrivingService", "WiFi scan received but FINE_LOCATION missing")
                return
            }
            val results = try { 
                wifiManager.scanResults 
            } catch (e: SecurityException) { 
                android.util.Log.e("WardrivingService", "SecurityException reading WiFi results", e)
                return 
            }
            android.util.Log.d("WardrivingService", "WiFi scan results: ${results.size} APs found")
            ScanStatusRepository.updateWifiResults(results)
        }
    }

    // ---- BLE ----
    private val bleScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: BleScanResult) {
            upsertBle(result)
        }
        override fun onBatchScanResults(results: MutableList<BleScanResult>) {
            results.forEach { upsertBle(it) }
        }
        override fun onScanFailed(errorCode: Int) { /* log if desired */ }
    }

    private fun upsertBle(result: BleScanResult) {
        try {
            val record = result.scanRecord
            val iBeacon = IBeaconParser.parse(record)
            val decoded = BeaconDecoder.decode(record)

            val deviceName = try {
                record?.deviceName ?: result.device.name
            } catch (_: SecurityException) {
                null
            }

            val mac = result.device.address ?: "00:00:00:00:00:00"
            val now = System.currentTimeMillis()
            val existing = bleDeviceMap[mac]

            val info = BleDeviceInfo(
                macAddress = mac,
                deviceName = deviceName,
                rssi = result.rssi,
                txPowerLevel = record?.txPowerLevel?.takeIf { it != Int.MIN_VALUE },
                serviceUuids = try {
                    record?.serviceUuids?.map { it.uuid.toString() } ?: emptyList()
                } catch (_: Exception) {
                    emptyList()
                },
                iBeaconMajor = iBeacon?.major,
                iBeaconMinor = iBeacon?.minor,
                iBeaconUuid = iBeacon?.uuid,
                beaconType = decoded?.type,
                beaconPayload = decoded?.summary,
                firstSeenMillis = existing?.firstSeenMillis ?: now,
                lastSeenMillis = now,
                rawBytes = record?.bytes,
                isConnectable = result.isConnectable
            )
            bleDeviceMap[info.macAddress] = info
            if (bleDeviceMap.size > 500) {
                bleDeviceMap.entries.removeIf { now - it.value.lastSeenMillis > 120_000 }
            }
            ScanStatusRepository.updateBleDevices(bleDeviceMap.values.toList())
        } catch (e: Exception) {
            Log.e("WardrivingService", "Error processing BLE scan result", e)
        }
    }

    // ---- GPS ----
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let {
                lastKnownLocation = it
                ScanStatusRepository.updateLocation(it)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager
        scanScheduler = ThrottleAwareScanScheduler(applicationContext, wifiManager)

        val db = AppDatabase.getInstance(applicationContext)
        coordinator = ScanCycleCoordinator(WardrivingRepository(db))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                wifiReceiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                RECEIVER_NOT_EXPORTED,
            )
        } else {
            registerReceiver(
                wifiReceiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        ScanStatusRepository.setServiceRunning(true)

        serviceScope.launch {
            currentSessionId = coordinator.repository.startSession()
            android.util.Log.i("WardrivingService", "Started session $currentSessionId")
        }

        startLocationUpdates()
        startBleScan()
        startWifiScanLoop()
        startCommitLoop()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasFineLocation()) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000L)
            .setMinUpdateIntervalMillis(1_000L)
            .setMinUpdateDistanceMeters(2f)
            .setWaitForAccurateLocation(true)
            .build()
        fusedLocationClient.requestLocationUpdates(request, locationCallback, mainLooper)
    }

    private fun currentUsableLocation(): Location? {
        val location = lastKnownLocation ?: return null
        val ageMillis = System.currentTimeMillis() - location.time
        return location.takeIf {
            it.hasAccuracy() &&
                it.accuracy <= MAXIMUM_COMMIT_ACCURACY_METERS &&
                ageMillis in 0..MAX_LOCATION_AGE_MILLIS
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        val hasBlePermission = ActivityCompat.checkSelfPermission(
            this, Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasBlePermission) return
        val scanner = bluetoothManager?.adapter?.bluetoothLeScanner ?: return
        val settings = BleScanSettings.wardriving()
        try {
            scanner.startScan(null, settings, bleScanCallback)
        } catch (_: SecurityException) { /* permission revoked mid-flight */ }
    }

    private fun startWifiScanLoop() {
        serviceScope.launch {
            while (isActive) {
                when (scanScheduler.requestScan()) {
                    is ThrottleAwareScanScheduler.ScanOutcome.BudgetExhausted -> {
                        delay(scanScheduler.nextAvailableSlotMs().coerceAtLeast(1000L))
                    }
                    else -> delay(30_000L)
                }
            }
        }
    }

    /**
     * This is the actual "scan cycle" cadence — every 15s, whatever WiFi/BLE
     * results are currently buffered in ScanStatusRepository get committed as
     * ONE atomic transaction tied to the most recent GPS fix. Radios keep
     * streaming independently between commits; this loop just periodically
     * snapshots and flushes to encrypted storage.
     */
    private fun startCommitLoop() {
        serviceScope.launch {
            while (isActive) {
                delay(15_000L)
                val snapshot = ScanStatusRepository.snapshot.value
                val loc = currentUsableLocation()
                if (loc == null) {
                    // No usable fix: still record surveillance targets, because
                    // indoor scanning is exactly where they matter. Sighting
                    // rows need a location, target rows do not.
                    val now = System.currentTimeMillis()
                    if (now - lastTargetsOnlySave >= TARGETS_ONLY_INTERVAL_MS &&
                        (snapshot.wifiResults.isNotEmpty() || snapshot.bleDevices.isNotEmpty())
                    ) {
                        lastTargetsOnlySave = now
                        coordinator.commitTargetsOnly(
                            wifiResults = snapshot.wifiResults,
                            bleResults = snapshot.bleDevices
                        )
                    }
                    // Evict stale devices from memory buffer when GPS fix is missing
                    if (bleDeviceMap.size > 200) {
                        bleDeviceMap.entries.removeIf { now - it.value.lastSeenMillis > 120_000 }
                        ScanStatusRepository.updateBleDevices(bleDeviceMap.values.toList())
                    }
                    continue
                }
                if (snapshot.wifiResults.isEmpty() && snapshot.bleDevices.isEmpty()) continue
                if (currentSessionId < 0) continue

                // Commit filter: 15m distance OR 30s timeout
                val lastLoc = lastCommittedLocation
                val timeSinceLastCommit = System.currentTimeMillis() - lastCommitTimestamp
                val movedEnough = lastLoc == null || loc.distanceTo(lastLoc) >= 15f
                val timedOut = timeSinceLastCommit >= 30_000L

                if (!movedEnough && !timedOut) {
                    continue
                }

                // Watchdog alerts
                val newMatches = snapshot.wifiResults.mapNotNull { r ->
                    val vendor = OuiVendorLookup.lookup(r.BSSID)
                    SurveillanceDeviceWatchdog.classifyWifi(r.SSID, vendor)?.let { r.SSID to it }
                } + snapshot.bleDevices.mapNotNull { d ->
                    val vendor = OuiVendorLookup.lookup(d.macAddress)
                    SurveillanceDeviceWatchdog.classifyBle(d.deviceName, vendor)?.let { (d.deviceName ?: d.macAddress) to it }
                }

                // LOW findings (for example a Starlink dish) are informational,
                // not alerts. Only actionable findings interrupt the user, and
                // the notification names the exact reason so a router is never
                // presented as a camera without evidence.
                newMatches
                    .filter { (_, match) -> match.severity != SurveillanceDeviceWatchdog.Severity.LOW }
                    .forEach { (label, match) ->
                        if (alertedDevices.add(label)) {
                            showWatchdogNotification(match, label)
                        }
                    }

                android.util.Log.d("WardrivingService", "Committing cycle: ${snapshot.wifiResults.size} WiFi, ${snapshot.bleDevices.size} BLE at ${loc.latitude}, ${loc.longitude}")
                coordinator.commitCycle(
                    sessionId = currentSessionId,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    altitude = loc.altitude,
                    wifiResults = snapshot.wifiResults,
                    bleResults = snapshot.bleDevices
                )
                UploadWorker.enqueue(applicationContext)
                lastCommittedLocation = loc
                lastCommitTimestamp = System.currentTimeMillis()
                
                ScanStatusRepository.markCommitted()
                ScanStatusRepository.clearWifiResults()
                ScanStatusRepository.clearBleDevices()
                bleDeviceMap.clear()
            }
        }
    }

    private fun showWatchdogNotification(
        match: SurveillanceDeviceWatchdog.Match,
        deviceLabel: String
    ) {
        val channelId = "watchdog_alerts"
        val channel = NotificationChannel(channelId, "Watchdog Alerts", NotificationManager.IMPORTANCE_HIGH)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        // Tapping the alert opens the app so the user can inspect the scan.
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("${match.category.label} detected")
            .setContentText("$deviceLabel • ${match.matchedOn}")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$deviceLabel\nReason: ${match.matchedOn}")
            )
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .apply { contentIntent?.let { setContentIntent(it) } }
            .build()

        getSystemService(NotificationManager::class.java).notify(deviceLabel.hashCode(), notification)
    }

    private fun hasFineLocation() = ActivityCompat.checkSelfPermission(
        this, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    private fun buildNotification(): Notification {
        val channelId = "wardriving_channel"
        val channel = NotificationChannel(channelId, "Wardriving Active", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Wardriving scan active")
            .setContentText("Logging Wi-Fi, BLE, and GPS to encrypted storage")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        val snapshot = ScanStatusRepository.snapshot.value
        val loc = currentUsableLocation()
        
        val flushJob = serviceScope.launch {
            // Final flush on stop
            if (loc != null && currentSessionId >= 0 && (snapshot.wifiResults.isNotEmpty() || snapshot.bleDevices.isNotEmpty())) {
                android.util.Log.d("WardrivingService", "Final flush on stop: ${snapshot.wifiResults.size} WiFi, ${snapshot.bleDevices.size} BLE")
                coordinator.commitCycle(
                    sessionId = currentSessionId,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    altitude = loc.altitude,
                    wifiResults = snapshot.wifiResults,
                    bleResults = snapshot.bleDevices
                )
                UploadWorker.enqueue(applicationContext)
            }

            if (currentSessionId >= 0) {
                coordinator.repository.endSession(currentSessionId)
            }
        }

        // Graceful cleanup: wait a bit for flush, but don't block forever
        runBlocking {
            withTimeoutOrNull(500) { flushJob.join() }
        }

        fusedLocationClient.removeLocationUpdates(locationCallback)
        bluetoothManager?.adapter?.bluetoothLeScanner?.let {
            try { it.stopScan(bleScanCallback) } catch (e: SecurityException) {}
        }
        unregisterReceiver(wifiReceiver)
        ScanStatusRepository.setServiceRunning(false)

        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIFICATION_ID = 4202
        private const val MAXIMUM_COMMIT_ACCURACY_METERS = 75f
        private const val MAX_LOCATION_AGE_MILLIS = 15_000L
        private const val TARGETS_ONLY_INTERVAL_MS = 60_000L
    }
}
