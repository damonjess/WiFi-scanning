package com.damon.wifiaudit.watchdog

object SurveillanceDeviceWatchdog {

    enum class DeviceCategory(val label: String) {
        CAMERA("Possible Camera"),
        HIDDEN_CAMERA("Hidden Camera / IoT Module"),
        DOORBELL("Possible Doorbell Cam"),
        NVR_DVR("Possible NVR/DVR"),
        STARLINK("Starlink Terminal"),
        VULNERABLE_ROUTER("Vulnerable Router"),
        VULNERABLE_DEVICE("Vulnerable Device"),
        IOT_DEVICE("IoT Device")
    }

    data class Match(val category: DeviceCategory, val matchedOn: String, val severity: Severity = Severity.MEDIUM)

    enum class Severity { LOW, MEDIUM, HIGH, CRITICAL }

    /**
     * Brands whose OUI resolves unambiguously to surveillance hardware.
     *
     * General-purpose networking, TV and phone brands (TP-Link, D-Link,
     * Netgear, Xiaomi, Sony, Canon, ...) are deliberately absent: an ISP
     * router or an access point is not a camera, and must never raise a
     * watchdog alert on the strength of its vendor name alone.
     */
    private val cameraVendorKeywords = listOf(
        "Hikvision", "Dahua", "Ezviz", "Uniview", "Reolink", "Foscam", "Amcrest",
        "Swann", "Lorex", "Wyze", "Arlo", "Eufy", "Anker", "Vivotek",
        "Geovision", "Annke", "Zmodo", "Axis", "Bosch Security", "Honeywell",
        "Yi Technology", "SimCam", "Blink", "Hanwha", "LTS", "Imou", "Tapo",
        "ZOSI", "OOSSXX", "YESKAMO", "Sunba", "Wansview", "Tenvis", "Pelco",
        "Avigilon", "Mobotix", "Arecont", "Sricam", "Dericam", "Ness",
        "Defender", "FLIR", "Brinno"
    )

    /** Device names that describe a camera without naming its manufacturer. */
    private val cameraNameKeywords = listOf(
        "camera", "camcorder", "ipcam", "webcam", "doorbell"
    )

    /**
     * Chipsets and module vendors used by cameras but not camera evidence on
     * their own. An ESP32 is just as likely to be an EV charger, air purifier
     * or smart plug, so these must never raise a camera alert by themselves.
     */
    private val iotChipsetKeywords = listOf(
        "Tuya", "Espressif", "AI-Thinker", "Broadlink", "Sonoff",
        "ESP32", "ESP8266", "ESP", "M5Stack", "Wemos", "NodeMCU"
    )

    /** Generic IoT module names seen in BLE advertisements. Informational only. */
    private val iotNameKeywords = listOf(
        "esp32", "esp8266", "nodemcu", "m5stack", "wemos", "esphome", "smartlife"
    )

    /** Chipsets, module vendors and default names used almost only by cameras. */
    private val hiddenCameraKeywords = listOf(
        "XMEye", "iCSee", "V380", "Yoosee", "EseeCloud", "Goke",
        "Hi3518", "Hi3516", "Xiongmai", "JWIPC", "Wanscam", "Foscam",
        "IPCam", "Smartcam", "Wyzecam"
    )

    private val routerVendorKeywords = listOf(
        "TP-Link", "Netgear", "D-Link", "Linksys", "ASUS", "Huawei", "ZTE",
        "MikroTik", "Ubiquiti", "Cisco", "Apple", "Google", "Samsung",
        "Xiaomi", "Tenda", "TRENDnet", "Buffalo", "Belkin", "Synology",
        "QNAP", "Ruijie", "Raspberry Pi", "AVM", "FRITZ!", "Devolo",
        "Askey", "Sagemcom", "Technicolor", "Arris", "Motorola", "Sercomm",
        "Compal", "Smartron", "Actiontec", "Arcadyan"
    )

