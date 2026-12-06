package com.damon.wifiaudit.ble

import com.damon.wifiaudit.vendor.OuiVendorLookup

/**
 * Classifies Wi-Fi and BLE observations into the five categories shown in the
 * Targets tab: CAMERA, TRACKER, SMART_HOME, AUTO and IOT.
 *
 * Shared by the wardriving service, the live scan screen and the LAN discovery
 * coordinator so every capture path produces the same categories.
 */
object TargetClassifier {

    /**
     * Verified Ring LLC MA-L blocks, sourced from the bundled OUI database
     * (assets/oui_master.txt). Do not add prefixes belonging to other vendors
     * here: a wrong prefix files unrelated hardware under "Cameras".
     * Ring devices are also caught through the OUI vendor fallback below.
     */
    val ringOuiPrefixes = setOf(
        "54E019", "AC9FC3", "CC3BFB", "5C475E", "9C7613",
        "343EA4", "187F88", "C4DBAD", "00B463", "649A63"
    )

    /**
     * Camera-specific vendors only. Generic networking brands (TP-Link,
     * Netgear, Xiaomi, Apple, Samsung, ...) are deliberately excluded so
     * ordinary routers and phones never land in the Cameras tab.
     */
    private val cameraVendors = listOf(
        "hikvision", "dahua", "reolink", "foscam", "amcrest", "arlo", "wyze",
        "blink", "eufy", "anker", "swann", "lorex", "annke", "zosi", "vivotek",
        "axis communications", "geovision", "uniview", "ezviz", "imou", "zmodo",
        "wansview", "tenvis", "dericam", "sunba", "pelco", "avigilon", "mobotix",
        "arecont", "sricam", "yi technology", "ring llc", "ring inc",
        "bot home automation"
    )

    /** First-boot / default camera SSIDs, used when the OUI is a generic chipset. */
    private val cameraSsidKeywords = listOf(
        "wyze_cam", "ezviz_", "ring_", "ring-", "ringsetup", "amcrest_",
        "reolink_", "foscam_", "yi_cam", "tapo_cam", "ipc-", "dcs-",
        "hikvision", "dahua_", "eufycam", "arlo_", "annke_", "swann_",
        "ipcam", "v380", "yoosee"
    )

    private val smartHomeKeywords = listOf(
        "smartthings", "philips hue", "hue", "ikea", "tradfri", "lifx",
        "nanoleaf", "govee", "switchbot", "ecobee", "nest", "schlage", "yale",
        "august", "nuki", "chamberlain", "myq", "tuya", "broadlink", "sonoff",
        "kasa", "wemo", "wiz", "shelly"
    )

    private val autoKeywords = listOf(
        "tesla", "bmw", "mercedes", "audi", "volkswagen", "ford", "carplay",
        "porsche", "nissan", "volvo", "toyota", "lexus", "subaru", "mazda",
        "kia", "hyundai"
    )

    private val iotKeywords = listOf(
        "espressif", "esp32", "esp8266", "raspberry", "shenzhen", "nodemcu",
        "m5stack", "arduino"
    )

    /** Device-name markers for camera brands (names are not vendor strings). */
    private val cameraNameKeywords = listOf(
        "wyze", "arlo", "eufy", "blink", "reolink", "hikvision", "dahua",
        "amcrest", "foscam", "ring doorbell", "ring camera"
    )

    private val doorbellVendors = listOf("ring llc", "ring inc", "bot home automation")

    // Target service UUID dictionaries (16-bit short form).
    private val trackerUuids = setOf("FEED", "FE9F", "FD6F", "FEAA")
    private val smartHomeUuids = setOf("FE78", "FED7", "FED8", "FED9", "FEDA", "FEDB", "FED0")
    private val cameraUuids = setOf("FECB", "FECC", "FECE")
    private val autoUuids = setOf("FEF1", "FEF2", "FEF4", "FEF5")
    private val iotUuids = setOf("FE68", "FE59", "FEE0")

    data class Classification(
        val category: String,
        val label: String,
        val vendor: String? = null
    )

