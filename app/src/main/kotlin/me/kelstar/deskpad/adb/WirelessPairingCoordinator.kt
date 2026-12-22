package me.kelstar.deskpad.adb

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import me.kelstar.deskpad.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

sealed interface WirelessPairingState {
    data object Idle : WirelessPairingState
    data object SearchingPairingService : WirelessPairingState
    data class PairingServiceFound(val host: String, val port: Int) : WirelessPairingState
    data object PairingInProgress : WirelessPairingState
    data object WaitingForWirelessDebugging : WirelessPairingState
    data object LaunchingDaemon : WirelessPairingState
    data class Success(val message: String) : WirelessPairingState
    data class Error(val message: String) : WirelessPairingState
}

/**
 * Discovers Android's local Wireless Debugging pairing/connect services via NsdManager
 * with strict local-device verification (LAN-safe, IPv6-safe, FIFO-queued resolves) and
 * shows a Direct Reply notification so the user can enter the 6-digit pairing code directly
 * while viewing Android's Developer Options without leaving the pairing dialog.
 */
object WirelessPairingCoordinator {
    const val CHANNEL_ID = "deskpad_wireless_pairing"
    const val NOTIFICATION_ID = 7104
    const val ACTION_SUBMIT_CODE = "me.kelstar.deskpad.action.SUBMIT_PAIRING_CODE"
    const val KEY_PAIRING_CODE = "pairing_code"
    const val EXTRA_HOST = "host"
    const val EXTRA_PORT = "port"

    private const val TAG = "WirelessPairing"
    private const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
    private const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
    private const val DISCOVERY_TIMEOUT_MS = 180_000L

    /**
     * Wraps an NsdManager.DiscoveryListener so stopping before onDiscoveryStarted() never
     * leaks the listener (it auto-stops inside onDiscoveryStarted() if already cancelled).
     */
    private class ManagedDiscovery(
        private val nsd: NsdManager,
        val listener: NsdManager.DiscoveryListener,
    ) {
        private val started = AtomicBoolean(false)
        private val stopRequested = AtomicBoolean(false)
        private val stopped = AtomicBoolean(false)

        fun markStarted() {
            started.set(true)
            if (stopRequested.get()) {
                stopNow()
            }
        }

        fun requestStop() {
            stopRequested.set(true)
            if (started.get()) {
                stopNow()
            }
        }

        private fun stopNow() {
            if (stopped.compareAndSet(false, true)) {
                runCatching { nsd.stopServiceDiscovery(listener) }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opLock = Any()
    private val operationGen = AtomicLong(0L)
    private val discoveryGen = AtomicLong(0L)

    private val _state = MutableStateFlow<WirelessPairingState>(WirelessPairingState.Idle)
    val state: StateFlow<WirelessPairingState> = _state.asStateFlow()

    private var activeDiscovery: ManagedDiscovery? = null
    private var discoveryTimeoutJob: Job? = null
    private var activeOperationJob: Job? = null

    @Volatile
    private var onDaemonStartedCallback: (() -> Unit)? = null

    fun setOnDaemonStartedCallback(callback: (() -> Unit)?) {
        onDaemonStartedCallback = callback
    }

    /**
     * One-shot, LAN-safe, IPv6-safe local discovery for `_adb-tls-connect._tcp.` with FIFO-queued
     * resolution and leak-free early cancellation. Returns (connectHost, port) for THIS device or null on timeout.
     */
    internal suspend fun discoverLocalAdbConnectEndpoint(
        context: Context,
        timeoutMs: Long,
    ): Pair<String, Int>? {
        val appCtx = context.applicationContext
        val nsd = appCtx.getSystemService(NsdManager::class.java) ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                val queueLock = Any()
                val pendingQueue = ArrayDeque<NsdServiceInfo>()
                var resolvingInFlight = false
                var managedRef: ManagedDiscovery? = null

                fun finish(result: Pair<String, Int>?) {
                    if (done.compareAndSet(false, true)) {
                        managedRef?.requestStop()
                        if (cont.isActive) {
                            cont.resume(result)
                        }
                    }
                }

                fun drainNext() {
                    if (done.get()) return
                    val next = synchronized(queueLock) {
                        if (resolvingInFlight || pendingQueue.isEmpty()) return
                        resolvingInFlight = true
                        pendingQueue.removeFirst()
                    }
                    @Suppress("DEPRECATION")
                    nsd.resolveService(next, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            Log.d(TAG, "One-shot connect resolve failed ($errorCode) for ${serviceInfo.serviceName}")
                            synchronized(queueLock) { resolvingInFlight = false }
                            drainNext()
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            synchronized(queueLock) { resolvingInFlight = false }
                            if (done.get()) return
                            @Suppress("DEPRECATION")
                            val host = serviceInfo.host?.hostAddress
                            val port = serviceInfo.port
                            val localIps = collectLocalIpAddresses()
                            if (isLocalDeviceAddress(host, localIps) && isLocalPortBound(port)) {
                                val resolvedHost = resolvePairingConnectHost(host)
                                Log.i(TAG, "Resolved local ADB connect endpoint: $resolvedHost:$port (raw=$host)")
                                finish(resolvedHost to port)
                            } else {
                                Log.d(TAG, "Ignoring non-local or unbound connect service: $host:$port")
                                drainNext()
                            }
                        }
                    })
                }

                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {
                        managedRef?.markStarted()
                    }

                    override fun onServiceFound(service: NsdServiceInfo) {
                        if (done.get()) return
                        synchronized(queueLock) { pendingQueue.addLast(service) }
                        drainNext()
                    }

                    override fun onServiceLost(service: NsdServiceInfo) = Unit
                    override fun onDiscoveryStopped(serviceType: String) = Unit

                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        Log.w(TAG, "One-shot connect discovery failed: $errorCode")
                        finish(null)
                    }

                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                }

