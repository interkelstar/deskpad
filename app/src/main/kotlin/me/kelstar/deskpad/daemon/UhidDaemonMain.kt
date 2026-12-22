package me.kelstar.deskpad.daemon

import me.kelstar.deskpad.uhid.DisplayBindingHelper
import me.kelstar.deskpad.uhid.UhidProtocol
import me.kelstar.deskpad.uhid.UhidVirtualMouse
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Standalone shell-privileged UHID mouse daemon embedded inside the DeskPad APK.
 *
 * Key invariant (prevents cursor size & viewport corruption regardless of plug-in order):
 * - /dev/uhid is ONLY kept open while an external display is actively attached and bound.
 * - Whenever the external display disconnects (detected immediately via client rebind OR within
 *   1 second via the background watchdog even when DeskPad UI is closed), the daemon closes
 *   /dev/uhid, removes the input port association, and restores default display topology &
 *   pointer_scale.
 * - As a result, plugging in glasses before opening DeskPad and opening DeskPad before plugging
 *   in glasses both transition from the exact same clean zero-state.
 */
object UhidDaemonMain {

    private val mouseLock = Any()

    @Volatile
    private var uhidAccessible: Boolean = false

    @Volatile
    private var isBoundToExternalDisplay: Boolean = false

    @Volatile
    private var boundExternalDisplayId: Int? = null

    @Volatile
    private var boundExternalWidth: Int = 1920

    @Volatile
    private var boundExternalHeight: Int = 1080

    @Volatile
    private var boundExternalDensityDpi: Int = 200

    @Volatile
    private var currentPointerScale: Float = 1.5f

    @Volatile
    private var autoLaunchOnExternalDisplay: Boolean = true

    @Volatile
    private var lastObservedExternalDisplayId: Int? = null

    @Volatile
    private var daemonRunning: Boolean = true

    private val activeClientSocket = AtomicReference<Socket?>(null)
    private val scaleTaskLock = Any()
    private var pendingScaleTask: ScheduledFuture<*>? = null

