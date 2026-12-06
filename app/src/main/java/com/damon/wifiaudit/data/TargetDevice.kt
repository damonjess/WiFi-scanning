package com.damon.wifiaudit.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "targeted_devices")
data class TargetDevice(
    @PrimaryKey
    val macAddress: String,
    val deviceName: String,
    val category: String, // "TRACKER", "SMART_HOME", "AUTO", "CAMERA" or "IOT"
    /** Null when the observation carried no radio reading (e.g. LAN/ARP discovery). */
    val signalStrength: Int? = null,
    val firstSeen: Long = System.currentTimeMillis(),
    val lastSeen: Long = System.currentTimeMillis(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Capture path that produced this row: "BLE", "WIFI" or "LAN". */
    val source: String = "BLE",
    val vendor: String? = null
)
