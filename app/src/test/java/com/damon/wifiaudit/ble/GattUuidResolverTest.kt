package com.damon.wifiaudit.ble

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class GattUuidResolverTest {

    private fun uuid(value: String) = UUID.fromString(value)

    @Test
    fun vendorSpecificRangeIsNotLabeledAsBluetoothSig() {
        assertEquals(
            "Vendor-specific Service (0xFFF3)",
            GattUuidResolver.serviceFallbackName(
                uuid("0000fff3-0000-1000-8000-00805f9b34fb")
            )
        )
        assertEquals(
            "Vendor-specific Characteristic (0xFFF4)",
            GattUuidResolver.characteristicFallbackName(
                uuid("0000fff4-0000-1000-8000-00805f9b34fb")
            )
        )
    }

    @Test
    fun knownUartAndFirmwareUpdateProfilesHaveReadableNames() {
        assertEquals(
            "Vendor UART Service",
            GattUuidResolver.serviceFallbackName(
                uuid("0000fff0-0000-1000-8000-00805f9b34fb")
            )
        )
        assertEquals(
            "Vendor UART Notify",
            GattUuidResolver.characteristicFallbackName(
                uuid("0000fff1-0000-1000-8000-00805f9b34fb")
            )
        )
        assertEquals(
            "TI OAD Firmware Update",
            GattUuidResolver.serviceFallbackName(
                uuid("f000ffc0-0451-4000-b000-000000000000")
            )
        )
        assertEquals(
            "TI OAD Image Identify",
            GattUuidResolver.characteristicFallbackName(
                uuid("f000ffc1-0451-4000-b000-000000000000")
            )
        )
    }

    @Test
    fun tiStyleVendorUartProfileUsesRoleNames() {
        assertEquals(
            "Vendor UART Service",
            GattUuidResolver.serviceFallbackName(
                uuid("f000ffe0-0451-4000-b000-000000000000")
            )
        )
        assertEquals(
            "Vendor UART Write",
            GattUuidResolver.characteristicFallbackName(
                uuid("f000ffe1-0451-4000-b000-000000000000")
            )
        )
        assertEquals(
            "Vendor UART Notify",
            GattUuidResolver.characteristicFallbackName(
                uuid("f000ffe2-0451-4000-b000-000000000000")
            )
        )
    }

    @Test
    fun assignedSigUuidStillUsesItsName() {
        assertEquals(
            "Generic Attribute",
            GattUuidResolver.serviceFallbackName(
                uuid("00001801-0000-1000-8000-00805f9b34fb")
            )
        )
    }

    @Test
    fun customUuidBadgeShowsDistinguishingSuffix() {
        assertEquals(
            "…FFC0",
            GattUuidResolver.displayId(
                uuid("f000ffc0-0451-4000-b000-000000000000")
            )
        )
    }

    @Test
    fun firmwareUpdateTriggerIsAWarningNotABootloaderClaim() {
        val flags = BleGattDecoder.assessSecurity(
            charUuid = uuid("8ec90003-f315-4f60-9fb8-838830daea50"),
            serviceUuid = uuid("0000fe59-0000-1000-8000-00805f9b34fb"),
            properties = 0x08
        )

        val flag = flags.single { it.title == "Firmware Update Endpoint" }
        assertEquals(BleGattDecoder.SecurityFlag.Severity.WARNING, flag.severity)
    }

    @Test
    fun dfuDataEndpointIsNotFlaggedAsAnUpdateTrigger() {
        val flags = BleGattDecoder.assessSecurity(
            charUuid = uuid("8ec90002-f315-4f60-9fb8-838830daea50"),
            serviceUuid = uuid("0000fe59-0000-1000-8000-00805f9b34fb"),
            properties = 0x04
        )

        assertEquals(listOf("Write Without Response"), flags.map { it.title })
    }

    @Test
    fun writeWithoutResponseIsInformational() {
        val flags = BleGattDecoder.assessSecurity(
            charUuid = uuid("f000ffc1-0451-4000-b000-000000000000"),
            serviceUuid = uuid("f000ffc0-0451-4000-b000-000000000000"),
            properties = 0x04
        )

        val flag = flags.single { it.title == "Write Without Response" }
        assertEquals(BleGattDecoder.SecurityFlag.Severity.INFO, flag.severity)
    }
}