    private val clientSeq = AtomicInteger(0)
    private val lastWakePingMs = AtomicLong(0L)
    private val bgExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "deskpad-daemon-bg").apply { isDaemon = true }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val port = UhidProtocol.DAEMON_TCP_PORT
        println("[DeskPadDaemon] Starting UHID virtual mouse daemon on ${UhidProtocol.DAEMON_TCP_HOST}:$port")

        val uhidFile = File("/dev/uhid")
        uhidAccessible = uhidFile.exists() && uhidFile.canRead() && uhidFile.canWrite()
        if (!uhidAccessible) {
            System.err.println("[DeskPadDaemon] ERROR: /dev/uhid is not readable/writable. Run under shell (adb) or root.")
            return
        }

        // Bind loopback port FIRST as a cross-process mutex so a duplicate launch can never
        // clobber an active daemon's /dev/uhid handle, display association, or saved settings.
        val serverSocket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(UhidProtocol.DAEMON_TCP_HOST), port), 4)
            }
        } catch (e: Throwable) {
            System.err.println("[DeskPadDaemon] ERROR: Port $port already bound or failed: ${e.message}")
            return
        }

        val mouse = UhidVirtualMouse("DeskPad Virtual Mouse")

        val cleanedUp = AtomicBoolean(false)
        fun cleanupDaemonResources() {
            if (!cleanedUp.compareAndSet(false, true)) return
            daemonRunning = false
            try {
                activeClientSocket.getAndSet(null)?.close()
            } catch (_: Throwable) {
            }
            synchronized(mouseLock) {
                cancelPendingScaleRefresh()
                mouse.close()
                DisplayBindingHelper.unbindVirtualMouse()
                isBoundToExternalDisplay = false
                boundExternalDisplayId = null
            }
            bgExecutor.shutdownNow()
            // Release port 41937 LAST — after unbindVirtualMouse() and saved-settings restoration
            // finish — so a restarting daemon cannot overlap teardown.
            try {
                serverSocket.close()
            } catch (_: Throwable) {
            }
        }

        // Ensure SIGTERM (e.g. kill $p on restart or adbd stop) cleanly closes /dev/uhid and restores settings
        val shutdownHook = Thread({
            cleanupDaemonResources()
        }, "deskpad-daemon-shutdown")
        runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }

        // Start from a clean zero-state (recovering any crash-persisted settings if present)
        // before deciding whether to bind right away.
        DisplayBindingHelper.unbindVirtualMouse()
        refreshExternalDisplayBinding(mouse, isInitialStartup = true)
        lastObservedExternalDisplayId = boundExternalDisplayId

        // Watchdog:
        // 1. On external display unplug -> immediately close /dev/uhid & restore clean settings.
        // 2. On fresh external display plug-in -> auto-launch DeskPad on phone Display 0 if enabled.
        bgExecutor.scheduleWithFixedDelay({
            try {
                val external = DisplayBindingHelper.findExternalDisplay()
                val prevObserved = lastObservedExternalDisplayId
                if (external == null) {
                    lastObservedExternalDisplayId = null
                    if (isBoundToExternalDisplay) {
                        synchronized(mouseLock) {
                            if (isBoundToExternalDisplay && DisplayBindingHelper.findExternalDisplay() == null) {
                                cancelPendingScaleRefresh()
                                mouse.close()
                                DisplayBindingHelper.unbindVirtualMouse()
                                isBoundToExternalDisplay = false
                                boundExternalDisplayId = null
                                println("[DeskPadDaemon] Watchdog: external display unplugged -> closed /dev/uhid & restored clean state")
                                System.out.flush()
                            }
                        }
                    }
                } else {
                    lastObservedExternalDisplayId = external.displayId
                    if (prevObserved == null && autoLaunchOnExternalDisplay) {
                        println("[DeskPadDaemon] Watchdog: external display ${external.displayId} connected -> auto-launching DeskPad")
                        System.out.flush()
                        DisplayBindingHelper.launchDeskPadOnPhoneDisplay()
                    }
                }
            } catch (_: Throwable) {
            }
        }, 1_000L, 1_000L, TimeUnit.MILLISECONDS)

        println("[DeskPadDaemon] Ready (boundExternal=$isBoundToExternalDisplay, displayId=$boundExternalDisplayId, mouseOpen=${mouse.isOpen}). Waiting for DeskPad connections...")
        System.out.flush()
        try {
            while (daemonRunning) {
                val client: Socket = serverSocket.accept()
                client.tcpNoDelay = true
                // Immediately close any stale previous client socket so reconnects never block
                // waiting in the TCP accept backlog (e.g. after app resume or auto-launch).
                val previous = activeClientSocket.getAndSet(client)
                if (previous != null && previous !== client) {
                    try {
                        previous.close()
                    } catch (_: Throwable) {
                    }
                }
                println("[DeskPadDaemon] Client connected from ${client.remoteSocketAddress}")
                System.out.flush()
                val worker = Thread({
                    val keepRunning = handleClient(client, mouse)
                    if (!keepRunning) {
                        cleanupDaemonResources()
                    }
                }, "deskpad-client-${clientSeq.incrementAndGet()}")
                worker.isDaemon = true
                worker.start()
            }
        } catch (e: Throwable) {
            if (daemonRunning) {
                System.err.println("[DeskPadDaemon] Stopped: ${e.message}")
            }
        } finally {
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
            cleanupDaemonResources()
            println("[DeskPadDaemon] Shutdown complete.")
        }
    }

    private fun refreshExternalDisplayBinding(
        mouse: UhidVirtualMouse,
        isInitialStartup: Boolean = false,
    ): Boolean = synchronized(mouseLock) {
        val prevDisplayId = boundExternalDisplayId
        val target = DisplayBindingHelper.findExternalDisplay()
        if (target == null) {
            if (mouse.isOpen || isBoundToExternalDisplay) {
                mouse.close()
                DisplayBindingHelper.unbindVirtualMouse()
            }
            isBoundToExternalDisplay = false
            boundExternalDisplayId = null
            println("[DeskPadDaemon] Display binding: No external display connected (/dev/uhid closed, clean state)")
            System.out.flush()
            return false
        }

        val displayChanged = target.displayId != prevDisplayId || !mouse.isOpen
        if (!displayChanged && isBoundToExternalDisplay) {
            boundExternalWidth = target.width
            boundExternalHeight = target.height
            boundExternalDensityDpi = target.densityDpi
            println("[DeskPadDaemon] Display binding: Already bound to displayId=${target.displayId} (${target.width}x${target.height}@${target.densityDpi}dpi)")
            System.out.flush()
            return true
        }

        // Always close /dev/uhid BEFORE changing port association or topology
        if (mouse.isOpen) {
            mouse.close()
        }

        // If external display was just hot-plugged while DeskPad was open, wait for Android's
        // DisplayTopologyCoordinator & Desktop Mode to finish configuring its logical density (e.g. 200dpi)
        if (!isInitialStartup && prevDisplayId == null) {
            try {
                Thread.sleep(550L)
            } catch (_: InterruptedException) {
            }
        }

        val result = DisplayBindingHelper.bindVirtualMouseToExternalDisplay(force = true)
        if (!result.bound) {
            isBoundToExternalDisplay = false
            boundExternalDisplayId = null
            println("[DeskPadDaemon] Display binding failed: ${result.detail}")
            System.out.flush()
            return false
        }

        isBoundToExternalDisplay = true
        boundExternalDisplayId = result.displayId
        boundExternalWidth = result.width
        boundExternalHeight = result.height
        boundExternalDensityDpi = result.densityDpi
        lastWakePingMs.set(System.currentTimeMillis())

        // Apply pointer_scale BEFORE opening /dev/uhid on the bound external display
        DisplayBindingHelper.forceRefreshPointerScale(currentPointerScale)
        try {
            Thread.sleep(150L)
        } catch (_: InterruptedException) {
        }

        val opened = mouse.open()
        uhidAccessible = opened
        if (!opened) {
            System.err.println("[DeskPadDaemon] ERROR: Failed to open /dev/uhid for displayId=${result.displayId}")
            DisplayBindingHelper.unbindVirtualMouse()
            isBoundToExternalDisplay = false
            boundExternalDisplayId = null
            return false
        }

        schedulePostOpenScaleRefresh(mouse, targetDisplayId = result.displayId)
        println("[DeskPadDaemon] Display binding: ${result.detail}, opened /dev/uhid at scale=$currentPointerScale")
        System.out.flush()
        return true
    }

    private fun cancelPendingScaleRefresh() {
        synchronized(scaleTaskLock) {
            pendingScaleTask?.cancel(false)
            pendingScaleTask = null
        }
    }

    private fun scheduleDebouncedScaleRefresh(mouse: UhidVirtualMouse) {
        synchronized(scaleTaskLock) {
            pendingScaleTask?.cancel(false)
            pendingScaleTask = bgExecutor.schedule({
                synchronized(mouseLock) {
                    if (isBoundToExternalDisplay && mouse.isOpen) {
                        DisplayBindingHelper.forceRefreshPointerScale(currentPointerScale)
                    }
                }
            }, SCALE_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun schedulePostOpenScaleRefresh(mouse: UhidVirtualMouse, targetDisplayId: Int?) {
        if (targetDisplayId == null) return
        bgExecutor.schedule({
            synchronized(mouseLock) {
                if (isBoundToExternalDisplay && boundExternalDisplayId == targetDisplayId && mouse.isOpen) {
                    DisplayBindingHelper.forceRefreshPointerScale(currentPointerScale)
                }
            }
        }, 500L, TimeUnit.MILLISECONDS)

        bgExecutor.schedule({
            if (isBoundToExternalDisplay && boundExternalDisplayId == targetDisplayId) {
                val spriteInfo = DisplayBindingHelper.readCursorSpriteDebugLine()
                println("[DeskPadDaemon] Post-bind cursor check (displayId=$targetDisplayId, scale=$currentPointerScale): ${spriteInfo ?: "sprite not visible yet"}")
                System.out.flush()
            }
        }, 900L, TimeUnit.MILLISECONDS)
    }

    private fun recenterCursor(mouse: UhidVirtualMouse) {
        if (!mouse.isOpen || !isBoundToExternalDisplay) return
        // Reopening /dev/uhid while the external display and pointer_scale are already settled
        // makes Android's PointerChoreographer place the cursor at the exact mathematical center
        // (width/2, height/2) regardless of display resolution, DPI, or pointer acceleration curve.
        mouse.close()
        try {
            Thread.sleep(60L)
        } catch (_: InterruptedException) {
        }
        val reopened = mouse.open()
        uhidAccessible = reopened
        if (!reopened) {
            System.err.println("[DeskPadDaemon] ERROR: Failed to reopen /dev/uhid during recenter; clearing binding")
            cancelPendingScaleRefresh()
            DisplayBindingHelper.unbindVirtualMouse()
            isBoundToExternalDisplay = false
            boundExternalDisplayId = null
        }
    }

    private fun maybeKeepExternalDisplayAwake() {
        val displayId = boundExternalDisplayId ?: return
        val now = System.currentTimeMillis()
        val prev = lastWakePingMs.get()
        if (now - prev >= WAKE_KEEPALIVE_INTERVAL_MS && lastWakePingMs.compareAndSet(prev, now)) {
            bgExecutor.execute {
                DisplayBindingHelper.wakeExternalDisplay(displayId)
            }
        }
    }

    private fun currentAck(mouse: UhidVirtualMouse): Int {
        val status = when {
            !uhidAccessible -> UhidProtocol.ACK_NOT_READY
            isBoundToExternalDisplay && mouse.isOpen -> UhidProtocol.ACK_READY_BOUND_EXTERNAL
            else -> UhidProtocol.ACK_READY_UNBOUND
        }
        val usbEnabled = DisplayBindingHelper.readUsbDebuggingEnabled()
        return UhidProtocol.encodeAck(status, usbEnabled)
    }

    private fun handleClient(client: Socket, mouse: UhidVirtualMouse): Boolean {
        val frameBuf = ByteArray(UhidProtocol.DAEMON_FRAME_SIZE)
        return try {
            client.use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                while (true) {
                    input.readFully(frameBuf)
                    val frame = UhidProtocol.decodeDaemonFrame(frameBuf)
                    when (frame.cmd) {
                        UhidProtocol.CMD_REPORT -> {
                            if (mouse.isOpen) {
                                maybeKeepExternalDisplayAwake()
                                mouse.sendReport(
                                    buttons = frame.buttons,
                                    dx = frame.dx,
                                    dy = frame.dy,
                                    wheelV = frame.wheelV,
                                    wheelH = frame.wheelH,
                                )
                            }
                        }
                        UhidProtocol.CMD_PING -> {
                            output.write(currentAck(mouse))
                            output.flush()
                        }
                        UhidProtocol.CMD_REBIND_EXTERNAL_DISPLAY -> {
                            refreshExternalDisplayBinding(mouse)
                            output.write(currentAck(mouse))
                            output.flush()
                        }
                        UhidProtocol.CMD_UNBIND_DISPLAY -> {
                            synchronized(mouseLock) {
                                cancelPendingScaleRefresh()
                                mouse.close()
                                DisplayBindingHelper.unbindVirtualMouse()
                                isBoundToExternalDisplay = false
                                boundExternalDisplayId = null
                            }
                            println("[DeskPadDaemon] Cleared display binding & closed /dev/uhid")
                            System.out.flush()
                            output.write(currentAck(mouse))
                            output.flush()
                        }
                        UhidProtocol.CMD_SET_POINTER_SCALE -> {
                            val scale = (frame.dx.coerceIn(100, 300)) / 100f
                            val changed = kotlin.math.abs(scale - currentPointerScale) >= 0.01f
                            currentPointerScale = scale
                            if (isBoundToExternalDisplay && changed) {
                                scheduleDebouncedScaleRefresh(mouse)
                            }
                            println("[DeskPadDaemon] Set system pointer_scale=$scale (scheduled=${isBoundToExternalDisplay && changed})")
                            System.out.flush()
                        }
                        UhidProtocol.CMD_KEY_ACTION -> {
                            val displayId = boundExternalDisplayId
                            val keyCode = frame.dx
                            val followUp = frame.dy
                            if (displayId != null && keyCode > 0) {
                                // Send a zero-delta mouse report first so Touchpad mode wakes/activates
                                // the external display input focus identically to Air Mouse mode.
                                if (mouse.isOpen) {
                                    mouse.sendReport(0, 0, 0, 0, 0)
                                }
                                bgExecutor.execute {
                                    DisplayBindingHelper.sendExternalKeyEvent(displayId, keyCode, followUp)
                                }
                            }
                        }
                        UhidProtocol.CMD_HIDE_EXTERNAL_IME -> {
                            val displayId = boundExternalDisplayId
                            val settleDelayMs = frame.dx.coerceIn(0, 2_000)
                            if (displayId != null) {
                                bgExecutor.execute {
                                    if (settleDelayMs > 0) {
                                        try {
                                            Thread.sleep(settleDelayMs.toLong())
                                        } catch (_: InterruptedException) {
                                            return@execute
                                        }
                                    }
                                    val dismissed = DisplayBindingHelper.hideExternalKeyboardIfShown(displayId)
                                    println("[DeskPadDaemon] Hide external IME (displayId=$displayId, delay=${settleDelayMs}ms): dismissed=$dismissed")
                                    System.out.flush()
                                }
                            }
                        }
                        UhidProtocol.CMD_RECENTER -> {
                            maybeKeepExternalDisplayAwake()
                            synchronized(mouseLock) {
                                recenterCursor(mouse)
                            }
                        }
                        UhidProtocol.CMD_SET_AUTO_LAUNCH -> {
                            autoLaunchOnExternalDisplay = frame.dx != 0
                            println("[DeskPadDaemon] Auto-launch on external display set to $autoLaunchOnExternalDisplay")
                            System.out.flush()
                        }
                        UhidProtocol.CMD_SHUTDOWN -> {
                            if (mouse.isOpen) {
                                mouse.sendReport(0, 0, 0, 0, 0)
                            }
                            return false
                        }
                    }
                }
            }
            true
        } catch (_: EOFException) {
            if (activeClientSocket.get() === client && mouse.isOpen) {
                mouse.sendReport(0, 0, 0, 0, 0)
            }
            true
        } catch (e: Throwable) {
            val replaced = activeClientSocket.get() !== client
            if (!replaced) {
                System.err.println("[DeskPadDaemon] Client error: ${e.javaClass.simpleName}: ${e.message}")
                System.err.flush()
                if (mouse.isOpen) {
                    mouse.sendReport(0, 0, 0, 0, 0)
                }
            }
            true
        } finally {
            activeClientSocket.compareAndSet(client, null)
        }
    }

    private const val WAKE_KEEPALIVE_INTERVAL_MS = 20_000L
    private const val SCALE_DEBOUNCE_MS = 120L
}
