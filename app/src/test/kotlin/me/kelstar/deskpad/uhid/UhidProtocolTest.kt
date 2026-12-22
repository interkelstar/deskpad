package me.kelstar.deskpad.uhid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UhidProtocolTest {

    @Test
    fun create2Packet_hasExpectedLinuxStructSizeAndHeader() {
        val packet = UhidProtocol.buildCreate2Packet(name = "DeskPad Mouse")
        assertEquals(UhidProtocol.UHID_CREATE2_PACKET_SIZE, packet.size)

        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(UhidProtocol.UHID_CREATE2, buf.int)

        val nameBytes = ByteArray(13)
        buf.get(nameBytes)
        assertEquals("DeskPad Mouse", String(nameBytes, Charsets.UTF_8))

        // phys at offset 4 + 128 = 132
        buf.position(132)
        val physBytes = ByteArray(UhidProtocol.UHID_PHYS_PORT.length)
        buf.get(physBytes)
        assertEquals(UhidProtocol.UHID_PHYS_PORT, String(physBytes, Charsets.UTF_8))

        // rd_size at offset 4 + 128 + 64 + 64 = 260
        buf.position(260)
        assertEquals(UhidProtocol.MOUSE_REPORT_DESCRIPTOR.size.toShort(), buf.short)
        assertEquals(UhidProtocol.BUS_VIRTUAL, buf.short)
    }

    @Test
    fun mouseInput2Packet_encodesButtonsDeltasAndScroll() {
        val packet = UhidProtocol.buildMouseInput2Packet(
            buttons = 0x01,
            dx = -120,
            dy = 450,
            wheelV = -3,
            wheelH = 2,
        )
        assertEquals(4 + 2 + UhidProtocol.MOUSE_REPORT_SIZE, packet.size)

        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(UhidProtocol.UHID_INPUT2, buf.int)
        assertEquals(UhidProtocol.MOUSE_REPORT_SIZE.toShort(), buf.short)
        assertEquals(0x01.toByte(), buf.get())
        assertEquals((-120).toShort(), buf.short)
        assertEquals(450.toShort(), buf.short)
        assertEquals((-3).toByte(), buf.get())
        assertEquals(2.toByte(), buf.get())
    }

    @Test
    fun daemonFrame_roundTripsCleanly() {
        val encoded = UhidProtocol.encodeDaemonFrame(
            cmd = UhidProtocol.CMD_REPORT,
            buttons = 0x03,
            dx = 1024,
            dy = -512,
            wheelV = 5,
            wheelH = -4,
        )
        val decoded = UhidProtocol.decodeDaemonFrame(encoded)
        assertEquals(UhidProtocol.CMD_REPORT, decoded.cmd)
        assertEquals(0x03, decoded.buttons)
        assertEquals(1024, decoded.dx)
        assertEquals(-512, decoded.dy)
        assertEquals(5, decoded.wheelV)
        assertEquals(-4, decoded.wheelH)
    }

    @Test
    fun subpixelAccumulator_preservesFractionalMovement() {
        val acc = SubpixelAccumulator()
        var totalX = 0
        repeat(10) {
            val (ix, _) = acc.accumulate(0.3f, 0f)
            totalX += ix
        }
        assertEquals(3, totalX)
    }

    @Test
    fun daemonAck_encodesDecodesAndStaysBackwardCompatible() {
        // EOF must return null before bitmasking
        assertNull(UhidProtocol.decodeAck(-1))

        // Legacy raw ACKs (upper nibble 0x00 -> unknown USB debugging state)
        val legacyUnbound = UhidProtocol.decodeAck(UhidProtocol.ACK_READY_UNBOUND)!!
        assertTrue(legacyUnbound.isReady)
        assertFalse(legacyUnbound.isBoundExternal)
        assertNull(legacyUnbound.usbDebuggingEnabled)

        val legacyBound = UhidProtocol.decodeAck(UhidProtocol.ACK_READY_BOUND_EXTERNAL)!!
        assertTrue(legacyBound.isReady)
        assertTrue(legacyBound.isBoundExternal)
        assertNull(legacyBound.usbDebuggingEnabled)

        val notReady = UhidProtocol.decodeAck(UhidProtocol.ACK_NOT_READY)!!
        assertFalse(notReady.isReady)

        // Encoded ACKs with USB debugging state
        for (status in listOf(
            UhidProtocol.ACK_NOT_READY,
            UhidProtocol.ACK_READY_UNBOUND,
            UhidProtocol.ACK_READY_BOUND_EXTERNAL,
        )) {
            for (usb in listOf(true, false, null)) {
                val raw = UhidProtocol.encodeAck(status, usb)
                val decoded = UhidProtocol.decodeAck(raw)!!
                assertEquals(status, decoded.status)
                assertEquals(usb, decoded.usbDebuggingEnabled)
            }
        }
    }
}
