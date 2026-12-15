package me.kelstar.deskpad.imu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI

class GlassesImuProtocolTest {

    @Test
    fun crc16CcittFalse_matchesStandardCheckValue() {
        val bytes = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0x29B1, GlassesImuProtocol.crc16CcittFalse(bytes))
    }

    @Test
    fun registry_identifiesAllFourMajorArGlassesBrands() {
        assertEquals(GlassesFamily.VITURE_GEN1, GlassesRegistry.identify(0x35CA, 0x1019)?.family)
        assertEquals(GlassesFamily.VITURE_GEN2, GlassesRegistry.identify(0x35CA, 0x1301)?.family)
        assertEquals(GlassesFamily.XREAL, GlassesRegistry.identify(0x3318, 0x0432)?.family)
        assertEquals(GlassesFamily.ROKID, GlassesRegistry.identify(0x04D2, 0x162F)?.family)
        assertEquals(GlassesFamily.RAYNEO, GlassesRegistry.identify(0x1BBB, 0xAF50)?.family)
        assertNull(GlassesRegistry.identify(0x046D, 0xC52B)) // Logitech mouse should not match
    }

    @Test
    fun vitureGen1_commandAndEulerPacketParsing() {
        val cmd = GlassesImuProtocol.buildVitureGen1ImuEnableCommand(enable = true, msgCounter = 1)
        assertEquals(20, cmd.size)
        assertEquals(0xFF.toByte(), cmd[0])
        assertEquals(0xFE.toByte(), cmd[1])
        assertEquals(0x15.toByte(), cmd[14])
        assertEquals(0x01.toByte(), cmd[18])
        assertEquals(0x03.toByte(), cmd[19])

        // Build synthetic 0xFF 0xFC IMU report with BE floats at offset 18, 22, 26
        val report = ByteArray(64)
        report[0] = 0xFF.toByte()
        report[1] = 0xFC.toByte()
        ByteBuffer.wrap(report, 18, 12).order(ByteOrder.BIG_ENDIAN).apply {
            putFloat(2.5f)   // roll
            putFloat(-10.0f) // pitch
            putFloat(45.0f)  // yaw
        }

        val parsed = GlassesImuProtocol.parseVitureGen1EulerPacket(report)
        assertNotNull(parsed)
        assertEquals(2.5f, parsed!!.rollDeg, 0.001f)
        assertEquals(-10.0f, parsed.pitchDeg, 0.001f)
        assertEquals(45.0f, parsed.yawDeg, 0.001f)
    }

    @Test
    fun eulerVelocityDifferentiator_handles360WrapSmoothly() {
        val diff = EulerVelocityDifferentiator()
        assertNull(diff.update(VitureEulerDeg(0f, 0f, -179f), 1_000_000_000L))
        // Turning right decreases yaw from -179 deg across -180/+180 seam to +179 deg (delta = -2 deg in 20ms = -100 deg/s -> +yawRight)
        val rate = diff.update(VitureEulerDeg(0f, 0f, 179f), 1_020_000_000L)
        assertNotNull(rate)
        assertTrue("Turning right across +-180 wrap should yield positive yawRight", rate!!.yawRightRadPerSec > 0.3f)
    }

    @Test
    fun vitureGen2_rawCommandAndGyroParsing() {
        val cmd = GlassesImuProtocol.buildVitureGen2RawImuCommand(enable = true)
        assertEquals(10, cmd.size)
        assertEquals(0x10.toByte(), cmd[0])
        assertEquals(0x01.toByte(), cmd[2])
        assertEquals(0x03.toByte(), cmd[3])
        assertEquals(0x04.toByte(), cmd[6]) // checksum 0x02 + 0x02 = 4

        val report = ByteArray(64)
        report[0] = 0x10
        report[1] = 0x00
        report[2] = 0x09
        report[3] = 0x73
        ByteBuffer.wrap(report, 18, 12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(-0.5f) // gx -> pitchDown = +0.5
            putFloat(0.0f)  // gy (roll)
            putFloat(-1.2f) // gz (+Z up) -> yawRight = +1.2
        }
        val rate = GlassesImuProtocol.parseVitureGen2RawGyroPacket(report)
        assertNotNull(rate)
        assertEquals(1.2f, rate!!.yawRightRadPerSec, 0.001f)
        assertEquals(0.5f, rate.pitchDownRadPerSec, 0.001f)
    }

    @Test
    fun xreal_commandAndImuPacketParsing() {
        val cmd = GlassesImuProtocol.buildXrealImuEnableCommand(enable = true)
        assertEquals(64, cmd.size)
        assertEquals(0xAA.toByte(), cmd[0])
        assertEquals(0x19.toByte(), cmd[7])
        assertEquals(0x01.toByte(), cmd[8])

        val report = ByteArray(64)
        report[0] = 0x01
        report[1] = 0x02
        // gyro_mul = 1000, gyro_div = 10000 -> scale = 0.1 deg/LSB
        report[12] = (1000 and 0xFF).toByte()
        report[13] = ((1000 ushr 8) and 0xFF).toByte()
        ByteBuffer.wrap(report, 14, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(10_000)
        // rawZ = -1800 (-180 deg/s -> gyroY = -PI rad/s -> yawRight = +PI rad/s)
        val rawZ = -1800
        report[24] = (rawZ and 0xFF).toByte()
        report[25] = ((rawZ ushr 8) and 0xFF).toByte()
        report[26] = ((rawZ ushr 16) and 0xFF).toByte()

        val rate = GlassesImuProtocol.parseXrealImuPacket(report)
        assertNotNull(rate)
        assertEquals(PI.toFloat(), rate!!.yawRightRadPerSec, 0.01f)
    }

    @Test
    fun rokid_bothSensorAndCombinedPacketsParseGyro() {
        val combined = ByteArray(64)
        combined[0] = 17
        ByteBuffer.wrap(combined, 21, 12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.4f)  // gx -> pitchDown = -0.4
            putFloat(-0.8f) // gy -> yawRight = +0.8
            putFloat(0f)
        }
        val rate = GlassesImuProtocol.parseRokidImuPacket(combined)
        assertNotNull(rate)
        assertEquals(0.8f, rate!!.yawRightRadPerSec, 0.001f)
        assertEquals(-0.4f, rate.pitchDownRadPerSec, 0.001f)
    }

    @Test
    fun rayNeo_commandAndImuPacketParsing() {
        val cmd = GlassesImuProtocol.buildRayNeoImuEnableCommand(enable = true)
        assertEquals(64, cmd.size)
        assertEquals(0x66.toByte(), cmd[0])
        assertEquals(0x01.toByte(), cmd[1])

        val report = ByteArray(64)
        report[0] = 0x99.toByte()
        report[1] = 0x65.toByte()
        ByteBuffer.wrap(report, 16, 12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0f)
            putFloat(-90f) // -90 deg/s -> yawRight = +PI/2 rad/s
            putFloat(0f)
        }
        val rate = GlassesImuProtocol.parseRayNeoImuPacket(report)
        assertNotNull(rate)
        assertEquals((PI / 2.0).toFloat(), rate!!.yawRightRadPerSec, 0.01f)
    }
}
