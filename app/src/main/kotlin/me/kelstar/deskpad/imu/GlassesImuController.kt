package me.kelstar.deskpad.imu

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import me.kelstar.deskpad.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface GlassesImuState {
    data object NotDetected : GlassesImuState
    data class PermissionRequired(val glassesName: String) : GlassesImuState
    data class Active(val glassesName: String) : GlassesImuState
    data class Error(val glassesName: String, val message: String) : GlassesImuState
}

/**
 * Universal Android USB Host IMU reader for popular USB-C AR glasses:
 * - VITURE (One, One Lite, Pro XR, Pro 2, Luma)
 * - XREAL / Nreal (Air, Air 2, Air 2 Pro, Air 2 Ultra)
 * - Rokid (Air, Max, Max 2)
 * - RayNeo / TCL (Air 3S Pro, Air 4 Pro)
 *
 * Exposes lock-free latest head angular velocity (yawRight, pitchDown in rad/s) for
 * AirMouseEngine's shared body-turn cancellation. Zero root, zero vendor binary blobs.
 */
class GlassesImuController(context: Context) {

    private data class TimedAngularRate(
        val yawRightRadPerSec: Float,
        val pitchDownRadPerSec: Float,
        val timestampNs: Long,
    )

    private class ReaderSession(
        val deviceId: Int,
        val active: AtomicBoolean = AtomicBoolean(true),
        @Volatile var thread: Thread? = null,
    )

    private val appContext = context.applicationContext
    private val usbManager: UsbManager? = appContext.getSystemService(UsbManager::class.java)

    private val _state = MutableStateFlow<GlassesImuState>(GlassesImuState.NotDetected)
    val state: StateFlow<GlassesImuState> = _state.asStateFlow()

    @Volatile
    private var latestSample: TimedAngularRate? = null

    @Volatile
    private var streamingDesired: Boolean = false

    @Volatile
    private var currentDevice: UsbDevice? = null

    @Volatile
    private var currentMatch: GlassesModelMatch? = null

    @Volatile
    private var currentSession: ReaderSession? = null

