package me.kelstar.deskpad.uhid

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.FileDescriptor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure Kotlin virtual kernel HID mouse using Linux /dev/uhid.
 * Must run in a shell (UID 2000, GID uhid) or root process — e.g. Shizuku UserService
 * or DeskPad's own app_process UhidDaemonMain.
 */
class UhidVirtualMouse(
    private val deviceName: String = "DeskPad Mouse",
) {
    private val lock = Any()
    private var fd: FileDescriptor? = null
    private val openFlag = AtomicBoolean(false)
    private var drainThread: Thread? = null

    val isOpen: Boolean
        get() = openFlag.get()

    fun open(): Boolean {
        synchronized(lock) {
            if (openFlag.get()) return true
            return try {
                val descriptor = Os.open("/dev/uhid", OsConstants.O_RDWR, 0)
                // Assign immediately so closeInternal() always closes the FD if writeAll() fails
                fd = descriptor
                val createPacket = UhidProtocol.buildCreate2Packet(name = deviceName)
                writeAll(descriptor, createPacket)
                openFlag.set(true)
                startEventDrainLoop(descriptor)
                Log.i(TAG, "Opened /dev/uhid virtual mouse '$deviceName'")
                true
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to open /dev/uhid: ${e.message}", e)
                closeInternal()
                false
            }
        }
    }

    fun sendReport(
        buttons: Int,
        dx: Int,
        dy: Int,
        wheelV: Int = 0,
        wheelH: Int = 0,
    ): Boolean {
        synchronized(lock) {
            val descriptor = fd ?: return false
            if (!openFlag.get()) return false
            return try {
                val packet = UhidProtocol.buildMouseInput2Packet(
                    buttons = buttons,
                    dx = dx,
                    dy = dy,
                    wheelV = wheelV,
                    wheelH = wheelH,
                )
                writeAll(descriptor, packet)
                true
            } catch (e: Throwable) {
                Log.e(TAG, "Failed writing UHID_INPUT2: ${e.message}")
                false
            }
        }
    }

    fun close() {
        synchronized(lock) {
            closeInternal()
        }
    }

    private fun closeInternal() {
        openFlag.set(false)
        val descriptor = fd
        fd = null
        if (descriptor != null) {
            try {
                writeAll(descriptor, UhidProtocol.buildDestroyPacket())
            } catch (_: Throwable) {
                // Ignore errors during teardown
            }
            try {
                Os.close(descriptor)
            } catch (_: Throwable) {
                // Ignore
            }
        }
        drainThread?.interrupt()
        drainThread = null
    }

    private fun startEventDrainLoop(descriptor: FileDescriptor) {
        drainThread = Thread({
            val buf = ByteArray(4380)
            while (openFlag.get() && !Thread.currentThread().isInterrupted) {
                try {
                    val n = Os.read(descriptor, buf, 0, buf.size)
                    if (n <= 0) break
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) {
                        continue
                    }
                    break
                } catch (_: Throwable) {
                    break
                }
            }
        }, "uhid-drain").apply {
            isDaemon = true
            start()
        }
    }

    private fun writeAll(descriptor: FileDescriptor, data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val written = Os.write(descriptor, data, offset, data.size - offset)
            if (written <= 0) {
                throw IllegalStateException("Short write to /dev/uhid ($written)")
            }
            offset += written
        }
    }

    companion object {
        private const val TAG = "UhidVirtualMouse"
    }
}
