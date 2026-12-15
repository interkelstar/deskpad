package me.kelstar.deskpad.imu

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs

enum class GlassesFamily {
    VITURE_GEN1,
    VITURE_GEN2,
    XREAL,
    ROKID,
    RAYNEO,
}

data class GlassesModelMatch(
    val family: GlassesFamily,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val isXrealUltra: Boolean = false,
)

/**
 * Angular velocity of the user's head/glasses in DeskPad's Air Mouse sign convention:
 * - [yawRightRadPerSec] > 0 means turning head/body to the RIGHT
 * - [pitchDownRadPerSec] > 0 means tilting head DOWN
 */
data class GlassesAngularRate(
    val yawRightRadPerSec: Float,
    val pitchDownRadPerSec: Float,
)

data class VitureEulerDeg(
    val rollDeg: Float,
    val pitchDeg: Float,
    val yawDeg: Float,
)

/**
 * Registry of open-source USB HID AR glasses families supported natively without vendor blobs.
 */
object GlassesRegistry {
    const val VID_VITURE = 0x35CA
    const val VID_XREAL = 0x3318
    const val VID_ROKID = 0x04D2
    const val VID_RAYNEO_TCL = 0x1BBB
    const val VID_RAYNEO_ALT = 0x0F65

    private val VITURE_GEN2_PIDS = setOf(0x1301)

    private val VITURE_MODEL_NAMES = mapOf(
        0x1011 to "VITURE One",
        0x1013 to "VITURE One",
        0x1017 to "VITURE One",
        0x1015 to "VITURE One Lite",
        0x101B to "VITURE One Lite",
        0x1019 to "VITURE Pro XR",
        0x101D to "VITURE Pro XR",
        0x1121 to "VITURE Luma Pro",
        0x1141 to "VITURE Luma Pro",
        0x1131 to "VITURE Luma",
        0x1301 to "VITURE Pro 2",
    )

    private val XREAL_MODEL_NAMES = mapOf(
        0x0424 to "XREAL Air",
        0x0428 to "XREAL Air 2",
        0x0432 to "XREAL Air 2 Pro",
        0x0426 to "XREAL Air 2 Ultra",
    )

    private val ROKID_MODEL_NAMES = mapOf(
        0x162F to "Rokid Air / Max",
        0x162D to "Rokid Max",
    )

    private val RAYNEO_PIDS = setOf(0xAF50)

    fun identify(vendorId: Int, productId: Int, productNameHint: String? = null): GlassesModelMatch? {
        return when (vendorId) {
            VID_VITURE -> {
                val family = if (productId in VITURE_GEN2_PIDS) {
                    GlassesFamily.VITURE_GEN2
                } else {
                    GlassesFamily.VITURE_GEN1
                }
                val name = VITURE_MODEL_NAMES[productId]
                    ?: productNameHint?.takeIf { it.isNotBlank() }
                    ?: "VITURE XR"
                GlassesModelMatch(family, name, vendorId, productId)
            }
            VID_XREAL -> {
                val name = XREAL_MODEL_NAMES[productId]
                    ?: productNameHint?.takeIf { it.isNotBlank() }
                    ?: "XREAL Air"
                GlassesModelMatch(
                    family = GlassesFamily.XREAL,
                    displayName = name,
                    vendorId = vendorId,
                    productId = productId,
                    isXrealUltra = productId == 0x0426,
                )
            }
            VID_ROKID -> {
                val name = ROKID_MODEL_NAMES[productId]
                    ?: productNameHint?.takeIf { it.isNotBlank() }
                    ?: "Rokid AR"
                GlassesModelMatch(GlassesFamily.ROKID, name, vendorId, productId)
            }
            VID_RAYNEO_TCL, VID_RAYNEO_ALT -> {
                if (productId in RAYNEO_PIDS) {
                    val name = productNameHint?.takeIf { it.isNotBlank() } ?: "RayNeo Air"
                    GlassesModelMatch(GlassesFamily.RAYNEO, name, vendorId, productId)
                } else {
                    null
                }
            }
            else -> null
        }
    }
}

