package com.damon.wifiaudit.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class BleGattDecoderTest {

    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    @Test
    fun decodesBatteryPercentage() {
        assertEquals("75%", BleGattDecoder.decodeValue(uuid("2A19"), byteArrayOf(0x4B)))
    }

    @Test
    fun decodesTemperatureAsSignedCelsius() {
        assertEquals(
            "23.50 °C",
            BleGattDecoder.decodeValue(uuid("2A6E"), byteArrayOf(0x2E, 0x09))
        )
        assertEquals(
            "-5.00 °C",
            BleGattDecoder.decodeValue(uuid("2A6E"), byteArrayOf(0x0C, 0xFE.toByte()))
        )
    }

    @Test
    fun decodesConnectionParameters() {
        assertEquals(
            "Interval 10-20 ms, latency 0, timeout 2000 ms",
            BleGattDecoder.decodeValue(
                uuid("2A04"),
                byteArrayOf(0x08, 0x00, 0x10, 0x00, 0x00, 0x00, 0xC8.toByte(), 0x00)
            )
        )
    }

    @Test
    fun decodesPnpId() {
        assertEquals(
            "USB-IF vendor 0x1234, product 0x5678, version 0x0100",
            BleGattDecoder.decodeValue(
                uuid("2A50"),
                byteArrayOf(0x02, 0x34, 0x12, 0x78, 0x56, 0x00, 0x01)
            )
        )
    }

    @Test
    fun decodesBodySensorLocation() {
        assertEquals("Wrist", BleGattDecoder.decodeValue(uuid("2A38"), byteArrayOf(0x02)))
    }

    @Test
    fun decodesBloodPressureAtTheCorrectUuid() {
        assertEquals(
            "120/80 mmHg",
            BleGattDecoder.decodeValue(
                uuid("2A35"),
                byteArrayOf(
                    0x00, 0x78, 0x00,
                    0x50, 0x00, 0x5A, 0x00
                )
            )
        )
    }

    @Test
    fun decodesWeightMeasurementAtTheCorrectUuid() {
        assertEquals(
            "3.5 kg",
            BleGattDecoder.decodeValue(uuid("2A9D"), byteArrayOf(0x00, 0xBC.toByte(), 0x02))
        )
    }

    @Test
    fun decodesTimeFields() {
        assertEquals("Monday", BleGattDecoder.decodeValue(uuid("2A09"), byteArrayOf(0x01)))
        assertEquals(
            "UTC+02:00",
            BleGattDecoder.decodeValue(uuid("2A0F"), byteArrayOf(0x08, 0x00))
        )
    }

    @Test
    fun leavesUnknownBinaryVendorDataRaw() {
        assertNull(BleGattDecoder.decodeValue(uuid("FFF1"), byteArrayOf(0x01)))
    }

    @Test
    fun decodesPrintableCustomPayloadsAsText() {
        assertEquals(
            "hello",
            BleGattDecoder.decodeValue(uuid("FFF1"), "hello".toByteArray())
        )
    }
}