    /**
     * Classify a BLE device into a target category.
     * Returns null if the device doesn't match any known pattern.
     */
    fun classify(d: BleDeviceInfo): Classification? {
        val mac = d.macAddress.uppercase()
        val cleanMac = mac.replace(":", "").replace("-", "")
        val macPrefix = if (cleanMac.length >= 6) cleanMac.substring(0, 6) else ""
        val vendorName = d.vendorName ?: d.manufacturerFromAdv ?: ""
        val name = d.deviceName ?: ""
        val nameUpper = name.uppercase()

        var detectedCategory: String? = null
        var label = name

        // VECTOR A: Apple iBeacon, Find My network tags and AirTags
        if (d.beaconType == "Apple Find My") {
            detectedCategory = "TRACKER"
            label = if (name.isNotBlank()) name else "Apple Find My tag"
        } else if (d.iBeaconUuid != null) {
            detectedCategory = "TRACKER"
            label = if (name.isNotBlank()) name else "Apple iBeacon"
        } else if (vendorName.contains("Apple", ignoreCase = true) && nameUpper.contains("AIRTAG")) {
            detectedCategory = "TRACKER"
            label = "Apple AirTag"
        }

        // VECTOR B1: Recognised beacon formats
        if (detectedCategory == null && d.beaconType != null) {
            val bt = d.beaconType
            when {
                bt == "Tile Tracker" || bt.startsWith("Eddystone") || bt == "AltBeacon" -> {
                    detectedCategory = "TRACKER"
                    label = if (name.isNotBlank()) name else "$bt beacon"
                }
                bt.startsWith("RuuviTag") || bt == "Xiaomi MiBeacon" ||
                    bt == "Google Fast Pair" || bt == "Microsoft Beacon" -> {
                    detectedCategory = "IOT"
                    label = if (name.isNotBlank()) name else bt
                }
                bt.startsWith("Samsung") -> {
                    detectedCategory = "SMART_HOME"
                    label = if (name.isNotBlank()) name else bt
                }
            }
        }

        // VECTOR B2: Tile & Samsung SmartTags
        if (detectedCategory == null) {
            if (vendorName.contains("Tile", ignoreCase = true) || nameUpper.contains("TILE")) {
                detectedCategory = "TRACKER"
                label = if (name.isNotBlank()) name else "Tile Tracker"
            } else if (vendorName.contains("Samsung", ignoreCase = true) && nameUpper.contains("TAG")) {
                detectedCategory = "TRACKER"
                label = if (name.isNotBlank()) name else "Samsung SmartTag"
            }
        }

        // VECTOR C: Automotive / smart cars
        if (detectedCategory == null && matchesAny(autoKeywords, nameUpper)) {
            detectedCategory = "AUTO"
            label = if (name.isNotBlank()) name else "Vehicle"
        }

        // VECTOR D: Smart cameras (Ring, Wyze, Arlo, and every camera-specific vendor)
        if (detectedCategory == null) {
            val isRing = ringOuiPrefixes.contains(macPrefix) ||
                matchesAny(doorbellVendors, vendorName) ||
                nameUpper.startsWith("RING")
            val isCamera = isRing ||
                matchesAny(cameraVendors, vendorName) ||
                matchesAny(cameraNameKeywords, name) ||
                matchesAny(cameraSsidKeywords, name)

            if (isCamera) {
                detectedCategory = "CAMERA"
                label = if (name.isNotBlank()) name else if (isRing) "Ring BLE Device" else "Camera"
            }
        }

        // VECTOR E: IoT & development hardware
        if (detectedCategory == null) {
            if (matchesAny(iotKeywords, vendorName) || matchesAny(iotKeywords, name)) {
                detectedCategory = "IOT"
                label = if (name.isNotBlank()) name else "IoT Device"
            }
        }

        // VECTOR F: Fallback to Service UUID inspection
        if (detectedCategory == null) {
            for (fullUuid in d.serviceUuids) {
                if (fullUuid.length >= 8) {
                    val shortUuid = fullUuid.substring(4, 8).uppercase()
                    when {
                        trackerUuids.contains(shortUuid) -> {
                            detectedCategory = "TRACKER"
                            label = if (name.isNotBlank()) name else "Tracking Beacon ($shortUuid)"
                        }
                        cameraUuids.contains(shortUuid) -> {
                            detectedCategory = "CAMERA"
                            label = if (name.isNotBlank()) name else "Security Camera ($shortUuid)"
                        }
                        smartHomeUuids.contains(shortUuid) -> {
                            detectedCategory = "SMART_HOME"
                            label = if (name.isNotBlank()) name else "Smart Home Device ($shortUuid)"
                        }
                        autoUuids.contains(shortUuid) -> {
                            detectedCategory = "AUTO"
                            label = if (name.isNotBlank()) name else "Vehicle Telemetry ($shortUuid)"
                        }
                        iotUuids.contains(shortUuid) -> {
                            detectedCategory = "IOT"
                            label = if (name.isNotBlank()) name else "IoT Hardware ($shortUuid)"
                        }
                    }
                    if (detectedCategory != null) break
                }
            }
        }

        // VECTOR G: Vendor OUI fallback
        if (detectedCategory == null && macPrefix.isNotEmpty()) {
            val ouiVendor = OuiVendorLookup.lookup(mac)
            if (ouiVendor != null) {
                when {
                    matchesAny(cameraVendors, ouiVendor) -> {
                        detectedCategory = "CAMERA"
                        label = if (name.isNotBlank()) name else "$ouiVendor Camera"
                    }
                    matchesAny(iotKeywords, ouiVendor) -> {
                        detectedCategory = "IOT"
                        label = if (name.isNotBlank()) name else "$ouiVendor IoT Device"
                    }
                    matchesAny(smartHomeKeywords, ouiVendor) -> {
                        detectedCategory = "SMART_HOME"
                        label = if (name.isNotBlank()) name else "$ouiVendor Smart Home Device"
                    }
                    matchesAny(autoKeywords, ouiVendor) -> {
                        detectedCategory = "AUTO"
                        label = if (name.isNotBlank()) name else "$ouiVendor Vehicle Device"
                    }
                }
            }
        }

        return detectedCategory?.let { category ->
            Classification(category, label.ifBlank { "Identified $category" }, vendorName.ifBlank { null })
        }
    }