    private val doorbellVendorKeywords = listOf("Ring LLC", "Ring Inc", "Ring Solutions", "Ring.com", "Amazon Technologies")
    private val doorbellSsidKeywords = listOf("ring_doorbell", "ring-", "ringsetup")

    // Generic-chipset cameras rarely show a helpful OUI vendor, so default
    // SSIDs (set at first boot, often left unchanged) are the more reliable
    // signal for these. Matched against the SSID itself, case-insensitive.
    private val cameraSsidKeywords = listOf(
        "wyze_cam", "ezviz_", "ring_", "ring-", "ringsetup", "amcrest_",
        "reolink_", "foscam_", "yi_cam", "tapo_", "ipc-", "dcs-", "hikvision",
        "dahua_", "eufycam", "arlo_", "annke_", "swann_", "cam_", "ipcam",
        "uniview", "imou_", "lorex_", "zosi_", "blink_"
    )

    private val hiddenCameraSsidKeywords = listOf(
        "hichip_", "cam_", "v380", "yoosee"
    )

    /** Default SSIDs of generic smart-home modules. Informational only. */
    private val iotSsidKeywords = listOf(
        "tuya_", "smartlife_", "esp_"
    )

    private val starlinkVendorKeywords = listOf("SpaceX")
    private val starlinkSsidPattern = Regex("^STARLINK-\\d{4}$", RegexOption.IGNORE_CASE)

