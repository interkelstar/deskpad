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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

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
 * Discovers Android's local Wireless Debugging pairing service (_adb-tls-pairing._tcp) via NsdManager
 * and shows a Direct Reply notification so the user can enter the 6-digit pairing code directly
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<WirelessPairingState>(WirelessPairingState.Idle)
    val state: StateFlow<WirelessPairingState> = _state.asStateFlow()

    @Volatile
    private var nsdManager: NsdManager? = null

    @Volatile
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    @Volatile
    private var autoStartTimeoutJob: Job? = null

    @Volatile
    private var onDaemonStartedCallback: (() -> Unit)? = null

    fun setOnDaemonStartedCallback(callback: (() -> Unit)?) {
        onDaemonStartedCallback = callback
    }

    fun startNotificationPairingFlow(context: Context) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        stopDiscovery()

        _state.value = WirelessPairingState.SearchingPairingService
        showSearchingNotification(appCtx)

        val nsd = appCtx.getSystemService(NsdManager::class.java) ?: run {
            _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_nsd_unavailable))
            return
        }
        nsdManager = nsd

        val resolving = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.i(TAG, "mDNS discovery started for $regType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                Log.i(TAG, "Found pairing service: ${service.serviceName}")
                if (!resolving.compareAndSet(false, true)) return
                @Suppress("DEPRECATION")
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolving.set(false)
                        Log.w(TAG, "Resolve failed ($errorCode) for ${serviceInfo.serviceName}")
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        resolving.set(false)
                        @Suppress("DEPRECATION")
                        val host = serviceInfo.host?.hostAddress ?: "127.0.0.1"
                        val port = serviceInfo.port
                        if (port > 0) {
                            Log.i(TAG, "Resolved pairing service: $host:$port")
                            _state.value = WirelessPairingState.PairingServiceFound(host, port)
                            showCodeInputNotification(appCtx, host, port)
                        }
                    }
                })
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(TAG, "Start discovery failed: $errorCode")
                _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_start_failed, errorCode))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        discoveryListener = listener
        try {
            nsd.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Throwable) {
            _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_exception, e.message ?: ""))
        }
    }

    fun clearStatus(context: Context? = null) {
        stopDiscovery()
        val current = _state.value
        if (current is WirelessPairingState.Error ||
            current is WirelessPairingState.WaitingForWirelessDebugging ||
            current is WirelessPairingState.SearchingPairingService
        ) {
            if (context != null) {
                cancelOngoingNotification(context.applicationContext)
            }
            _state.value = WirelessPairingState.Idle
        }
    }

    fun clearError(context: Context? = null) {
        clearStatus(context)
    }

    private fun cancelOngoingNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    fun stopDiscovery() {
        autoStartTimeoutJob?.cancel()
        autoStartTimeoutJob = null
        val nsd = nsdManager
        val listener = discoveryListener
        discoveryListener = null
        if (nsd != null && listener != null) {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    fun pairAndStartDaemon(context: Context, host: String, port: Int, code: String) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        stopDiscovery()

        scope.launch {
            _state.value = WirelessPairingState.PairingInProgress
            showProgressNotification(appCtx, appCtx.getString(R.string.notif_pairing_progress, host, port))

            val manager = DeskPadAdbManager.getInstance(appCtx)
            val pairResult = manager.pair(host, port, code)
            if (pairResult.isFailure) {
                val err = pairResult.exceptionOrNull()?.message ?: appCtx.getString(R.string.notif_pair_failed_title)
                _state.value = WirelessPairingState.Error(err)
                showResultNotification(appCtx, appCtx.getString(R.string.notif_pair_failed_title), err)
                return@launch
            }

            // Give adbd a short moment after fresh pairing to advertise _adb-tls-connect._tcp
            delay(400L)
            launchDaemonInternal(appCtx, manager)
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
        stopDiscovery()
        scope.launch {
            _state.value = WirelessPairingState.LaunchingDaemon
            showProgressNotification(appCtx, appCtx.getString(R.string.notif_launching_progress))

            val manager = DeskPadAdbManager.getInstance(appCtx)
            val quickResult = manager.startDaemonWithInfo(
                directHost = null,
                directPort = null,
                connectTimeoutMs = 2_000L,
            )
            if (quickResult.isSuccess) {
                handleDaemonStarted(appCtx, quickResult.getOrNull()?.usbDebuggingEnabled)
                return@launch
            }

            val err = quickResult.exceptionOrNull()
            if (err is DeskPadAdbManager.AdbNotReachableException) {
                beginAutoStartDiscovery(appCtx)
                if (onNeedDeveloperSettings != null) {
                    withContext(Dispatchers.Main) {
                        onNeedDeveloperSettings()
                    }
                }
            } else {
                val msg = err?.message ?: appCtx.getString(R.string.notif_launch_failed_title)
                _state.value = WirelessPairingState.Error(msg)
                showResultNotification(appCtx, appCtx.getString(R.string.notif_launch_failed_title), msg)
            }
        }
    }

    private fun beginAutoStartDiscovery(appCtx: Context) {
        stopDiscovery()
        _state.value = WirelessPairingState.WaitingForWirelessDebugging
        showAutoStartWaitingNotification(appCtx)

        val nsd = appCtx.getSystemService(NsdManager::class.java) ?: run {
            _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed))
            return
        }
        nsdManager = nsd

        val triggered = AtomicBoolean(false)
        val resolving = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.i(TAG, "Auto-start mDNS discovery started for $regType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (triggered.get()) return
                if (!resolving.compareAndSet(false, true)) return
                Log.i(TAG, "Auto-start found connect service: ${service.serviceName}")
                @Suppress("DEPRECATION")
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolving.set(false)
                        Log.w(TAG, "Auto-start resolve failed ($errorCode) for ${serviceInfo.serviceName}")
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        resolving.set(false)
                        @Suppress("DEPRECATION")
                        val host = serviceInfo.host?.hostAddress ?: "127.0.0.1"
                        val port = serviceInfo.port
                        if (port > 0 && triggered.compareAndSet(false, true)) {
                            Log.i(TAG, "Auto-start resolved Wireless Debugging at $host:$port")
                            stopDiscovery()
                            scope.launch {
                                delay(250L)
                                val manager = DeskPadAdbManager.getInstance(appCtx)
                                launchDaemonInternal(appCtx, manager, directHost = host, directPort = port)
                            }
                        }
                    }
                })
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(TAG, "Auto-start discovery failed: $errorCode")
                cancelOngoingNotification(appCtx)
                _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        discoveryListener = listener
        try {
            nsd.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener)
            autoStartTimeoutJob = scope.launch {
                delay(180_000L)
                if (_state.value is WirelessPairingState.WaitingForWirelessDebugging) {
                    stopDiscovery()
                    cancelOngoingNotification(appCtx)
                    _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_adb_connect_failed))
                }
            }
        } catch (e: Throwable) {
            cancelOngoingNotification(appCtx)
            _state.value = WirelessPairingState.Error(appCtx.getString(R.string.err_mdns_exception, e.message ?: ""))
        }
    }

    private suspend fun launchDaemonInternal(
        appCtx: Context,
        manager: DeskPadAdbManager,
        directHost: String? = null,
        directPort: Int? = null,
    ) {
        _state.value = WirelessPairingState.LaunchingDaemon
        showProgressNotification(appCtx, appCtx.getString(R.string.notif_launching_progress))

        val startResult = manager.startDaemonWithInfo(directHost = directHost, directPort = directPort)
        if (startResult.isSuccess) {
            handleDaemonStarted(appCtx, startResult.getOrNull()?.usbDebuggingEnabled)
        } else {
            val err = startResult.exceptionOrNull()?.message ?: appCtx.getString(R.string.notif_launch_failed_title)
            _state.value = WirelessPairingState.Error(err)
            showResultNotification(appCtx, appCtx.getString(R.string.notif_launch_failed_title), err)
        }
    }

    private fun handleDaemonStarted(appCtx: Context, launchUsbEnabled: Boolean?) {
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
        _state.value = WirelessPairingState.Success(msg)
        showResultNotification(appCtx, title, msg)
        onDaemonStartedCallback?.invoke()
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
            WirelessPairingCoordinator.pairAndStartDaemon(context, host, port, code)
        }
    }
}
