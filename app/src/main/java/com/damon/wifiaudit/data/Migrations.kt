package com.damon.wifiaudit.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS scan_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                startTime INTEGER NOT NULL,
                endTime INTEGER,
                label TEXT
            )
        """)

        db.execSQL("""
            INSERT INTO scan_sessions (startTime, endTime, label)
            SELECT IFNULL(MIN(timestamp), 0), MAX(timestamp), 'Legacy data'
            FROM location_fixes
        """)

        db.execSQL("ALTER TABLE location_fixes ADD COLUMN sessionId INTEGER NOT NULL DEFAULT 0")

        db.execSQL("""
            UPDATE location_fixes
            SET sessionId = (SELECT id FROM scan_sessions ORDER BY id DESC LIMIT 1)
        """)

        db.execSQL("CREATE INDEX IF NOT EXISTS index_location_fixes_sessionId ON location_fixes(sessionId)")
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE wifi_sightings ADD COLUMN deviceModel TEXT")
        db.execSQL("ALTER TABLE ble_sightings ADD COLUMN deviceModel TEXT")

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS api_queue (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                payload TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                retryCount INTEGER NOT NULL DEFAULT 0,
                isPending INTEGER NOT NULL DEFAULT 1
            )
        """)
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS ble_gatt_snapshots (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                macAddress TEXT NOT NULL,
                deviceName TEXT,
                servicesJson TEXT NOT NULL,
                serviceCount INTEGER NOT NULL,
                characteristicCount INTEGER NOT NULL,
                timestamp INTEGER NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_gatt_mac ON ble_gatt_snapshots(macAddress)")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS oui_vendors (
                oui TEXT NOT NULL PRIMARY KEY,
                vendorName TEXT NOT NULL,
                country TEXT,
                address TEXT
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_oui ON oui_vendors(oui)")
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS standard_gatt_uuids (
                uuid TEXT NOT NULL,
                type TEXT NOT NULL,
                name TEXT NOT NULL,
                PRIMARY KEY(uuid, type)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_gatt_uuid ON standard_gatt_uuids(uuid)")
    }
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Add scanRecord to ble_sightings
        db.execSQL("ALTER TABLE ble_sightings ADD COLUMN scanRecord BLOB")
        
        // Create heatmap points table
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS rssi_heatmap_points (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                macAddress TEXT NOT NULL,
                rssi INTEGER NOT NULL,
                latitude REAL,
                longitude REAL,
                accuracy REAL,
                timestamp INTEGER NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_heatmap_mac ON rssi_heatmap_points(macAddress, timestamp)")
    }
}

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {}
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {}
}

val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS proximity_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                name TEXT NOT NULL,
                targetMac TEXT NOT NULL,
                ruleType TEXT NOT NULL,
                rssiThreshold INTEGER,
                rssiThresholdMax INTEGER,
                serviceUuid TEXT,
                characteristicUuid TEXT,
                writePayloadHex TEXT,
                showNotification INTEGER NOT NULL DEFAULT 0,
                lockAppOnExit INTEGER NOT NULL DEFAULT 0,
                isEnabled INTEGER NOT NULL DEFAULT 1,
                createdAt INTEGER NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_rules_mac ON proximity_rules(targetMac)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_rules_active ON proximity_rules(isEnabled)")
    }
}

val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS ring_cameras (
                macAddress TEXT NOT NULL PRIMARY KEY,
                deviceName TEXT NOT NULL,
                ssid TEXT NOT NULL,
                signalStrength INTEGER NOT NULL,
                frequency INTEGER NOT NULL,
                firstSeen INTEGER NOT NULL,
                lastSeen INTEGER NOT NULL,
                latitude REAL,
                longitude REAL
            )
        """)
    }
}

val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS targeted_devices (
                macAddress TEXT NOT NULL PRIMARY KEY,
                deviceName TEXT NOT NULL,
                category TEXT NOT NULL,
                signalStrength INTEGER NOT NULL,
                firstSeen INTEGER NOT NULL,
                lastSeen INTEGER NOT NULL,
                latitude REAL,
                longitude REAL
            )
        """)
    }
}

val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ble_sightings ADD COLUMN iBeaconMajor INTEGER")
        db.execSQL("ALTER TABLE ble_sightings ADD COLUMN iBeaconMinor INTEGER")
        db.execSQL("DROP TABLE IF EXISTS ring_cameras")
    }
}

/**
 * Targets gained capture-path metadata (`source`), the resolved `vendor`, and a
 * nullable `signalStrength` so LAN findings no longer fake a -50 dBm reading.
 * SQLite cannot drop a NOT NULL constraint in place, so the table is rebuilt.
 */
val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `targeted_devices_new` (
                `macAddress` TEXT NOT NULL,
                `deviceName` TEXT NOT NULL,
                `category` TEXT NOT NULL,
                `signalStrength` INTEGER,
                `firstSeen` INTEGER NOT NULL,
                `lastSeen` INTEGER NOT NULL,
                `latitude` REAL,
                `longitude` REAL,
                `source` TEXT NOT NULL,
                `vendor` TEXT,
                PRIMARY KEY(`macAddress`)
            )
            """
        )
        db.execSQL(
            """
            INSERT INTO `targeted_devices_new`
                (`macAddress`, `deviceName`, `category`, `signalStrength`, `firstSeen`,
                 `lastSeen`, `latitude`, `longitude`, `source`, `vendor`)
            SELECT `macAddress`, `deviceName`, `category`, `signalStrength`, `firstSeen`,
                   `lastSeen`, `latitude`, `longitude`, 'BLE', NULL
            FROM `targeted_devices`
            """
        )
        db.execSQL("DROP TABLE `targeted_devices`")
        db.execSQL("ALTER TABLE `targeted_devices_new` RENAME TO `targeted_devices`")
    }
}




