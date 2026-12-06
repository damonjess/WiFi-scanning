package com.damon.wifiaudit.watchdog

import com.damon.wifiaudit.watchdog.SurveillanceDeviceWatchdog.DeviceCategory
import com.damon.wifiaudit.watchdog.SurveillanceDeviceWatchdog.Severity
import org.junit.Assert.assertEquals
import org.junit.Test

class SurveillanceDeviceWatchdogTest {

    @Test
    fun genericEspressifApplianceIsInformationalIot() {
        val match = SurveillanceDeviceWatchdog.classifyWifi(
            "Rolec_EMD16491",
            "Espressif Inc."
        )

        assertEquals(DeviceCategory.IOT_DEVICE, match?.category)
        assertEquals(Severity.LOW, match?.severity)
    }

    @Test
    fun tuyaApplianceIsNotAHiddenCamera() {
        val match = SurveillanceDeviceWatchdog.classifyWifi(
            "Core300s",
            "Tuya Smart Inc."
        )

        assertEquals(DeviceCategory.IOT_DEVICE, match?.category)
        assertEquals(Severity.LOW, match?.severity)
    }

    @Test
    fun hikvisionCameraStillAlerts() {
        val match = SurveillanceDeviceWatchdog.classifyWifi(
            "Front Door",
            "Hikvision"
        )

        assertEquals(DeviceCategory.CAMERA, match?.category)
        assertEquals(Severity.HIGH, match?.severity)
    }

    @Test
    fun espressifBleModuleIsInformational() {
        val match = SurveillanceDeviceWatchdog.classifyBle(
            "ESP32-Meter",
            "Espressif Inc."
        )

        assertEquals(DeviceCategory.IOT_DEVICE, match?.category)
        assertEquals(Severity.LOW, match?.severity)
    }

    @Test
    fun ftpOnNonRouterIsNotReportedAsCamera() {
        val matches = SurveillanceDeviceWatchdog.analyzeVulnerabilities(
            "Generic NAS",
            listOf(21)
        )

        assertEquals(DeviceCategory.VULNERABLE_DEVICE, matches.single().category)
    }

    @Test
    fun exposedRtspStillCountsAsCamera() {
        val matches = SurveillanceDeviceWatchdog.analyzeVulnerabilities(
            null,
            listOf(554)
        )

        assertEquals(DeviceCategory.CAMERA, matches.single().category)
    }
}
