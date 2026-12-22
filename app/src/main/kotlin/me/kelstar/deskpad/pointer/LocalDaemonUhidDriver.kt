package me.kelstar.deskpad.pointer

import android.content.Context
import me.kelstar.deskpad.BuildConfig
import me.kelstar.deskpad.R
import me.kelstar.deskpad.uhid.SubpixelAccumulator
import me.kelstar.deskpad.uhid.UhidProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Extension point for built-in Wireless Debugging ADB launcher
 * so DeskPad can start UhidDaemonMain locally without any 3rd-party app.
 */
interface WirelessAdbDaemonLauncher {
    val isSupported: Boolean
    suspend fun pair(host: String, port: Int, pairingCode: String): Result<Unit>
    suspend fun startDaemon(): Result<Unit>
}

object AdbDaemonCommands {
    val launchCommand: String
        get() = "adb shell 'CLASSPATH=$(pm path ${BuildConfig.APPLICATION_ID} | head -n 1 | cut -d: -f2) " +
            "app_process / me.kelstar.deskpad.daemon.UhidDaemonMain >/dev/null 2>&1 &'"

    val shellOnlyCommand: String
        get() = "CLASSPATH=$(pm path ${BuildConfig.APPLICATION_ID} | head -n 1 | cut -d: -f2) " +
            "app_process / me.kelstar.deskpad.daemon.UhidDaemonMain >/dev/null 2>&1 &"
}

/**
 * Connects to DeskPad's own embedded UhidDaemonMain over loopback TCP 127.0.0.1:41937.
 * Uses a single-threaded FIFO executor so all high-frequency move/button/scroll frames arrive
 * strictly in order with minimal latency.
 */
class LocalDaemonUhidDriver(context: Context) : PointerDriver {

    private class SocketSession(
        val socket: Socket,
        val output: OutputStream,
        val input: InputStream,
    )

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<DriverState>(DriverState.Disconnected)
    override val state: StateFlow<DriverState> = _state.asStateFlow()

    private val _boundToExternalDisplay = MutableStateFlow(false)
    val boundToExternalDisplay: StateFlow<Boolean> = _boundToExternalDisplay.asStateFlow()

    private val _usbDebuggingEnabled = MutableStateFlow<Boolean?>(null)
    val usbDebuggingEnabled: StateFlow<Boolean?> = _usbDebuggingEnabled.asStateFlow()