                val managed = ManagedDiscovery(nsd, listener)
                managedRef = managed
                cont.invokeOnCancellation {
                    done.set(true)
                    managed.requestStop()
                }
                try {
                    nsd.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener)
                } catch (e: Throwable) {
                    Log.w(TAG, "One-shot connect discoverServices threw: ${e.message}")
                    finish(null)
                }
            }
        }
    }

    fun startNotificationPairingFlow(context: Context) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        val nsd = appCtx.getSystemService(NsdManager::class.java) ?: run {
            synchronized(opLock) {
                beginNewOperationLocked()
                _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_nsd_unavailable))
            }
            return
        }

        val queueLock = Any()
        val pendingQueue = ArrayDeque<NsdServiceInfo>()
        var resolvingInFlight = false

        var opGen = 0L
        var discGen = 0L
        var managed: ManagedDiscovery? = null

        fun drainNext() {
            if (discoveryGen.get() != discGen || operationGen.get() != opGen) return
            val next = synchronized(queueLock) {
                if (resolvingInFlight || pendingQueue.isEmpty()) return
                resolvingInFlight = true
                pendingQueue.removeFirst()
            }
            @Suppress("DEPRECATION")
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "Resolve failed ($errorCode) for ${serviceInfo.serviceName}")
                    synchronized(queueLock) { resolvingInFlight = false }
                    drainNext()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    synchronized(queueLock) { resolvingInFlight = false }
                    @Suppress("DEPRECATION")
                    val host = serviceInfo.host?.hostAddress
                    val port = serviceInfo.port
                    val localIps = collectLocalIpAddresses()
                    if (isLocalDeviceAddress(host, localIps) && isLocalPortBound(port)) {
                        val resolvedHost = resolvePairingConnectHost(host)
                        val updated = synchronized(opLock) {
                            if (discoveryGen.get() != discGen || operationGen.get() != opGen) {
                                false
                            } else {
                                _state.value = WirelessPairingState.PairingServiceFound(resolvedHost, port)
                                true
                            }
                        }
                        if (updated) {
                            Log.i(TAG, "Resolved local pairing service: $resolvedHost:$port (raw=$host)")
                            showCodeInputNotification(appCtx, resolvedHost, port)
                        }
                    } else {
                        Log.d(TAG, "Ignoring non-local or stale pairing service: $host:$port")
                    }
                    drainNext()
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.i(TAG, "mDNS discovery started for $regType")
                managed?.markStarted()
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (discoveryGen.get() != discGen || operationGen.get() != opGen) return
                Log.i(TAG, "Found pairing service: ${service.serviceName}")
                synchronized(queueLock) { pendingQueue.addLast(service) }
                drainNext()
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                val shouldUpdate = synchronized(opLock) {
                    if (discoveryGen.get() != discGen || operationGen.get() != opGen) {
                        false
                    } else {
                        stopDiscoveryLocked()
                        _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_start_failed, errorCode))
                        true
                    }
                }
                if (shouldUpdate) {
                    Log.e(TAG, "Start discovery failed: $errorCode")
                    cancelOngoingNotification(appCtx)
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        val createdManaged = ManagedDiscovery(nsd, listener)
        managed = createdManaged

        val startedOk = synchronized(opLock) {
            opGen = beginNewOperationLocked()
            discGen = discoveryGen.incrementAndGet()
            _state.value = WirelessPairingState.SearchingPairingService
            activeDiscovery = createdManaged
            try {
                nsd.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, listener)
                val capturedOpGen = opGen
                discoveryTimeoutJob = scope.launch {
                    delay(DISCOVERY_TIMEOUT_MS)
                    val timedOut = synchronized(opLock) {
                        if (operationGen.get() == capturedOpGen &&
                            (_state.value is WirelessPairingState.SearchingPairingService ||
                                _state.value is WirelessPairingState.PairingServiceFound)
                        ) {
                            stopDiscoveryLocked()
                            _state.value = WirelessPairingState.Idle
                            true
                        } else {
                            false
                        }
                    }
                    if (timedOut) {
                        cancelOngoingNotification(appCtx)
                    }
                }
                true
            } catch (e: Throwable) {
                stopDiscoveryLocked()
                _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_exception, e.message ?: ""))
                false
            }
        }
        if (startedOk) {
            showSearchingNotification(appCtx)
        } else {
            cancelOngoingNotification(appCtx)
        }
    }

    fun clearStatus(context: Context? = null) {
        val shouldCancelNotification = synchronized(opLock) {
            val current = _state.value
            if (current is WirelessPairingState.Error ||
                current is WirelessPairingState.WaitingForWirelessDebugging ||
                current is WirelessPairingState.SearchingPairingService ||
                current is WirelessPairingState.PairingServiceFound
            ) {
                beginNewOperationLocked()
                _state.value = WirelessPairingState.Idle
                true
            } else {
                stopDiscoveryLocked()
                false
            }
        }
        if (shouldCancelNotification && context != null) {
            cancelOngoingNotification(context.applicationContext)
        }
    }

    fun clearError(context: Context? = null) {
        clearStatus(context)
    }

    private fun beginNewOperationLocked(): Long {
        val gen = operationGen.incrementAndGet()
        activeOperationJob?.cancel()
        activeOperationJob = null
        stopDiscoveryLocked()
        return gen
    }

    private fun beginNewOperation(): Long = synchronized(opLock) {
        beginNewOperationLocked()
    }

    private fun launchTrackedOperation(opGen: Long, block: suspend CoroutineScope.() -> Unit): Boolean {
        synchronized(opLock) {
            if (operationGen.get() != opGen) return false
            activeOperationJob?.cancel()
            activeOperationJob = scope.launch(block = block)
            return true
        }
    }

    private fun updateStateIfCurrent(opGen: Long, newState: WirelessPairingState): Boolean {
        return synchronized(opLock) {
            if (operationGen.get() != opGen) {
                false
            } else {
                _state.value = newState
                true
            }
        }
    }

    private fun resetBusyStateIfCurrent(appCtx: Context, opGen: Long) {
        val cleared = synchronized(opLock) {
            if (operationGen.get() == opGen &&
                (_state.value is WirelessPairingState.LaunchingDaemon ||
                    _state.value is WirelessPairingState.PairingInProgress)
            ) {
                _state.value = WirelessPairingState.Idle
                true
            } else {
                false
            }
        }
        if (cleared) {
            cancelOngoingNotification(appCtx)
        }
    }

    private fun cancelOngoingNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    private fun stopDiscoveryLocked() {
        discoveryGen.incrementAndGet()
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = null
        val prev = activeDiscovery
        activeDiscovery = null
        prev?.requestStop()
    }

    fun stopDiscovery() {
        synchronized(opLock) {
            stopDiscoveryLocked()
        }
    }

    fun pairAndStartDaemon(
        context: Context,
        host: String,
        port: Int,
        code: String,
        onFinished: (() -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        val opGen = beginNewOperation()

        val launched = launchTrackedOperation(opGen) {
            try {
                if (!updateStateIfCurrent(opGen, WirelessPairingState.PairingInProgress)) {
                    return@launchTrackedOperation
                }
                showProgressNotification(appCtx, appCtx.getString(R.string.notif_pairing_progress, host, port))

                val manager = DeskPadAdbManager.getInstance(appCtx)
                val pairResult = manager.pair(host, port, code)
                if (operationGen.get() != opGen) return@launchTrackedOperation
                if (pairResult.isFailure) {
                    val err = pairResult.exceptionOrNull()?.message ?: appCtx.getString(R.string.notif_pair_failed_title)
                    if (updateStateIfCurrent(opGen, WirelessPairingState.Error(err))) {
                        showResultNotification(appCtx, appCtx.getString(R.string.notif_pair_failed_title), err)
                    }
                    return@launchTrackedOperation
                }

                // Give adbd a short moment after fresh pairing to advertise _adb-tls-connect._tcp
                delay(400L)
                if (operationGen.get() != opGen) return@launchTrackedOperation
                launchDaemonInternal(appCtx, manager, opGen, knownLocalEndpoint = null)
            } catch (e: CancellationException) {
                throw e
            } finally {
                resetBusyStateIfCurrent(appCtx, opGen)
                onFinished?.invoke()
            }
        }
        if (!launched) {
            onFinished?.invoke()
        }
    }

    fun startDaemonOnly(context: Context) {
        startDaemonOrWaitForWirelessDebugging(context, onNeedDeveloperSettings = null)
    }

    /**
     * Tries a quick connect to Wireless Debugging first (in case it is already ON).
     * If Wireless Debugging is currently OFF, starts an mDNS listener for `_adb-tls-connect._tcp.`
     * and opens Developer Options so the instant the user flips Wireless Debugging ON, DeskPad
     * automatically starts the UHID driver and notifies them they can turn Wireless Debugging right back OFF!
     */
    fun startDaemonOrWaitForWirelessDebugging(
        context: Context,
        onNeedDeveloperSettings: (() -> Unit)?,
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        val opGen = beginNewOperation()
        launchTrackedOperation(opGen) {
            try {
                if (!updateStateIfCurrent(opGen, WirelessPairingState.LaunchingDaemon)) {
                    return@launchTrackedOperation
                }
                showProgressNotification(appCtx, appCtx.getString(R.string.notif_launching_progress))

                val manager = DeskPadAdbManager.getInstance(appCtx)
                val quickResult = manager.startDaemonWithInfo(connectTimeoutMs = 2_000L)
                if (operationGen.get() != opGen) return@launchTrackedOperation
                if (quickResult.isSuccess) {
                    handleDaemonStarted(appCtx, quickResult.getOrNull()?.usbDebuggingEnabled, opGen)
                    return@launchTrackedOperation
                }

                val err = quickResult.exceptionOrNull()
                if (err is DeskPadAdbManager.AdbNotReachableException) {
                    val discoveryStarted = beginAutoStartDiscovery(appCtx, opGen)
                    if (discoveryStarted && onNeedDeveloperSettings != null && operationGen.get() == opGen) {
                        withContext(Dispatchers.Main) {
                            if (operationGen.get() == opGen) {
                                onNeedDeveloperSettings()
                            }
                        }
                    }
                } else {
                    val msg = err?.message ?: appCtx.getString(R.string.notif_launch_failed_title)
                    if (updateStateIfCurrent(opGen, WirelessPairingState.Error(msg))) {
                        showResultNotification(appCtx, appCtx.getString(R.string.notif_launch_failed_title), msg)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                resetBusyStateIfCurrent(appCtx, opGen)
            }
        }
    }

    private fun beginAutoStartDiscovery(appCtx: Context, opGen: Long): Boolean {
        val nsd = appCtx.getSystemService(NsdManager::class.java) ?: run {
            updateStateIfCurrent(opGen, WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed)))
            return false
        }

        val triggered = AtomicBoolean(false)
        val queueLock = Any()
        val pendingQueue = ArrayDeque<NsdServiceInfo>()
        var resolvingInFlight = false
        var discGen = 0L
        var managed: ManagedDiscovery? = null

        fun drainNext() {
            if (triggered.get() || discoveryGen.get() != discGen || operationGen.get() != opGen) return
            val next = synchronized(queueLock) {
                if (resolvingInFlight || pendingQueue.isEmpty()) return
                resolvingInFlight = true
                pendingQueue.removeFirst()
            }
            @Suppress("DEPRECATION")
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "Auto-start resolve failed ($errorCode) for ${serviceInfo.serviceName}")
                    synchronized(queueLock) { resolvingInFlight = false }
                    drainNext()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    synchronized(queueLock) { resolvingInFlight = false }
                    if (triggered.get() || discoveryGen.get() != discGen || operationGen.get() != opGen) return
                    @Suppress("DEPRECATION")
                    val host = serviceInfo.host?.hostAddress
                    val port = serviceInfo.port
                    val localIps = collectLocalIpAddresses()
                    val isLocal = isLocalDeviceAddress(host, localIps) && isLocalPortBound(port)
                    if (!isLocal) {
                        Log.d(TAG, "Auto-start ignoring non-local connect service: $host:$port")
                        drainNext()
                        return
                    }
                    if (triggered.compareAndSet(false, true)) {
                        val resolvedHost = resolvePairingConnectHost(host)
                        Log.i(TAG, "Auto-start detected local Wireless Debugging at $resolvedHost:$port (raw=$host)")
                        val shouldLaunch = synchronized(opLock) {
                            if (discoveryGen.get() != discGen || operationGen.get() != opGen) {
                                false
                            } else {
                                stopDiscoveryLocked()
                                true
                            }
                        }
                        if (shouldLaunch) {
                            launchTrackedOperation(opGen) {
                                try {
                                    delay(350L)
                                    if (operationGen.get() != opGen) return@launchTrackedOperation
                                    val manager = DeskPadAdbManager.getInstance(appCtx)
                                    launchDaemonInternal(
                                        appCtx = appCtx,
                                        manager = manager,
                                        opGen = opGen,
                                        knownLocalEndpoint = resolvedHost to port,
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } finally {
                                    resetBusyStateIfCurrent(appCtx, opGen)
                                }
                            }
                        }
                    }
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.i(TAG, "Auto-start mDNS discovery started for $regType")
                managed?.markStarted()
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (triggered.get() || discoveryGen.get() != discGen || operationGen.get() != opGen) return
                Log.i(TAG, "Auto-start found connect service: ${service.serviceName}")
                synchronized(queueLock) { pendingQueue.addLast(service) }
                drainNext()
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                val shouldUpdate = synchronized(opLock) {
                    if (discoveryGen.get() != discGen || operationGen.get() != opGen) {
                        false
                    } else {
                        stopDiscoveryLocked()
                        _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed))
                        true
                    }
                }
                if (shouldUpdate) {
                    Log.e(TAG, "Auto-start discovery failed: $errorCode")
                    cancelOngoingNotification(appCtx)
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        val createdManaged = ManagedDiscovery(nsd, listener)
        managed = createdManaged

        val startedOk = synchronized(opLock) {
            if (operationGen.get() != opGen) return false
            stopDiscoveryLocked()
            discGen = discoveryGen.incrementAndGet()
            _state.value = WirelessPairingState.WaitingForWirelessDebugging
            activeDiscovery = createdManaged
            try {
                nsd.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener)
                val capturedDiscGen = discGen
                discoveryTimeoutJob = scope.launch {
                    delay(DISCOVERY_TIMEOUT_MS)
                    val timedOut = synchronized(opLock) {
                        if (operationGen.get() == opGen &&
                            discoveryGen.get() == capturedDiscGen &&
                            _state.value is WirelessPairingState.WaitingForWirelessDebugging
                        ) {
                            stopDiscoveryLocked()
                            _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed))
                            true
                        } else {
                            false
                        }
                    }
                    if (timedOut) {
                        cancelOngoingNotification(appCtx)
                    }
                }
                true
            } catch (e: Throwable) {
                stopDiscoveryLocked()
                _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_exception, e.message ?: ""))
                false
            }
        }
        if (startedOk) {
            showAutoStartWaitingNotification(appCtx)
        } else {
            cancelOngoingNotification(appCtx)
        }
        return startedOk
    }

    private suspend fun launchDaemonInternal(
        appCtx: Context,
        manager: DeskPadAdbManager,
        opGen: Long,
        knownLocalEndpoint: Pair<String, Int>? = null,
    ) {
        if (!updateStateIfCurrent(opGen, WirelessPairingState.LaunchingDaemon)) return
        showProgressNotification(appCtx, appCtx.getString(R.string.notif_launching_progress))

        val startResult = manager.startDaemonWithInfo(
            connectTimeoutMs = 6_000L,
            knownLocalEndpoint = knownLocalEndpoint,
        )
        if (operationGen.get() != opGen) return
        if (startResult.isSuccess) {
            handleDaemonStarted(appCtx, startResult.getOrNull()?.usbDebuggingEnabled, opGen)
        } else {
            val err = startResult.exceptionOrNull()?.message ?: appCtx.getString(R.string.notif_launch_failed_title)
            if (updateStateIfCurrent(opGen, WirelessPairingState.Error(err))) {
                showResultNotification(appCtx, appCtx.getString(R.string.notif_launch_failed_title), err)
            }
        }
    }

    private fun handleDaemonStarted(appCtx: Context, launchUsbEnabled: Boolean?, opGen: Long) {
        val usbEnabled = launchUsbEnabled ?: DeskPadAdbManager.isUsbDebuggingEnabled(appCtx)
        val msg = if (usbEnabled == false) {
            appCtx.getString(R.string.notif_success_enable_usb_text)
        } else {
            appCtx.getString(R.string.notif_success_text)
        }
        val title = if (usbEnabled == false) {
            appCtx.getString(R.string.notif_success_enable_usb_title)
        } else {
            appCtx.getString(R.string.notif_success_title)
        }
        if (!updateStateIfCurrent(opGen, WirelessPairingState.Success(msg))) return
        showResultNotification(appCtx, title, msg)
        onDaemonStartedCallback?.invoke()
    }

    private fun collectLocalIpAddresses(): Set<String> {
        val result = mutableSetOf("127.0.0.1", "::1")
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    stripIpScope(addrs.nextElement().hostAddress)?.let { result.add(it) }
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    private fun isLocalPortBound(port: Int): Boolean {
        if (port !in 1024..65535) return false
        return try {
            ServerSocket().use { s ->
                s.bind(InetSocketAddress("127.0.0.1", port), 1)
            }
            // Successfully bound -> nothing is listening on this local port
            false
        } catch (_: Throwable) {
            // BindException / EADDRINUSE -> local adbd is bound on this port
            true
        }
    }

    internal fun stripIpScope(address: String?): String? {
        if (address.isNullOrBlank()) return null
        val pct = address.indexOf('%')
        return if (pct >= 0) address.substring(0, pct) else address
    }

    internal fun isLocalDeviceAddress(hostAddress: String?, localAddresses: Set<String>): Boolean {
        val clean = stripIpScope(hostAddress) ?: return false
        if (clean == "127.0.0.1" || clean == "::1") return true
        return localAddresses.any { stripIpScope(it) == clean }
    }

    /**
     * Converts a verified local NSD host address into a socket-connectable host string.
     * Link-local IPv6 addresses (fe80::...) require a zone index and fail if scope-stripped;
     * routing them to loopback 127.0.0.1 reliably reaches local adbd (which binds [::]).
     */
    internal fun resolvePairingConnectHost(hostAddress: String?): String {
        if (hostAddress.isNullOrBlank()) return "127.0.0.1"
        val clean = stripIpScope(hostAddress) ?: return "127.0.0.1"
        return if (clean.startsWith("fe80:", ignoreCase = true)) {
            "127.0.0.1"
        } else {
            hostAddress
        }
    }

    private fun ensureNotificationChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notif_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    private fun showSearchingNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val usbEnabled = DeskPadAdbManager.isUsbDebuggingEnabled(context)
        val body = if (usbEnabled != true) {
            context.getString(R.string.notif_searching_usb_and_wifi_text)
        } else {
            context.getString(R.string.notif_searching_text)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(context.getString(R.string.notif_searching_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun showAutoStartWaitingNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val usbEnabled = DeskPadAdbManager.isUsbDebuggingEnabled(context)
        val body = if (usbEnabled == false) {
            context.getString(R.string.notif_autostart_usb_and_wifi_text)
        } else {
            context.getString(R.string.notif_autostart_wifi_text)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(context.getString(R.string.notif_autostart_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun showCodeInputNotification(context: Context, host: String, port: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel(context.getString(R.string.notif_input_label))
            .build()

        val intent = Intent(context, WirelessPairingReceiver::class.java).apply {
            action = ACTION_SUBMIT_CODE
            putExtra(EXTRA_HOST, host)
            putExtra(EXTRA_PORT, port)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, flags)

        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            context.getString(R.string.notif_action_enter_code),
            pendingIntent,
        )
            .addRemoteInput(remoteInput)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(context.getString(R.string.notif_ready_title))
            .setContentText(context.getString(R.string.notif_ready_text))
            .addAction(action)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun showProgressNotification(context: Context, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun showResultNotification(context: Context, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }
}

class WirelessPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessPairingCoordinator.ACTION_SUBMIT_CODE) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(WirelessPairingCoordinator.KEY_PAIRING_CODE)?.toString()
            ?: return
        val host = intent.getStringExtra(WirelessPairingCoordinator.EXTRA_HOST) ?: "127.0.0.1"
        val port = intent.getIntExtra(WirelessPairingCoordinator.EXTRA_PORT, -1)
        if (port > 0) {
            val pendingResult = goAsync()
            val finished = AtomicBoolean(false)
            fun finishOnce() {
                if (finished.compareAndSet(false, true)) {
                    runCatching { pendingResult.finish() }
                }
            }
            // Safety cap below Android's 10s BroadcastReceiver ANR window while keeping
            // the process unfrozen during Wireless ADB TLS pairing + daemon launch.
            val guardJob = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                delay(8_500L)
                finishOnce()
            }
            WirelessPairingCoordinator.pairAndStartDaemon(context, host, port, code) {
                guardJob.cancel()
                finishOnce()
            }
        }
    }
}
