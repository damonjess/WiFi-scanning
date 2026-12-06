# WiFi Scanning — Wi-Fi, BLE and surveillance-device auditor for Android

[![Android CI](https://github.com/damonjess/WiFi-scanning/actions/workflows/android.yml/badge.svg)](https://github.com/damonjess/WiFi-scanning/actions/workflows/android.yml)
[![Latest APK](https://img.shields.io/github/v/release/damonjess/WiFi-scanning?include_prereleases&label=latest%20APK)](https://github.com/damonjess/WiFi-scanning/releases/latest)

An Android app for wardriving, RF reconnaissance and finding surveillance
hardware nearby. It records Wi-Fi access points and Bluetooth Low Energy
devices with GPS, flags cameras, doorbells, trackers, smart-home gear, cars and
IoT hardware, and maps everything it sees — all stored in an encrypted local
database.

`minSdk` 32 (Android 12) · `targetSdk` 35 · Kotlin + Jetpack Compose

## Download the APK

Every push to `master` builds a debug-signed APK and publishes it as a GitHub
Release asset — no Android Studio required:

- **Latest build:** <https://github.com/damonjess/WiFi-scanning/releases/latest>
- **Direct download:** <https://github.com/damonjess/WiFi-scanning/releases/latest/download/app-debug.apk>
- **Per-commit artifact:** GitHub → **Actions** → *Android CI* → **Artifacts** → `app-debug-apk`

The APK is debug-signed (a release keystore is never stored in this repo). On
the phone, enable **Install unknown apps** for your browser or file manager, then
open the downloaded `app-debug.apk`.

Tagging a commit (`git tag v1.1.0 && git push origin v1.1.0`) additionally
publishes a versioned release with generated release notes.

## What it does

| Area | What you get |
| --- | --- |
| **Dashboard** | Live connection details: SSID/BSSID, RSSI history, link speeds, IP/gateway/DNS, nearby networks |
| **Scan** | Foreground wardriving service — continuously logs Wi-Fi APs + BLE devices with GPS |
| **LAN** | ARP, SSDP, ONVIF, mDNS, NBNS, P2P and TCP port discovery with port/vendor risk findings |
| **History** | Paged scan sessions and sightings, with per-device drill-down and map playback |
| **Map** | osmdroid map of every sighting, heatmap recording, target pins, playback |
| **Rules** | Proximity rules — notify or lock the app when a device goes in/out of range |
| **Targets** | Five categories of surveillance/smart devices, with details, GATT scanning and cleanup |

### Targets

The **Targets** tab groups findings into five categories. All three capture
paths feed it: Wi-Fi scans, BLE scans and LAN discovery.

| Category | Wi-Fi / LAN sources | BLE sources |
| --- | --- | --- |
| **Camera** | Ring, Hikvision, Dahua, Reolink, Foscam, Amcrest, Arlo, Wyze, Eufy, Blink, Swann, Lorex, Annke, ZOSI, Vivotek, Axis, Uniview, Ezviz, Imou, RTSP/ONVIF ports | Ring OUI, camera vendors, Wyze/Arlo names, camera service UUIDs |
| **Tracker** | — | Apple iBeacon, **Apple Find My / AirTag**, Tile, Samsung SmartTag, tracker service UUIDs |
| **Smart Home** | Tuya, Hue, IKEA, Nest, ecobee, Govee, Kasa, Sonoff, Wemo, Shelly, … | Samsung beacons, smart-home service UUIDs, vendor fallback |
| **Auto** | Tesla, BMW, Mercedes, Audi, VW, Ford, CarPlay, Porsche, Nissan, … | Automotive device names |
| **IoT / Dev** | Espressif, ESP32/ESP8266, Raspberry Pi, Arduino, Starlink terminals | Espressif/Raspberry OUI, Espressif names, IoT service UUIDs |

Notes on detection:

- Wi-Fi and LAN classification is deliberately conservative: generic router
  brands (TP-Link, Netgear, Xiaomi, Apple, Samsung, …) are **not** reported as
  cameras.
- Ring prefixes are verified against the bundled IEEE OUI database; the OUI
  vendor fallback catches Ring hardware even when the prefix list changes.
- BLE targets are recorded even **without a GPS fix** (indoors), just without
  coordinates. Geotagged sightings still require a recent, accurate fix.
- Tap a BLE target for a GATT scan, a Wi-Fi target for AP details. LAN-only
  findings have no radio sighting behind them, so they open no detail screen.
- Long-press a target to delete it, or use the trash icon to clear all — useful
  after reclassifying hardware.

## Privacy and storage

- Findings live in a **SQLCipher-encrypted Room database**. The passphrase is
  generated on-device and held in the Android Keystore.
- **No data leaves the device by default.** A batch-upload worker exists, but it
  only runs when an `upload_server_url` is configured in the `wifi_audit_settings`
  shared preferences. With no endpoint configured (the default), queued payloads
  are discarded locally instead of being posted anywhere.
- Android cloud backup and device transfer are disabled for scan data
  (`allowBackup=false` plus explicit extraction rules), because the encryption
  key never leaves the device anyway.
- Location and Bluetooth permissions are requested at runtime; BLE scanning uses
  `BLUETOOTH_SCAN` with `neverForLocation`, and background location is only
  requested after foreground location is granted.
- The app lock uses the device's own biometric/PIN credential. If no screen lock
  is enrolled, it says so rather than pretending to be secure.

## Build from source

Requirements:

- JDK 17
- Android SDK Platform 35 + Build-Tools 35.0.0
- A device or emulator running Android 12+

```bash
# Point Gradle at your SDK (or set ANDROID_HOME)
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew testDebugUnitTest   # JVM unit tests (parsers, classifier)
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug        # install on a connected device
```

CI runs the same two Gradle tasks on every push and pull request; see
[`.github/workflows/android.yml`](.github/workflows/android.yml).

### Permissions

The manifest requests Wi-Fi state, fine/coarse location, background location
(for the foreground wardriving service), Bluetooth scan/connect, nearby Wi-Fi
devices, notifications and internet. Without fine location the OS will not
return Wi-Fi scan results, and without `BLUETOOTH_SCAN` BLE scanning is skipped.

## Project layout

```
app/src/main/java/com/damon/wifiaudit/
├── ble/            BLE scanning, beacon parsers, GATT profiling, classification
├── data/           Room entities, DAOs, migrations, encrypted DB, repository
├── export/         KML export
├── map/            osmdroid map rendering and markers
├── scan/           Wi-Fi/BLE wardriving service, LAN discovery, upload worker
├── ui/             Compose screens (Dashboard, Scan, LAN, History, Map, Rules, Targets)
├── util/           permissions, security gate, MAC/OUI helpers
├── vendor/         OUI vendor lookup and device-model heuristics
└── watchdog/       surveillance-device keyword matching
```

### Target classification flow

```
Wi-Fi scan ─┐
BLE scan  ──┼─> TargetClassifier.classifyWifi / classify / classifyLan
LAN scan  ──┘        │
                     ▼
      WardrivingRepository.processAndSaveTargetDevice
                     │
                     ▼
        targeted_devices (encrypted Room table)
                     │
                     ▼
           Targets tab (UI)
```

Classification is centralised in
[`TargetClassifier`](app/src/main/java/com/damon/wifiaudit/ble/TargetClassifier.kt)
so every path produces the same categories and labels. The capture path is
stored on each row (`source` = `BLE` / `WIFI` / `LAN`), which drives how the
Targets tab opens details.

## Testing

```bash
./gradlew testDebugUnitTest
```

Existing JVM tests cover the beacon decoders (iBeacon, Find My, Eddystone,
AltBeacon, Tile, RuuviTag, Xiaomi, Fast Pair, Microsoft) and the target
classifier (vendor/OUI, Wi-Fi SSID, LAN ports, and false-positive guards such as
Espressif and the IEEE registration block).

## Known limitations

- Android does not expose true BLE MAC addresses for many modern devices;
  rotating addresses can produce separate rows for the same physical device.
- iOS devices and Apple Find My tags use rotating identifiers, so long-term
  tracking across scans is approximate.
- Android throttles Wi-Fi scans (foreground and background); the app schedules
  around the OS budget and falls back to cached results.
- The LAN scanner only sees hosts on the current subnet and cannot enumerate
  clients behind a router's NAT.
- The rolling release APK is debug-signed. A production release would need a
  signing keystore and R8 rules validated on-device.