    // Dedicated single-threaded FIFO writer prevents out-of-order mouse packets under 120Hz+ input
    private val txExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "deskpad-uhid-tx").apply { isDaemon = true }
    }

    private val connectMutex = Mutex()
    // Guards only fast in-memory (activeSession, isShutDown, _state, _boundToExternalDisplay, _usbDebuggingEnabled)
    // transitions — never held across blocking socket I/O.
    private val stateLock = Any()
    private val activeSession = AtomicReference<SocketSession?>(null)

    @Volatile
    private var isShutDown: Boolean = false

    // Accessed exclusively on txExecutor to eliminate cross-thread races
    private val moveAccumulator = SubpixelAccumulator()
    private val scrollAccumulator = SubpixelAccumulator()
    private var heldButtonMask: Int = 0
    private var transientClickMask: Int = 0
    private val pendingClickReleases = mutableMapOf<Int, ScheduledFuture<*>>()

    val isActivelyConnected: Boolean
        get() = synchronized(stateLock) {
            !isShutDown &&
                activeSession.get()?.let { it.socket.isConnected && !it.socket.isClosed } == true &&
                _state.value is DriverState.Ready
        }

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            if (isActivelyConnected) {
                return@withLock Result.success(Unit)
            }
            val oldSession = synchronized(stateLock) {
                if (isShutDown) {
                    return@withLock Result.failure(IllegalStateException("Driver shut down"))
                }
                _state.value = DriverState.Connecting
                activeSession.getAndSet(null)
            }
            oldSession?.let { closeSessionSocket(it) }
            executeTx {
                resetInputStateOnTx()
            }

            var candidateSocket: Socket? = null
            try {
                val s = Socket()
                candidateSocket = s
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(UhidProtocol.DAEMON_TCP_HOST, UhidProtocol.DAEMON_TCP_PORT), 1_500)
                s.soTimeout = 8_000
                val out = s.getOutputStream()
                val inp = s.getInputStream()

                // Ask daemon to bind to external display (if connected) and return status
                out.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_REBIND_EXTERNAL_DISPLAY))
                out.flush()
                val decoded = UhidProtocol.decodeAck(inp.read())
                if (decoded == null || !decoded.isReady) {
                    runCatching { s.close() }
                    val msg = appContext.getString(R.string.err_uhid_unavailable)
                    synchronized(stateLock) {
                        if (!isShutDown) {
                            _usbDebuggingEnabled.value = null
                            _state.value = DriverState.Error(msg)
                        }
                    }
                    return@withLock Result.failure(IllegalStateException(msg))
                }
                s.soTimeout = 0
                val newSession = SocketSession(s, out, inp)
                var replaced: SocketSession? = null
                val installed = synchronized(stateLock) {
                    if (isShutDown) {
                        false
                    } else {
                        replaced = activeSession.getAndSet(newSession)
                        _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                        updateReadyStateLocked(decoded.isBoundExternal)
                        true
                    }
                }
                if (!installed) {
                    runCatching { s.close() }
                    return@withLock Result.failure(IllegalStateException("Driver shut down"))
                }
                if (replaced != null && replaced !== newSession) {
                    closeSessionSocket(replaced)
                }
                Result.success(Unit)
            } catch (e: Throwable) {
                runCatching { candidateSocket?.close() }
                val msg = appContext.getString(R.string.err_daemon_not_running)
                synchronized(stateLock) {
                    if (!isShutDown && activeSession.get() == null) {
                        _usbDebuggingEnabled.value = null
                        _state.value = DriverState.Error(msg)
                    }
                }
                Result.failure(e)
            }
        }
    }

    suspend fun verifyConnection(): Boolean {
        if (!isActivelyConnected) return false
        val deferred = CompletableDeferred<Boolean>()
        val submitted = executeTx {
            val session = activeSession.get()
            if (session == null || session.socket.isClosed) {
                deferred.complete(false)
                return@executeTx
            }
            try {
                session.socket.soTimeout = 1_500
                session.output.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_PING))
                session.output.flush()
                val decoded = UhidProtocol.decodeAck(session.input.read())
                session.socket.soTimeout = 0
                if (decoded != null && decoded.isReady) {
                    val stillActive = synchronized(stateLock) {
                        if (!isShutDown && activeSession.get() === session) {
                            _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                            updateReadyStateLocked(decoded.isBoundExternal)
                            true
                        } else {
                            false
                        }
                    }
                    deferred.complete(stillActive)
                } else {
                    failSession(session, DriverState.Error(appContext.getString(R.string.err_daemon_not_running)))
                    deferred.complete(false)
                }
            } catch (_: Throwable) {
                failSession(session, DriverState.Error(appContext.getString(R.string.err_daemon_not_running)))
                deferred.complete(false)
            }
        }
        if (!submitted) return false
        return deferred.await()
    }

    fun rebindExternalDisplay() {
        executeTx {
            val session = activeSession.get() ?: return@executeTx
            try {
                session.socket.soTimeout = 8_000
                session.output.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_REBIND_EXTERNAL_DISPLAY))
                session.output.flush()
                val decoded = UhidProtocol.decodeAck(session.input.read())
                session.socket.soTimeout = 0
                if (decoded != null && decoded.isReady) {
                    synchronized(stateLock) {
                        if (!isShutDown && activeSession.get() === session) {
                            _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                            updateReadyStateLocked(decoded.isBoundExternal)
                        }
                    }
                } else {
                    failSession(session, DriverState.Disconnected)
                }
            } catch (_: Throwable) {
                failSession(session, DriverState.Disconnected)
            }
        }
    }

    fun setSystemPointerScale(scale: Float) {
        val scaledInt = (scale.coerceIn(1.0f, 3.0f) * 100f).roundToInt()
        executeTx {
            writeFrameDirect(UhidProtocol.CMD_SET_POINTER_SCALE, 0, scaledInt, 0, 0, 0)
        }
    }

    fun sendExternalKeyAction(keyCode: Int, followUpKeyCode: Int = 0) {
        executeTx {
            writeFrameDirect(UhidProtocol.CMD_KEY_ACTION, 0, keyCode, followUpKeyCode, 0, 0)
        }
    }

    fun hideExternalKeyboard(settleDelayMs: Int = 0) {
        val clamped = settleDelayMs.coerceIn(0, 2_000)
        executeTx {
            writeFrameDirect(UhidProtocol.CMD_HIDE_EXTERNAL_IME, 0, clamped, 0, 0, 0)
        }
    }

    fun setAutoLaunchOnExternalDisplay(enabled: Boolean) {
        executeTx {
            writeFrameDirect(UhidProtocol.CMD_SET_AUTO_LAUNCH, 0, if (enabled) 1 else 0, 0, 0, 0)
        }
    }

    override fun disconnect() {
        val target = synchronized(stateLock) {
            val detached = activeSession.getAndSet(null)
            _boundToExternalDisplay.value = false
            _usbDebuggingEnabled.value = null
            _state.value = DriverState.Disconnected
            detached
        }
        teardownDetachedSession(target)
    }

    fun shutdown() {
        val target = synchronized(stateLock) {
            isShutDown = true
            val detached = activeSession.getAndSet(null)
            _boundToExternalDisplay.value = false
            _usbDebuggingEnabled.value = null
            _state.value = DriverState.Disconnected
            detached
        }
        teardownDetachedSession(target)
        txExecutor.shutdown()
    }

    private fun teardownDetachedSession(target: SocketSession?) {
        val submitted = executeTx {
            resetInputStateOnTx()
            if (target != null) {
                runCatching {
                    target.output.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_REPORT, 0, 0, 0, 0, 0))
                    target.output.flush()
                }
                closeSessionSocket(target)
            }
        }
        if (!submitted && target != null) {
            closeSessionSocket(target)
        }
    }

    private fun updateReadyStateLocked(boundExternal: Boolean) {
        _boundToExternalDisplay.value = boundExternal
        _state.value = DriverState.Ready(
            detail = if (boundExternal) {
                appContext.getString(R.string.driver_detail_bound)
            } else {
                appContext.getString(R.string.driver_detail_ready)
            },
            nativeSystemCursor = true,
        )
    }

    private fun closeSessionSocket(session: SocketSession) {
        runCatching { session.socket.close() }
    }

    private fun failSession(session: SocketSession, nextState: DriverState) {
        closeSessionSocket(session)
        // Only clear global driver state if this session is still the active one
        synchronized(stateLock) {
            if (activeSession.compareAndSet(session, null)) {
                _boundToExternalDisplay.value = false
                _usbDebuggingEnabled.value = null
                _state.value = if (isShutDown) DriverState.Disconnected else nextState
            }
        }
    }

    private fun resetInputStateOnTx() {
        pendingClickReleases.values.forEach { it.cancel(false) }
        pendingClickReleases.clear()
        heldButtonMask = 0
        transientClickMask = 0
        moveAccumulator.reset()
        scrollAccumulator.reset()
    }

    private fun currentEffectiveMask(): Int = heldButtonMask or transientClickMask

    override fun moveBy(dx: Float, dy: Float) {
        executeTx {
            val (ix, iy) = moveAccumulator.accumulate(dx, dy)
            if (ix == 0 && iy == 0) return@executeTx
            writeFrameDirect(UhidProtocol.CMD_REPORT, currentEffectiveMask(), ix, iy, 0, 0)
        }
    }

    override fun setButton(button: MouseButton, pressed: Boolean) {
        executeTx {
            val bit = button.hidMask
            val prevEffective = currentEffectiveMask()
            // Explicit hold/release overrides any in-flight timed click release for the same button
            pendingClickReleases.remove(bit)?.cancel(false)
            transientClickMask = transientClickMask and bit.inv()
            heldButtonMask = if (pressed) {
                heldButtonMask or bit
            } else {
                heldButtonMask and bit.inv()
            }
            val nextEffective = currentEffectiveMask()
            if (nextEffective == prevEffective) return@executeTx
            writeFrameDirect(UhidProtocol.CMD_REPORT, nextEffective, 0, 0, 0, 0)
        }
    }

    override fun click(button: MouseButton) {
        executeTx {
            val bit = button.hidMask
            pendingClickReleases.remove(bit)?.cancel(false)
            transientClickMask = transientClickMask or bit
            writeFrameDirect(UhidProtocol.CMD_REPORT, currentEffectiveMask(), 0, 0, 0, 0)
            val future = scheduleTx(28L) {
                pendingClickReleases.remove(bit)
                transientClickMask = transientClickMask and bit.inv()
                // If heldButtonMask has the button pressed (e.g. fast double-tap drag),
                // currentEffectiveMask() keeps it down so active drags are never dropped!
                writeFrameDirect(UhidProtocol.CMD_REPORT, currentEffectiveMask(), 0, 0, 0, 0)
            }
            if (future != null) {
                pendingClickReleases[bit] = future
            }
        }
    }

    override fun scroll(vertical: Float, horizontal: Float) {
        executeTx {
            val (iv, ih) = scrollAccumulator.accumulate(vertical, horizontal)
            if (iv == 0 && ih == 0) return@executeTx
            writeFrameDirect(UhidProtocol.CMD_REPORT, currentEffectiveMask(), 0, 0, iv, ih)
        }
    }

    override fun recenter() {
        executeTx {
            moveAccumulator.reset()
            scrollAccumulator.reset()
            writeFrameDirect(UhidProtocol.CMD_RECENTER, 0, 0, 0, 0, 0)
        }
    }

    private fun executeTx(task: () -> Unit): Boolean {
        if (txExecutor.isShutdown) return false
        return try {
            txExecutor.execute(task)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun scheduleTx(delayMs: Long, task: () -> Unit): ScheduledFuture<*>? {
        if (txExecutor.isShutdown) return null
        return try {
            txExecutor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeFrameDirect(
        cmd: Byte,
        buttons: Int,
        dx: Int,
        dy: Int,
        wheelV: Int,
        wheelH: Int,
    ) {
        val session = activeSession.get() ?: return
        try {
            session.output.write(UhidProtocol.encodeDaemonFrame(cmd, buttons, dx, dy, wheelV, wheelH))
            session.output.flush()
        } catch (_: Throwable) {
            failSession(session, DriverState.Disconnected)
        }
    }
}