/**
 * Pure Kotlin USB HID packet encoders and IMU report parsers for:
 * - VITURE Gen1 (One, One Lite, Pro XR, Luma, Luma Pro)
 * - VITURE Gen2 (Pro 2)
 * - XREAL / Nreal (Air, Air 2, Air 2 Pro, Air 2 Ultra)
 * - Rokid (Air, Max, Max 2)
 * - RayNeo / TCL (Air 3S Pro, Air 4 Pro)
 */
object GlassesImuProtocol {

    private const val DEG_TO_RAD = (PI / 180.0).toFloat()

    // -------------------------------------------------------------------------
    // CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF, no reflection, no final XOR)
    // -------------------------------------------------------------------------
    private val CRC16_TABLE = IntArray(256) { i ->
        var crc = i shl 8
        repeat(8) {
            crc = if ((crc and 0x8000) != 0) {
                ((crc shl 1) xor 0x1021) and 0xFFFF
            } else {
                (crc shl 1) and 0xFFFF
            }
        }
        crc
    }

    fun crc16CcittFalse(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until (offset + length)) {
            val idx = ((crc ushr 8) xor (data[i].toInt() and 0xFF)) and 0xFF
            crc = ((crc shl 8) xor CRC16_TABLE[idx]) and 0xFFFF
        }
        return crc
    }

    // -------------------------------------------------------------------------
    // 1. VITURE Gen1 (VID 0x35CA: One / One Lite / Pro XR / Luma)
    // -------------------------------------------------------------------------

    /**
     * Builds the 20-byte Viture Gen1 MCU command packet (cmdId = 0x0015, data = [0x01 / 0x00]).
     */
    fun buildVitureGen1ImuEnableCommand(enable: Boolean, msgCounter: Int = 1): ByteArray {
        val dataByte: Byte = if (enable) 0x01 else 0x00
        val packet = ByteArray(20)
        // Header: 0xFF 0xFE (MCU command)
        packet[0] = 0xFF.toByte()
        packet[1] = 0xFE.toByte()
        // Payload length (LE) from offset 6..19 = 14 bytes (8 reserved + 2 cmd + 2 counter + 1 data + 1 end)
        val payloadLen = 14
        packet[4] = (payloadLen and 0xFF).toByte()
        packet[5] = ((payloadLen ushr 8) and 0xFF).toByte()
        // Reserved bytes 6..13 = 0
        // Command ID 0x0015 (LE) at 14..15
        packet[14] = 0x15
        packet[15] = 0x00
        // Message counter (LE) at 16..17
        packet[16] = (msgCounter and 0xFF).toByte()
        packet[17] = ((msgCounter ushr 8) and 0xFF).toByte()
        // Data byte at 18
        packet[18] = dataByte
        // End marker at 19
        packet[19] = 0x03
        // CRC-16-CCITT (BE) over bytes 4..19 placed at 2..3
        val crc = crc16CcittFalse(packet, 4, packet.size - 4)
        packet[2] = ((crc ushr 8) and 0xFF).toByte()
        packet[3] = (crc and 0xFF).toByte()
        return packet
    }

    /**
     * Parses a Viture Gen1 IMU packet (header 0xFF 0xFC, payload at offset 18, 3x BE float32 degrees).
     * Per verified WebHID/SDK captures:
     * - raw0 (offset 18): physical roll (deg)
     * - raw1 (offset 22): physical pitch (deg, +down / -up)
     * - raw2 (offset 26): physical yaw (deg, +left / -right)
     */
    fun parseVitureGen1EulerPacket(bytes: ByteArray, length: Int = bytes.size): VitureEulerDeg? {
        if (length < 30) return null
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xFC.toByte()) return null
        val roll = readFloatBE(bytes, 18)
        val pitch = readFloatBE(bytes, 22)
        val yaw = readFloatBE(bytes, 26)
        if (!roll.isFinite() || !pitch.isFinite() || !yaw.isFinite()) return null
        if (abs(roll) > 180.5f || abs(pitch) > 180.5f || abs(yaw) > 180.5f) return null
        return VitureEulerDeg(rollDeg = roll, pitchDeg = pitch, yawDeg = yaw)
    }

    // -------------------------------------------------------------------------
    // 2. VITURE Gen2 (VID 0x35CA, PID 0x1301: Pro 2)
    // -------------------------------------------------------------------------

    /**
     * Builds Viture Gen2 IMU control command (MsgID 0x0301, raw stream 0x02 @ 120Hz = 0x02).
     */
    fun buildVitureGen2RawImuCommand(enable: Boolean): ByteArray {
        val stream: Byte = if (enable) 0x02 else 0x00
        val rate: Byte = if (enable) 0x02 else 0x00
        val sum = (stream.toInt() and 0xFF) + (rate.toInt() and 0xFF)
        return byteArrayOf(
            0x10, 0x00, // Preamble 0x0010 (LE)
            0x01, 0x03, // MsgID 0x0301 (LE)
            0x02, 0x00, // PayloadLen = 2 (LE)
            (sum and 0xFF).toByte(), ((sum ushr 8) and 0xFF).toByte(), // Checksum = byte sum (LE)
            stream,
            rate,
        )
    }

    /**
     * Parses Viture Gen2 raw IMU event (Preamble 0x0010, MsgID 0x7309, gyro f32[3] rad/s @ frame offset 18).
     */
    fun parseVitureGen2RawGyroPacket(bytes: ByteArray, length: Int = bytes.size): GlassesAngularRate? {
        if (length < 30) return null
        if (bytes[0] != 0x10.toByte() || bytes[1] != 0x00.toByte()) return null
        if (bytes[2] != 0x09.toByte() || bytes[3] != 0x73.toByte()) return null
        val gx = readFloatLE(bytes, 18)
        val gy = readFloatLE(bytes, 22)
        val gz = readFloatLE(bytes, 26)
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return null
        if (abs(gx) > 25f || abs(gy) > 25f || abs(gz) > 25f) return null
        // VITURE Gen2 (Pro 2): gravity aligns with -Z (so +Z is UP = yaw axis, +X is pitch axis)
        return GlassesAngularRate(
            yawRightRadPerSec = -gz,
            pitchDownRadPerSec = -gx,
        )
    }

    // -------------------------------------------------------------------------
    // 3. XREAL / Nreal (VID 0x3318: Air / Air 2 / Air 2 Pro / Air 2 Ultra)
    // -------------------------------------------------------------------------

    /**
     * Builds the 64-byte XREAL ImuPacket for cmd_id 0x19 (IMU stream enable/disable).
     */
    fun buildXrealImuEnableCommand(enable: Boolean): ByteArray {
        val packet = ByteArray(64)
        packet[0] = 0xAA.toByte()
        // length (LE u16 at offset 5..6) = data.size (1) + 3 = 4
        val len = 4
        packet[5] = (len and 0xFF).toByte()
        packet[6] = ((len ushr 8) and 0xFF).toByte()
        packet[7] = 0x19 // cmd_id: set IMU stream
        packet[8] = if (enable) 0x01 else 0x00
        val crc = CRC32().apply { update(packet, 5, len) }.value
        packet[1] = (crc and 0xFF).toByte()
        packet[2] = ((crc ushr 8) and 0xFF).toByte()
        packet[3] = ((crc ushr 16) and 0xFF).toByte()
        packet[4] = ((crc ushr 24) and 0xFF).toByte()
        return packet
    }

    /**
     * Parses XREAL IMU report (packet[0]==1, packet[1]==2; gyro_mul u16 @12, gyro_div u32 @14,
     * gyro x/y/z signed i24 LE @18, 21, 24).
     */
    fun parseXrealImuPacket(bytes: ByteArray, length: Int = bytes.size): GlassesAngularRate? {
        if (length < 27) return null
        if (bytes[0] != 0x01.toByte() || bytes[1] != 0x02.toByte()) return null
        val gyroMul = readUInt16LE(bytes, 12).toFloat()
        val gyroDiv = readUInt32LE(bytes, 14).toFloat()
        if (gyroDiv <= 0f || gyroMul <= 0f) return null
        val scale = (gyroMul / gyroDiv) * DEG_TO_RAD
        val rawX = readInt24LE(bytes, 18).toFloat()
        val rawY = readInt24LE(bytes, 21).toFloat()
        val rawZ = readInt24LE(bytes, 24).toFloat()
        // Per ar-drivers-rs nreal_air.rs:
        // gx = -rawX * scale (pitch around +X right), gy = +rawZ * scale (yaw around +Y up)
        val gyroX = -rawX * scale
        val gyroY = rawZ * scale
        if (!gyroX.isFinite() || !gyroY.isFinite()) return null
        if (abs(gyroX) > 25f || abs(gyroY) > 25f) return null
        return GlassesAngularRate(
            yawRightRadPerSec = -gyroY,
            pitchDownRadPerSec = -gyroX,
        )
    }

    // -------------------------------------------------------------------------
    // 4. Rokid (VID 0x04D2: Air / Max / Max 2)
    // -------------------------------------------------------------------------

    /**
     * Parses Rokid HID interrupt reports:
     * - packet[0] == 4 (SensorPacket) with sensor_type == 2 (gyroscope): 3x f32 LE rad/s at offset 21
     * - packet[0] == 17 (CombinedPacket): gyroscope 3x f32 LE rad/s at offset 21
     */
    fun parseRokidImuPacket(bytes: ByteArray, length: Int = bytes.size): GlassesAngularRate? {
        if (length < 33) return null
        val type = bytes[0].toInt() and 0xFF
        val hasGyro = when (type) {
            4 -> (bytes[1].toInt() and 0xFF) == 2
            17 -> true
            else -> false
        }
        if (!hasGyro) return null
        val gx = readFloatLE(bytes, 21)
        val gy = readFloatLE(bytes, 25)
        if (!gx.isFinite() || !gy.isFinite()) return null
        if (abs(gx) > 25f || abs(gy) > 25f) return null
        return GlassesAngularRate(
            yawRightRadPerSec = -gy,
            pitchDownRadPerSec = -gx,
        )
    }

    // -------------------------------------------------------------------------
    // 5. RayNeo / TCL (VID 0x1BBB / 0x0F65, PID 0xAF50: Air 3S Pro / Air 4 Pro)
    // -------------------------------------------------------------------------

    fun buildRayNeoImuEnableCommand(enable: Boolean): ByteArray {
        val packet = ByteArray(64)
        packet[0] = 0x66
        packet[1] = if (enable) 0x01 else 0x02
        return packet
    }

    /**
     * Parses RayNeo IMU report (frame[0]==0x99, frame[1]==0x65, gyro 3x f32 LE deg/s at offset 16).
     */
    fun parseRayNeoImuPacket(bytes: ByteArray, length: Int = bytes.size): GlassesAngularRate? {
        if (length < 28) return null
        if (bytes[0] != 0x99.toByte() || bytes[1] != 0x65.toByte()) return null
        val gxRad = readFloatLE(bytes, 16) * DEG_TO_RAD
        val gyRad = readFloatLE(bytes, 20) * DEG_TO_RAD
        if (!gxRad.isFinite() || !gyRad.isFinite()) return null
        if (abs(gxRad) > 25f || abs(gyRad) > 25f) return null
        return GlassesAngularRate(
            yawRightRadPerSec = -gyRad,
            pitchDownRadPerSec = -gxRad,
        )
    }

    // -------------------------------------------------------------------------
    // Little/Big-Endian binary helpers
    // -------------------------------------------------------------------------

    private fun readFloatBE(bytes: ByteArray, offset: Int): Float =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).float

    private fun readFloatLE(bytes: ByteArray, offset: Int): Float =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readInt24LE(bytes: ByteArray, offset: Int): Int {
        val raw = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)
        // Sign-extend 24-bit integer to 32-bit signed int
        return if ((raw and 0x800000) != 0) raw or -0x1000000 else raw
    }
}