    /**
     * Short keywords are matched on token boundaries, so "Acti" cannot match
     * "Actiontec", "LTS" cannot match an arbitrary suffix and "ESP" cannot
     * match "Espressif" twice over.
     */
    private fun matchesAny(keywords: List<String>, value: String): Boolean {
        if (value.isBlank()) return false
        return keywords.any { keyword ->
            if (keyword.length <= 4) {
                Regex(
                    "(?<![A-Za-z0-9])${Regex.escape(keyword)}(?![A-Za-z0-9])",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(value)
            } else {
                value.contains(keyword, ignoreCase = true)
            }
        }
    }

    fun classifyWifi(ssid: String, vendorName: String?): Match? {
        val vendor = vendorName ?: ""
        if (starlinkVendorKeywords.any { vendor.contains(it, ignoreCase = true) } ||
            starlinkSsidPattern.matches(ssid)) {
            return Match(DeviceCategory.STARLINK, "SpaceX terminal", Severity.LOW)
        }
        if (doorbellVendorKeywords.any { vendor.contains(it, ignoreCase = true) } ||
            doorbellSsidKeywords.any { ssid.contains(it, ignoreCase = true) }) {
            return Match(DeviceCategory.DOORBELL, "Ring doorbell", Severity.MEDIUM)
        }
        if (matchesAny(cameraVendorKeywords, vendor)) {
            return Match(DeviceCategory.CAMERA, "vendor: $vendor", Severity.HIGH)
        }
        if (matchesAny(hiddenCameraKeywords, vendor)) {
            return Match(DeviceCategory.HIDDEN_CAMERA, "camera chipset vendor: $vendor", Severity.HIGH)
        }
        if (matchesAny(cameraSsidKeywords, ssid)) {
            return Match(DeviceCategory.CAMERA, "SSID pattern: $ssid", Severity.HIGH)
        }
        if (matchesAny(hiddenCameraSsidKeywords, ssid)) {
            return Match(DeviceCategory.HIDDEN_CAMERA, "camera SSID pattern: $ssid", Severity.HIGH)
        }
        if (matchesAny(iotChipsetKeywords, vendor)) {
            return Match(DeviceCategory.IOT_DEVICE, "IoT chipset vendor: $vendor", Severity.LOW)
        }
        if (matchesAny(iotSsidKeywords, ssid)) {
            return Match(DeviceCategory.IOT_DEVICE, "IoT SSID pattern: $ssid", Severity.LOW)
        }
        return null
    }

    fun classifyBle(deviceName: String?, vendorName: String?): Match? {
        val name = deviceName ?: ""
        val vendor = vendorName ?: ""
        if (doorbellVendorKeywords.any { vendor.contains(it, ignoreCase = true) } ||
            name.contains("doorbell", ignoreCase = true)) {
            val reason = if (vendor.isNotBlank()) "vendor: $vendor" else "name: $name"
            return Match(DeviceCategory.DOORBELL, reason, Severity.MEDIUM)
        }
        if (matchesAny(cameraVendorKeywords, vendor)) {
            return Match(DeviceCategory.CAMERA, "vendor: $vendor", Severity.HIGH)
        }
        if (matchesAny(cameraNameKeywords, name)) {
            return Match(DeviceCategory.CAMERA, "device name: $name", Severity.HIGH)
        }
        if (matchesAny(hiddenCameraKeywords, vendor)) {
            return Match(DeviceCategory.HIDDEN_CAMERA, "camera chipset vendor: $vendor", Severity.HIGH)
        }
        if (matchesAny(hiddenCameraSsidKeywords, name)) {
            return Match(DeviceCategory.HIDDEN_CAMERA, "device name: $name", Severity.HIGH)
        }
        if (matchesAny(iotChipsetKeywords, vendor)) {
            return Match(DeviceCategory.IOT_DEVICE, "IoT chipset vendor: $vendor", Severity.LOW)
        }
        if (matchesAny(iotNameKeywords, name)) {
            return Match(DeviceCategory.IOT_DEVICE, "device name: $name", Severity.LOW)
        }
        return null
    }

    fun isRingDevice(ssid: String?, vendor: String?, deviceName: String? = null, serviceUuids: List<String> = emptyList()): Boolean {
        val s = ssid?.lowercase().orEmpty()
        val v = vendor?.lowercase().orEmpty()
        val n = deviceName?.lowercase().orEmpty()

        val isRingVendor = v.contains("ring inc") || v.contains("ring llc") || v.contains("ring solutions")
        val isRingSsid = s.startsWith("ring-") || s.startsWith("ringsetup") || s.startsWith("ring_")
        val isRingName = n.startsWith("ring")
        val hasRingUuid = serviceUuids.any { it.contains("fecb", ignoreCase = true) }

        return isRingVendor || isRingSsid || isRingName || hasRingUuid
    }

    fun analyzeVulnerabilities(vendor: String?, openPorts: List<Int>): List<Match> {
        val matches = mutableListOf<Match>()
        val isRouter = routerVendorKeywords.any { vendor?.contains(it, ignoreCase = true) == true }

        if (23 in openPorts) {
            matches.add(Match(
                if (isRouter) DeviceCategory.VULNERABLE_ROUTER else DeviceCategory.VULNERABLE_DEVICE,
                "Exposed Telnet (Port 23)",
                Severity.CRITICAL
            ))
        }
        if (21 in openPorts) {
            matches.add(Match(
                if (isRouter) DeviceCategory.VULNERABLE_ROUTER else DeviceCategory.VULNERABLE_DEVICE,
                "Exposed FTP (Port 21)",
                Severity.HIGH
            ))
        }
        if (161 in openPorts) {
            matches.add(Match(
                if (isRouter) DeviceCategory.VULNERABLE_ROUTER else DeviceCategory.VULNERABLE_DEVICE,
                "Exposed SNMP (Port 161)",
                Severity.HIGH
            ))
        }
        if (445 in openPorts || 139 in openPorts) {
            if (isRouter) {
                matches.add(Match(DeviceCategory.VULNERABLE_ROUTER, "Exposed SMB/NetBIOS", Severity.MEDIUM))
            }
        }
        if (554 in openPorts || 8554 in openPorts) {
            matches.add(Match(DeviceCategory.CAMERA, "Exposed RTSP Stream (Port 554/8554)", Severity.HIGH))
        }

        return matches
    }
}