    /**
     * Classify a Wi-Fi access point. Only high-confidence camera/surveillance
     * matches are returned — ordinary APs and routers stay out of Targets.
     */
    fun classifyWifi(ssid: String?, vendorName: String?): Classification? {
        val s = ssid?.trim().orEmpty()
        val v = vendorName?.trim().orEmpty()

        val isRing = matchesAny(doorbellVendors, v) ||
            s.startsWith("Ring-", ignoreCase = true) ||
            s.startsWith("RingSetup", ignoreCase = true) ||
            s.startsWith("Ring_", ignoreCase = true)
        if (isRing) {
            return Classification("CAMERA", s.ifBlank { "Ring Camera" }, v.ifBlank { null })
        }

        val isStarlink = v.contains("SpaceX", ignoreCase = true) ||
            Regex("^STARLINK-\\d{4}$", RegexOption.IGNORE_CASE).matches(s)
        if (isStarlink) {
            return Classification("IOT", s.ifBlank { "Starlink Terminal" }, v.ifBlank { null })
        }

        if (matchesAny(cameraVendors, v)) {
            return Classification("CAMERA", s.ifBlank { "$v Camera" }, v.ifBlank { null })
        }

        if (s.isNotBlank() && matchesAny(cameraSsidKeywords, s)) {
            return Classification("CAMERA", s, v.ifBlank { null })
        }

        return null
    }

    /**
     * Classify a host found by the LAN scanner using vendor, hostname and open
     * ports. Used by DiscoveryCoordinator so LAN findings land in the same
     * categories as radio findings.
     */
    fun classifyLan(
        hostname: String?,
        vendorName: String?,
        openPorts: List<Int> = emptyList()
    ): Classification? {
        val h = hostname?.trim().orEmpty()
        val v = vendorName?.trim().orEmpty()

        val isRing = matchesAny(doorbellVendors, v) ||
            h.startsWith("Ring-", ignoreCase = true) ||
            h.startsWith("RingSetup", ignoreCase = true)
        if (isRing) {
            return Classification("CAMERA", h.ifBlank { "Ring Device" }, v.ifBlank { null })
        }

        if (matchesAny(cameraVendors, v) || matchesAny(cameraSsidKeywords, h)) {
            val fallback = if (v.isNotBlank()) "$v Camera" else "Camera"
            return Classification("CAMERA", h.ifBlank { fallback }, v.ifBlank { null })
        }

        if (openPorts.any { it == 554 || it == 8554 || it == 3702 }) {
            return Classification("CAMERA", h.ifBlank { "RTSP/ONVIF camera" }, v.ifBlank { null })
        }

        if (matchesAny(iotKeywords, v) || matchesAny(iotKeywords, h)) {
            return Classification("IOT", h.ifBlank { if (v.isNotBlank()) v else "IoT device" }, v.ifBlank { null })
        }

        if (matchesAny(smartHomeKeywords, v) || matchesAny(smartHomeKeywords, h)) {
            return Classification("SMART_HOME", h.ifBlank { if (v.isNotBlank()) v else "Smart home device" }, v.ifBlank { null })
        }

        if (matchesAny(autoKeywords, v) || matchesAny(autoKeywords, h)) {
            return Classification("AUTO", h.ifBlank { if (v.isNotBlank()) v else "Vehicle" }, v.ifBlank { null })
        }

        return null
    }

    private fun matchesAny(keywords: List<String>, value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return keywords.any { value.contains(it, ignoreCase = true) }
    }
}
