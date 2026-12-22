package me.kelstar.deskpad.uhid

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pure Kotlin Linux UHID protocol encoder & local daemon frame protocol.
 *
 * Linux kernel header reference: <linux/uhid.h>
 * struct uhid_event is __attribute__((__packed__)), little-endian on Android ARM64/x86_64.
 */
object UhidProtocol {
    const val UHID_DESTROY = 1
    const val UHID_START = 2
    const val UHID_STOP = 3
    const val UHID_OPEN = 4
    const val UHID_CLOSE = 5
    const val UHID_OUTPUT = 6
    const val UHID_CREATE2 = 11
    const val UHID_INPUT2 = 12

    const val BUS_USB: Short = 0x03
    const val BUS_VIRTUAL: Short = 0x06

    /** Deterministic physical port path used to bind the virtual mouse to the external AR display. */
    const val UHID_PHYS_PORT = "deskpad/mouse/0"

    const val UHID_DATA_MAX = 4096
    const val UHID_CREATE2_PACKET_SIZE = 4 + 128 + 64 + 64 + 2 + 2 + 4 + 4 + 4 + 4 + UHID_DATA_MAX // 4380
    const val MOUSE_REPORT_SIZE = 7

    /** Loopback TCP port used by UhidDaemonMain (allowed by SELinux between app and shell). */
    const val DAEMON_TCP_HOST = "127.0.0.1"
    const val DAEMON_TCP_PORT = 41937

    const val DAEMON_FRAME_SIZE = 9
    const val CMD_REPORT: Byte = 0x01
    const val CMD_PING: Byte = 0x02
    const val CMD_REBIND_EXTERNAL_DISPLAY: Byte = 0x03
    const val CMD_UNBIND_DISPLAY: Byte = 0x04
    const val CMD_SET_POINTER_SCALE: Byte = 0x05
    const val CMD_KEY_ACTION: Byte = 0x06
    const val CMD_HIDE_EXTERNAL_IME: Byte = 0x07
    const val CMD_RECENTER: Byte = 0x08
    const val CMD_SET_AUTO_LAUNCH: Byte = 0x09
    const val CMD_SHUTDOWN: Byte = 0x7F

    /** Ping/rebind response codes from UhidDaemonMain (lower nibble = status, upper nibble = USB debugging state) */
    const val ACK_NOT_READY: Int = 0
    const val ACK_READY_UNBOUND: Int = 1
    const val ACK_READY_BOUND_EXTERNAL: Int = 2

    const val ACK_STATUS_MASK: Int = 0x0F
    const val ACK_USB_MASK: Int = 0xF0
    const val ACK_USB_UNKNOWN: Int = 0x00
    const val ACK_USB_ENABLED: Int = 0x10
    const val ACK_USB_DISABLED: Int = 0x20

    data class DaemonAck(
        val status: Int,
        val usbDebuggingEnabled: Boolean?,
    ) {
        val isReady: Boolean
            get() = status == ACK_READY_UNBOUND || status == ACK_READY_BOUND_EXTERNAL

        val isBoundExternal: Boolean
            get() = status == ACK_READY_BOUND_EXTERNAL
    }

    fun encodeAck(status: Int, usbDebuggingEnabled: Boolean?): Int {
        val usbBits = when (usbDebuggingEnabled) {
            true -> ACK_USB_ENABLED
            false -> ACK_USB_DISABLED
            null -> ACK_USB_UNKNOWN
        }
        return (status and ACK_STATUS_MASK) or usbBits
    }

    fun decodeAck(rawByte: Int): DaemonAck? {
        if (rawByte < 0) return null
        val status = rawByte and ACK_STATUS_MASK
        val usb = when (rawByte and ACK_USB_MASK) {
            ACK_USB_ENABLED -> true
            ACK_USB_DISABLED -> false
            else -> null
        }
        return DaemonAck(status = status, usbDebuggingEnabled = usb)
    }