/**
 * Differentiates consecutive Viture Gen1 Euler angles (in degrees, with ±180° wrap handling)
 * into smooth angular velocity in rad/s matching AirMouseEngine's sign convention.
 */
class EulerVelocityDifferentiator {
    private var hasPrev = false
    private var prevYawDeg = 0f
    private var prevPitchDeg = 0f
    private var prevTimeNs = 0L

    private var smoothYaw = 0f
    private var smoothPitch = 0f

    fun reset() {
        hasPrev = false
        smoothYaw = 0f
        smoothPitch = 0f
    }

    fun update(euler: VitureEulerDeg, timestampNs: Long): GlassesAngularRate? {
        if (!hasPrev) {
            hasPrev = true
            prevYawDeg = euler.yawDeg
            prevPitchDeg = euler.pitchDeg
            prevTimeNs = timestampNs
            return null
        }
        val dtSec = (timestampNs - prevTimeNs) / 1_000_000_000f
        prevTimeNs = timestampNs
        if (dtSec <= 0.0005f || dtSec > 0.25f) {
            prevYawDeg = euler.yawDeg
            prevPitchDeg = euler.pitchDeg
            return null
        }
        val dYawDeg = wrapDeltaDeg(euler.yawDeg - prevYawDeg)
        val dPitchDeg = wrapDeltaDeg(euler.pitchDeg - prevPitchDeg)
        prevYawDeg = euler.yawDeg
        prevPitchDeg = euler.pitchDeg

        // Viture Gen1: +yawDeg is left, so turning right is -dYawDeg; +pitchDeg is down
        val degToRad = (PI / 180.0).toFloat()
        val rawYawRight = (-dYawDeg * degToRad / dtSec).coerceIn(-12f, 12f)
        val rawPitchDown = (dPitchDeg * degToRad / dtSec).coerceIn(-12f, 12f)

        // Light EMA smoothing (alpha=0.35) to remove quantization ripple from differentiated Euler angles
        smoothYaw += (rawYawRight - smoothYaw) * 0.35f
        smoothPitch += (rawPitchDown - smoothPitch) * 0.35f
        return GlassesAngularRate(smoothYaw, smoothPitch)
    }

    companion object {
        fun wrapDeltaDeg(delta: Float): Float {
            var d = delta
            while (d > 180f) d -= 360f
            while (d < -180f) d += 360f
            return d
        }
    }
}

/**
 * Lightweight stillness bias filter for raw-gyro AR glasses (XREAL, Rokid, RayNeo, Viture Gen2).
 */
class GlassesGyroBiasFilter {
    private var biasYaw = 0f
    private var biasPitch = 0f

    fun reset() {
        biasYaw = 0f
        biasPitch = 0f
    }

    fun filter(raw: GlassesAngularRate): GlassesAngularRate {
        if (abs(raw.yawRightRadPerSec) < 0.06f && abs(raw.pitchDownRadPerSec) < 0.06f) {
            biasYaw += (raw.yawRightRadPerSec - biasYaw) * 0.02f
            biasPitch += (raw.pitchDownRadPerSec - biasPitch) * 0.02f
        }
        return GlassesAngularRate(
            yawRightRadPerSec = raw.yawRightRadPerSec - biasYaw,
            pitchDownRadPerSec = raw.pitchDownRadPerSec - biasPitch,
        )
    }
}