    // Single-threaded executor strictly serializes USB open / read / disable / close
    // so stopReader() never blocks the Main thread and a new session never races an exiting one.
    private val imuExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "deskpad-glasses-imu").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
    }

    private var receiverRegistered = false
    private var permissionRequestedForDeviceId: Int = -1

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    permissionRequestedForDeviceId = -1
                    refreshDevices(autoRequestPermission = streamingDesired)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val detached = getUsbDeviceExtra(intent)
                    if (detached == null || detached.deviceId == currentDevice?.deviceId) {
                        stopReader()
                        currentDevice = null
                        currentMatch = null
                        permissionRequestedForDeviceId = -1
                        refreshDevices(autoRequestPermission = false)
                    }
                }
                ACTION_USB_PERMISSION -> {
                    val device = getUsbDeviceExtra(intent)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    Log.i(TAG, "USB permission result: granted=$granted device=${device?.productName}")
                    if (granted && device != null) {
                        refreshDevices(autoRequestPermission = false)
                    } else {
                        val name = currentMatch?.displayName
                            ?: appContext.getString(R.string.glasses_fallback_name)
                        _state.value = GlassesImuState.PermissionRequired(name)
                    }
                }
            }
        }
    }

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(
            appContext,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
        refreshDevices(autoRequestPermission = false)
    }

    fun unregister() {
        stopStreaming()
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(usbReceiver) }
            receiverRegistered = false
        }
        imuExecutor.shutdownNow()
    }

    fun startStreaming(autoRequestPermission: Boolean = true) {
        streamingDesired = true
        refreshDevices(autoRequestPermission = autoRequestPermission)
    }

    fun stopStreaming() {
        streamingDesired = false
        stopReader()
        clearSample()
        val match = currentMatch
        val dev = currentDevice
        if (match != null && dev != null && usbManager != null) {
            if (!usbManager.hasPermission(dev)) {
                _state.value = GlassesImuState.PermissionRequired(match.displayName)
            }
        }
    }

    fun requestPermission() {
        val manager = usbManager ?: return
        val device = currentDevice ?: findSupportedDevice()?.first ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            appContext,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
            flags,
        )
        permissionRequestedForDeviceId = device.deviceId
        runCatching { manager.requestPermission(device, pi) }
    }

    /**
     * Lock-free atomic read of the latest glasses angular velocity for AirMouseEngine.
     * Returns (0f, 0f) automatically if no glasses are active or the last packet is >120ms old.
     */
    fun getLatestAngularRate(): Pair<Float, Float> {
        val sample = latestSample ?: return 0f to 0f
        if ((SystemClock.elapsedRealtimeNanos() - sample.timestampNs) > SAMPLE_EXPIRY_NS) {
            return 0f to 0f
        }
        return sample.yawRightRadPerSec to sample.pitchDownRadPerSec
    }

    fun refreshDevices(autoRequestPermission: Boolean) {
        val manager = usbManager
        if (manager == null) {
            _state.value = GlassesImuState.NotDetected
            return
        }
        val found = findSupportedDevice()
        if (found == null) {
            stopReader()
            currentDevice = null
            currentMatch = null
            _state.value = GlassesImuState.NotDetected
            return
        }

        val (device, match) = found
        currentDevice = device
        currentMatch = match

        if (!manager.hasPermission(device)) {
            stopReader()
            _state.value = GlassesImuState.PermissionRequired(match.displayName)
            if (autoRequestPermission && permissionRequestedForDeviceId != device.deviceId) {
                requestPermission()
            }
            return
        }

        if (streamingDesired) {
            startReader(device, match)
        } else {
            stopReader()
            _state.value = GlassesImuState.Active(match.displayName)
        }
    }

    private fun findSupportedDevice(): Pair<UsbDevice, GlassesModelMatch>? {
        val devices = usbManager?.deviceList?.values ?: return null
        for (device in devices) {
            val match = GlassesRegistry.identify(device.vendorId, device.productId, device.productName)
            if (match != null) {
                return device to match
            }
        }
        return null
    }

    private fun startReader(device: UsbDevice, match: GlassesModelMatch) {
        val existing = currentSession
        if (existing != null && existing.active.get() && existing.deviceId == device.deviceId) return
        if (imuExecutor.isShutdown) return
        stopReader()
        val manager = usbManager ?: return
        val session = ReaderSession(deviceId = device.deviceId)
        currentSession = session
        _state.value = GlassesImuState.Active(match.displayName)

        runCatching {
            imuExecutor.execute {
                if (!session.active.get() || currentSession !== session) return@execute
                session.thread = Thread.currentThread()
                try {
                    runReaderLoop(session, manager, device, match)
                } finally {
                    session.thread = null
                    // Clear interrupted flag before returning the worker thread to the executor pool
                    Thread.interrupted()
                }
            }
        }
    }

    private fun stopReader() {
        val prev = currentSession
        currentSession = null
        if (prev != null) {
            prev.active.set(false)
            prev.thread?.interrupt()
        }
        clearSample()
    }

    private fun clearSample() {
        latestSample = null
    }

    private fun runReaderLoop(
        session: ReaderSession,
        manager: UsbManager,
        device: UsbDevice,
        match: GlassesModelMatch,
    ) {
        val conn = manager.openDevice(device)
        if (conn == null) {
            Log.w(TAG, "Failed to open USB device ${match.displayName}")
            session.active.set(false)
            if (currentSession === session) {
                _state.value = GlassesImuState.Error(match.displayName, appContext.getString(R.string.err_usb_open_failed))
            }
            return
        }

        val claimedInterfaces = mutableListOf<UsbInterface>()
        try {
            val endpoints = resolveAndClaimInterfaces(conn, device, match, claimedInterfaces)
            if (endpoints == null) {
                Log.w(TAG, "No suitable HID IMU endpoint found on ${match.displayName}")
                if (currentSession === session) {
                    _state.value = GlassesImuState.Error(match.displayName, appContext.getString(R.string.err_usb_imu_not_found))
                }
                return
            }

            Log.i(
                TAG,
                "Opened ${match.displayName} (${match.family}): inEps=${endpoints.inEps.map { "0x${it.address.toString(16)}" }} " +
                    "outEps=${endpoints.outEps.map { "0x${it.address.toString(16)}" }} iface=${endpoints.controlInterfaceId}",
            )

            sendImuToggle(conn, match, endpoints, enable = true)

            val bufSize = endpoints.inEps.maxOf { it.maxPacketSize }.coerceIn(64, 512)
            val buf = ByteArray(bufSize)
            val eulerDiff = EulerVelocityDifferentiator()
            val biasFilter = GlassesGyroBiasFilter()
            var loggedPackets = 0
            var activeInEp: UsbEndpoint? = if (endpoints.inEps.size == 1) endpoints.inEps.first() else null
            var probeIdx = 0

            while (session.active.get() && currentSession === session && !Thread.currentThread().isInterrupted) {
                val ep = activeInEp ?: endpoints.inEps[probeIdx++ % endpoints.inEps.size]
                val timeout = if (activeInEp != null) READ_TIMEOUT_MS else 45
                val n = conn.bulkTransfer(ep, buf, buf.size, timeout)
                if (n <= 0) continue

                val nowNs = SystemClock.elapsedRealtimeNanos()
                val rate: GlassesAngularRate? = when (match.family) {
                    GlassesFamily.VITURE_GEN1 -> {
                        val euler = GlassesImuProtocol.parseVitureGen1EulerPacket(buf, n)
                        if (euler != null) {
                            if (activeInEp == null) {
                                activeInEp = ep
                                Log.i(TAG, "Locked onto Viture Gen1 IMU endpoint 0x${ep.address.toString(16)}")
                            }
                            if (loggedPackets < 4) {
                                Log.i(
                                    TAG,
                                    "Viture Gen1 Euler (ep=0x${ep.address.toString(16)}): " +
                                        "raw0(roll)=${"%.2f".format(euler.rollDeg)} " +
                                        "raw1(pitch)=${"%.2f".format(euler.pitchDeg)} " +
                                        "raw2(yaw)=${"%.2f".format(euler.yawDeg)}",
                                )
                            }
                            eulerDiff.update(euler, nowNs)
                        } else {
                            if (loggedPackets == 0) {
                                val hex = buf.take(minOf(n, 16)).joinToString(" ") { "%02x".format(it) }
                                Log.d(TAG, "Non-IMU packet on 0x${ep.address.toString(16)} ($n B): $hex")
                            }
                            null
                        }
                    }
                    GlassesFamily.VITURE_GEN2 -> {
                        GlassesImuProtocol.parseVitureGen2RawGyroPacket(buf, n)?.let { biasFilter.filter(it) }
                    }
                    GlassesFamily.XREAL -> {
                        GlassesImuProtocol.parseXrealImuPacket(buf, n)?.let { biasFilter.filter(it) }
                    }
                    GlassesFamily.ROKID -> {
                        GlassesImuProtocol.parseRokidImuPacket(buf, n)?.let { biasFilter.filter(it) }
                    }
                    GlassesFamily.RAYNEO -> {
                        GlassesImuProtocol.parseRayNeoImuPacket(buf, n)?.let { biasFilter.filter(it) }
                    }
                }

                if (rate != null && currentSession === session) {
                    if (activeInEp == null) {
                        activeInEp = ep
                    }
                    latestSample = TimedAngularRate(
                        yawRightRadPerSec = rate.yawRightRadPerSec,
                        pitchDownRadPerSec = rate.pitchDownRadPerSec,
                        timestampNs = nowNs,
                    )
                    if (loggedPackets < 6) {
                        loggedPackets++
                        Log.i(
                            TAG,
                            "${match.displayName} IMU #$loggedPackets: yawRight=${"%.3f".format(rate.yawRightRadPerSec)} " +
                                "pitchDown=${"%.3f".format(rate.pitchDownRadPerSec)} rad/s",
                        )
                    }
                }
            }

            // Gracefully turn IMU stream back off when stopping so glasses don't waste power
            runCatching { sendImuToggle(conn, match, endpoints, enable = false) }
        } catch (e: Throwable) {
            Log.w(TAG, "Glasses IMU reader error (${match.displayName}): ${e.message}")
            if (session.active.get() && currentSession === session) {
                _state.value = GlassesImuState.Error(match.displayName, e.message ?: appContext.getString(R.string.err_usb_read_failed))
            }
        } finally {
            session.active.set(false)
            if (currentSession === session) {
                clearSample()
            }
            claimedInterfaces.forEach { iface ->
                runCatching { conn.releaseInterface(iface) }
            }
            runCatching { conn.close() }
        }
    }

    private data class EndpointSet(
        val inEps: List<UsbEndpoint>,
        val outEps: List<UsbEndpoint>,
        val controlInterfaceId: Int,
    )

    private fun resolveAndClaimInterfaces(
        conn: UsbDeviceConnection,
        device: UsbDevice,
        match: GlassesModelMatch,
        claimed: MutableList<UsbInterface>,
    ): EndpointSet? {
        fun claim(iface: UsbInterface): Boolean {
            if (claimed.any { it.id == iface.id }) return true
            val ok = conn.claimInterface(iface, true)
            if (ok) claimed.add(iface)
            return ok
        }

        fun findEndpoint(iface: UsbInterface, direction: Int): UsbEndpoint? {
            for (i in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(i)
                if (ep.direction == direction &&
                    (ep.type == UsbConstants.USB_ENDPOINT_XFER_INT || ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK)
                ) {
                    return ep
                }
            }
            return null
        }

        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }

        when (match.family) {
            GlassesFamily.VITURE_GEN1 -> {
                // Claim ALL HID interfaces (Interface 0 & Interface 1) because MCU vs IMU ordering
                // varies between Viture One / Lite / Pro XR firmware revisions.
                val hidIfaces = interfaces.filter { it.interfaceClass == UsbConstants.USB_CLASS_HID }
                if (hidIfaces.isEmpty()) return null
                val inEps = mutableListOf<UsbEndpoint>()
                val outEps = mutableListOf<UsbEndpoint>()
                var firstClaimedId = 0
                for (iface in hidIfaces) {
                    if (claim(iface)) {
                        if (inEps.isEmpty()) firstClaimedId = iface.id
                        findEndpoint(iface, UsbConstants.USB_DIR_IN)?.let { inEps.add(it) }
                        findEndpoint(iface, UsbConstants.USB_DIR_OUT)?.let { outEps.add(it) }
                    }
                }
                if (inEps.isEmpty()) return null
                return EndpointSet(inEps, outEps, firstClaimedId)
            }
            GlassesFamily.VITURE_GEN2, GlassesFamily.RAYNEO -> {
                val hidIface = interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
                    ?: interfaces.firstOrNull()
                    ?: return null
                if (!claim(hidIface)) return null
                val inEp = findEndpoint(hidIface, UsbConstants.USB_DIR_IN) ?: return null
                val outEps = listOfNotNull(findEndpoint(hidIface, UsbConstants.USB_DIR_OUT))
                return EndpointSet(listOf(inEp), outEps, hidIface.id)
            }
            GlassesFamily.XREAL -> {
                val targetId = if (match.isXrealUltra) 2 else 3
                val imuIface = interfaces.firstOrNull { it.id == targetId }
                    ?: interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID && findEndpoint(it, UsbConstants.USB_DIR_IN) != null }
                    ?: return null
                if (!claim(imuIface)) return null
                val inEp = findEndpoint(imuIface, UsbConstants.USB_DIR_IN) ?: return null
                val outEps = listOfNotNull(findEndpoint(imuIface, UsbConstants.USB_DIR_OUT))
                return EndpointSet(listOf(inEp), outEps, imuIface.id)
            }
            GlassesFamily.ROKID -> {
                val targetAddr = if (match.productId == 0x162D) 0x83 else 0x82
                for (iface in interfaces) {
                    for (i in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(i)
                        if (ep.address == targetAddr) {
                            if (!claim(iface)) return null
                            return EndpointSet(listOf(ep), listOfNotNull(findEndpoint(iface, UsbConstants.USB_DIR_OUT)), iface.id)
                        }
                    }
                }
                val fallback = interfaces.firstOrNull { findEndpoint(it, UsbConstants.USB_DIR_IN) != null }
                    ?: return null
                if (!claim(fallback)) return null
                return EndpointSet(
                    listOfNotNull(findEndpoint(fallback, UsbConstants.USB_DIR_IN)),
                    listOfNotNull(findEndpoint(fallback, UsbConstants.USB_DIR_OUT)),
                    fallback.id,
                )
            }
        }
    }

    private fun sendImuToggle(
        conn: UsbDeviceConnection,
        match: GlassesModelMatch,
        endpoints: EndpointSet,
        enable: Boolean,
    ) {
        val cmd: ByteArray? = when (match.family) {
            GlassesFamily.VITURE_GEN1 -> GlassesImuProtocol.buildVitureGen1ImuEnableCommand(enable)
            GlassesFamily.VITURE_GEN2 -> GlassesImuProtocol.buildVitureGen2RawImuCommand(enable)
            GlassesFamily.XREAL -> GlassesImuProtocol.buildXrealImuEnableCommand(enable)
            GlassesFamily.RAYNEO -> GlassesImuProtocol.buildRayNeoImuEnableCommand(enable)
            GlassesFamily.ROKID -> null // Rokid streams automatically on interrupt IN
        }
        if (cmd == null) return

        val outEps = endpoints.outEps
        if (outEps.isNotEmpty()) {
            for (ep in outEps) {
                val payload = if (match.family == GlassesFamily.VITURE_GEN1 && ep.maxPacketSize == 64) {
                    ByteArray(64).also { cmd.copyInto(it) }
                } else {
                    cmd
                }
                val written = conn.bulkTransfer(ep, payload, payload.size, WRITE_TIMEOUT_MS)
                Log.i(TAG, "${match.displayName} OUT 0x${ep.address.toString(16)} enable=$enable -> $written/${payload.size} B")
            }
        } else {
            val wIndex = endpoints.controlInterfaceId
            val written = conn.controlTransfer(0x21, 0x09, 0x0200, wIndex, cmd, cmd.size, WRITE_TIMEOUT_MS)
            Log.i(TAG, "${match.displayName} control SET_REPORT iface=$wIndex enable=$enable -> $written/${cmd.size} B")
        }
    }

    @Suppress("DEPRECATION")
    private fun getUsbDeviceExtra(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    companion object {
        private const val TAG = "GlassesImu"
        private const val ACTION_USB_PERMISSION = "me.kelstar.deskpad.action.USB_IMU_PERMISSION"
        private const val READ_TIMEOUT_MS = 120
        private const val WRITE_TIMEOUT_MS = 500
        private const val SAMPLE_EXPIRY_NS = 120_000_000L
    }
}
