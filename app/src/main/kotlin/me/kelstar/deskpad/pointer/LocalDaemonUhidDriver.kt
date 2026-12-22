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
import java.util.concurrent.TimeUnit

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
        get() = "adb shell 'CLASSPATH=$(pm path ${BuildConfig.APPLICATION_ID} | cut -d: -f2) " +
            "app_process / me.kelstar.deskpad.daemon.UhidDaemonMain >/dev/null 2>&1 &'"

    val shellOnlyCommand: String
        get() = "CLASSPATH=$(pm path ${BuildConfig.APPLICATION_ID} | cut -d: -f2) " +
            "app_process / me.kelstar.deskpad.daemon.UhidDaemonMain >/dev/null 2>&1 &"
}

/**
 * Connects to DeskPad's own embedded UhidDaemonMain over loopback TCP 127.0.0.1:41937.
 * Uses a single-threaded FIFO executor so all high-frequency move/button/scroll frames arrive
 * strictly in order with minimal latency.
 */
class LocalDaemonUhidDriver(context: Context) : PointerDriver {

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
    private val moveAccumulator = SubpixelAccumulator()
    private val scrollAccumulator = SubpixelAccumulator()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var input: InputStream? = null

    @Volatile
    private var buttonMask: Int = 0

    val isActivelyConnected: Boolean
        get() = socket?.let { it.isConnected && !it.isClosed } == true &&
            _state.value is DriverState.Ready

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            if (isActivelyConnected) {
                return@withLock Result.success(Unit)
            }
            _state.value = DriverState.Connecting
            disconnectQuietly()
            moveAccumulator.reset()
            scrollAccumulator.reset()
            buttonMask = 0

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
                    _usbDebuggingEnabled.value = null
                    val msg = appContext.getString(R.string.err_uhid_unavailable)
                    _state.value = DriverState.Error(msg)
                    return@withLock Result.failure(IllegalStateException(msg))
                }
                s.soTimeout = 0
                socket = s
                output = out
                input = inp
                _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                updateReadyState(decoded.isBoundExternal)
                Result.success(Unit)
            } catch (e: Throwable) {
                runCatching { candidateSocket?.close() }
                _usbDebuggingEnabled.value = null
                val msg = appContext.getString(R.string.err_daemon_not_running)
                _state.value = DriverState.Error(msg)
                Result.failure(e)
            }
        }
    }

    suspend fun verifyConnection(): Boolean {
        if (!isActivelyConnected) return false
        val deferred = CompletableDeferred<Boolean>()
        txExecutor.execute {
            val s = socket
            val out = output
            val inp = input
            if (s == null || out == null || inp == null || s.isClosed) {
                deferred.complete(false)
                return@execute
            }
            try {
                s.soTimeout = 1_500
                out.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_PING))
                out.flush()
                val decoded = UhidProtocol.decodeAck(inp.read())
                s.soTimeout = 0
                if (decoded != null && decoded.isReady) {
                    _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                    updateReadyState(decoded.isBoundExternal)
                    deferred.complete(true)
                } else {
                    disconnectQuietly()
                    _boundToExternalDisplay.value = false
                    _usbDebuggingEnabled.value = null
                    _state.value = DriverState.Error(appContext.getString(R.string.err_daemon_not_running))
                    deferred.complete(false)
                }
            } catch (_: Throwable) {
                disconnectQuietly()
                _boundToExternalDisplay.value = false
                _usbDebuggingEnabled.value = null
                _state.value = DriverState.Error(appContext.getString(R.string.err_daemon_not_running))
                deferred.complete(false)
            }
        }
        return deferred.await()
    }

    fun rebindExternalDisplay() {
        txExecutor.execute {
            val s = socket ?: return@execute
            val out = output ?: return@execute
            val inp = input ?: return@execute
            try {
                s.soTimeout = 8_000
                out.write(UhidProtocol.encodeDaemonFrame(UhidProtocol.CMD_REBIND_EXTERNAL_DISPLAY))
                out.flush()
                val decoded = UhidProtocol.decodeAck(inp.read())
                s.soTimeout = 0
                if (decoded != null && decoded.isReady) {
                    _usbDebuggingEnabled.value = decoded.usbDebuggingEnabled
                    updateReadyState(decoded.isBoundExternal)
                } else {
                    disconnectQuietly()
                    _boundToExternalDisplay.value = false
                    _usbDebuggingEnabled.value = null
                    _state.value = DriverState.Disconnected
                }
            } catch (_: Throwable) {
                disconnectQuietly()
                _boundToExternalDisplay.value = false
                _usbDebuggingEnabled.value = null
                _state.value = DriverState.Disconnected
            }
        }
    }

    fun setSystemPointerScale(scale: Float) {
        val scaledInt = (scale.coerceIn(1.0f, 3.0f) * 100f).toInt()
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_SET_POINTER_SCALE, 0, scaledInt, 0, 0, 0)
        }
    }

    fun sendExternalKeyAction(keyCode: Int, followUpKeyCode: Int = 0) {
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_KEY_ACTION, 0, keyCode, followUpKeyCode, 0, 0)
        }
    }

    fun hideExternalKeyboard(settleDelayMs: Int = 0) {
        val clamped = settleDelayMs.coerceIn(0, 2_000)
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_HIDE_EXTERNAL_IME, 0, clamped, 0, 0, 0)
        }
    }

    fun setAutoLaunchOnExternalDisplay(enabled: Boolean) {
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_SET_AUTO_LAUNCH, 0, if (enabled) 1 else 0, 0, 0, 0)
        }
    }

    override fun disconnect() {
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_REPORT, 0, 0, 0, 0, 0)
            disconnectQuietly()
        }
        buttonMask = 0
        moveAccumulator.reset()
        scrollAccumulator.reset()
        _boundToExternalDisplay.value = false
        _usbDebuggingEnabled.value = null
        _state.value = DriverState.Disconnected
    }

    private fun updateReadyState(boundExternal: Boolean) {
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

    private fun disconnectQuietly() {
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        socket = null
        output = null
        input = null
    }

    override fun moveBy(dx: Float, dy: Float) {
        val (ix, iy) = moveAccumulator.accumulate(dx, dy)
        if (ix == 0 && iy == 0) return
        enqueueReport(buttonMask, ix, iy, 0, 0)
    }

    override fun setButton(button: MouseButton, pressed: Boolean) {
        val next = if (pressed) {
            buttonMask or button.hidMask
        } else {
            buttonMask and button.hidMask.inv()
        }
        if (next == buttonMask) return
        buttonMask = next
        enqueueReport(buttonMask, 0, 0, 0, 0)
    }

    override fun click(button: MouseButton) {
        val downMask = buttonMask or button.hidMask
        val upMask = buttonMask and button.hidMask.inv()
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_REPORT, downMask, 0, 0, 0, 0)
        }
        txExecutor.schedule(
            { writeFrameDirect(UhidProtocol.CMD_REPORT, upMask, 0, 0, 0, 0) },
            28L,
            TimeUnit.MILLISECONDS,
        )
    }

    override fun scroll(vertical: Float, horizontal: Float) {
        val (iv, ih) = scrollAccumulator.accumulate(vertical, horizontal)
        if (iv == 0 && ih == 0) return
        enqueueReport(buttonMask, 0, 0, iv, ih)
    }

    override fun recenter() {
        moveAccumulator.reset()
        scrollAccumulator.reset()
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_RECENTER, 0, 0, 0, 0, 0)
        }
    }

    private fun enqueueReport(buttons: Int, dx: Int, dy: Int, wheelV: Int, wheelH: Int) {
        txExecutor.execute {
            writeFrameDirect(UhidProtocol.CMD_REPORT, buttons, dx, dy, wheelV, wheelH)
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
        val out = output ?: return
        try {
            out.write(UhidProtocol.encodeDaemonFrame(cmd, buttons, dx, dy, wheelV, wheelH))
            out.flush()
        } catch (_: Throwable) {
            disconnectQuietly()
            _boundToExternalDisplay.value = false
            _usbDebuggingEnabled.value = null
            _state.value = DriverState.Disconnected
        }
    }
}