    /**
     * Standard 7-byte HID relative mouse descriptor:
     * - Byte 0: Buttons bitmask (Left=bit0, Right=bit1, Middle=bit2) + 5-bit padding
     * - Bytes 1..2: Relative X (signed 16-bit LE, -32767..32767)
     * - Bytes 3..4: Relative Y (signed 16-bit LE, -32767..32767)
     * - Byte 5: Vertical Wheel (signed 8-bit, -127..127)
     * - Byte 6: Horizontal Pan / AC Pan (signed 8-bit, -127..127)
     */
    val MOUSE_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05, 0x01,             // Usage Page (Generic Desktop)
        0x09, 0x02,             // Usage (Mouse)
        0xA1.toByte(), 0x01,    // Collection (Application)
        0x09, 0x01,             //   Usage (Pointer)
        0xA1.toByte(), 0x00,    //   Collection (Physical)

        // Buttons (3 bits) + 5 bits padding = Byte 0
        0x05, 0x09,             //     Usage Page (Button)
        0x19, 0x01,             //     Usage Minimum (Button 1 - Left)
        0x29, 0x03,             //     Usage Maximum (Button 3 - Middle)
        0x15, 0x00,             //     Logical Minimum (0)
        0x25, 0x01,             //     Logical Maximum (1)
        0x95.toByte(), 0x03,    //     Report Count (3)
        0x75, 0x01,             //     Report Size (1)
        0x81.toByte(), 0x02,    //     Input (Data, Variable, Absolute)
        0x95.toByte(), 0x01,    //     Report Count (1)
        0x75, 0x05,             //     Report Size (5)
        0x81.toByte(), 0x01,    //     Input (Constant)

        // Relative X & Y (16-bit signed each) = Bytes 1..4
        0x05, 0x01,             //     Usage Page (Generic Desktop)
        0x09, 0x30,             //     Usage (X)
        0x09, 0x31,             //     Usage (Y)
        0x16, 0x01, 0x80.toByte(), // Logical Minimum (-32767)
        0x26, 0xFF.toByte(), 0x7F, // Logical Maximum (32767)
        0x75, 0x10,             //     Report Size (16)
        0x95.toByte(), 0x02,    //     Report Count (2)
        0x81.toByte(), 0x06,    //     Input (Data, Variable, Relative)

        // Vertical scroll wheel (8-bit signed) = Byte 5
        0x09, 0x38,             //     Usage (Wheel)
        0x15, 0x81.toByte(),    //     Logical Minimum (-127)
        0x25, 0x7F,             //     Logical Maximum (127)
        0x75, 0x08,             //     Report Size (8)
        0x95.toByte(), 0x01,    //     Report Count (1)
        0x81.toByte(), 0x06,    //     Input (Data, Variable, Relative)

        // Horizontal scroll (AC Pan, 8-bit signed) = Byte 6
        0x05, 0x0C,             //     Usage Page (Consumer)
        0x0A, 0x38, 0x02,       //     Usage (AC Pan)
        0x15, 0x81.toByte(),    //     Logical Minimum (-127)
        0x25, 0x7F,             //     Logical Maximum (127)
        0x75, 0x08,             //     Report Size (8)
        0x95.toByte(), 0x01,    //     Report Count (1)
        0x81.toByte(), 0x06,    //     Input (Data, Variable, Relative)

        0xC0.toByte(),          //   End Collection
        0xC0.toByte(),          // End Collection
    )

    fun buildCreate2Packet(
        name: String = "DeskPad Mouse",
        phys: String = UHID_PHYS_PORT,
        uniq: String = "deskpad-uhid-1",
        descriptor: ByteArray = MOUSE_REPORT_DESCRIPTOR,
        bus: Short = BUS_VIRTUAL,
        vendorId: Int = 0x1209,
        productId: Int = 0xA401,
        version: Int = 1,
        country: Int = 0,
    ): ByteArray {
        require(descriptor.size <= UHID_DATA_MAX) { "Descriptor exceeds UHID_DATA_MAX" }
        val buf = ByteBuffer.allocate(UHID_CREATE2_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(UHID_CREATE2)
        putFixedAscii(buf, name, 128)
        putFixedAscii(buf, phys, 64)
        putFixedAscii(buf, uniq, 64)
        buf.putShort(descriptor.size.toShort())
        buf.putShort(bus)
        buf.putInt(vendorId)
        buf.putInt(productId)
        buf.putInt(version)
        buf.putInt(country)
        buf.put(descriptor)
        return buf.array()
    }

    fun buildMouseInput2Packet(
        buttons: Int,
        dx: Int,
        dy: Int,
        wheelV: Int = 0,
        wheelH: Int = 0,
    ): ByteArray {
        val clampedDx = dx.coerceIn(-32767, 32767).toShort()
        val clampedDy = dy.coerceIn(-32767, 32767).toShort()
        val clampedV = wheelV.coerceIn(-127, 127).toByte()
        val clampedH = wheelH.coerceIn(-127, 127).toByte()

        val buf = ByteBuffer.allocate(4 + 2 + MOUSE_REPORT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(UHID_INPUT2)
        buf.putShort(MOUSE_REPORT_SIZE.toShort())
        buf.put((buttons and 0x07).toByte())
        buf.putShort(clampedDx)
        buf.putShort(clampedDy)
        buf.put(clampedV)
        buf.put(clampedH)
        return buf.array()
    }

    fun buildDestroyPacket(): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(UHID_DESTROY)
            .array()
    }

    fun encodeDaemonFrame(
        cmd: Byte,
        buttons: Int = 0,
        dx: Int = 0,
        dy: Int = 0,
        wheelV: Int = 0,
        wheelH: Int = 0,
    ): ByteArray {
        val buf = ByteBuffer.allocate(DAEMON_FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(cmd)
        buf.put((buttons and 0x07).toByte())
        buf.putShort(dx.coerceIn(-32767, 32767).toShort())
        buf.putShort(dy.coerceIn(-32767, 32767).toShort())
        buf.put(wheelV.coerceIn(-127, 127).toByte())
        buf.put(wheelH.coerceIn(-127, 127).toByte())
        buf.put(0)
        return buf.array()
    }

    data class DaemonFrame(
        val cmd: Byte,
        val buttons: Int,
        val dx: Int,
        val dy: Int,
        val wheelV: Int,
        val wheelH: Int,
    )

    fun decodeDaemonFrame(bytes: ByteArray): DaemonFrame {
        require(bytes.size >= DAEMON_FRAME_SIZE) { "Frame too short: ${bytes.size}" }
        val buf = ByteBuffer.wrap(bytes, 0, DAEMON_FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = buf.get()
        val buttons = buf.get().toInt() and 0x07
        val dx = buf.short.toInt()
        val dy = buf.short.toInt()
        val wheelV = buf.get().toInt()
        val wheelH = buf.get().toInt()
        return DaemonFrame(cmd, buttons, dx, dy, wheelV, wheelH)
    }

    private fun putFixedAscii(buf: ByteBuffer, value: String, fieldSize: Int) {
        val start = buf.position()
        val raw = value.toByteArray(Charsets.UTF_8)
        val copyLen = minOf(raw.size, fieldSize - 1)
        buf.put(raw, 0, copyLen)
        buf.position(start + fieldSize)
    }
}

/**
 * Preserves fractional sub-pixel movement and scroll deltas across frames
 * so slow, precise pointing never stalls due to integer truncation.
 */
class SubpixelAccumulator {
    private var remX = 0f
    private var remY = 0f

    fun accumulate(dx: Float, dy: Float): Pair<Int, Int> {
        remX += dx
        remY += dy
        val ix = remX.roundToInt()
        val iy = remY.roundToInt()
        remX -= ix
        remY -= iy
        return ix to iy
    }

    fun reset() {
        remX = 0f
        remY = 0f
    }
}
