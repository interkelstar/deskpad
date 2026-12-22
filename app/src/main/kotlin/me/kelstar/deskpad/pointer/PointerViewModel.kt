package me.kelstar.deskpad.pointer

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import me.kelstar.deskpad.accessibility.AccessibilityConflictChecker
import me.kelstar.deskpad.adb.DeskPadAdbManager
import me.kelstar.deskpad.adb.WirelessPairingCoordinator
import me.kelstar.deskpad.adb.WirelessPairingState
import me.kelstar.deskpad.imu.GlassesImuController
import me.kelstar.deskpad.imu.GlassesImuState
import me.kelstar.deskpad.input.AirMouseSensorController
import me.kelstar.deskpad.input.TouchpadGestureEngine
import me.kelstar.deskpad.settings.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DeskPadUiState(
    val controlMode: ControlMode = ControlMode.TOUCHPAD,
    val driverState: DriverState = DriverState.Disconnected,
    val externalDisplay: ExternalDisplayInfo? = null,
    val boundToExternalDisplay: Boolean = false,
    val settings: PointerSettings = PointerSettings(),
    val isGestureDragging: Boolean = false,
    val isAirTriggerHeld: Boolean = false,
    val isClutched: Boolean = false,
    val isOledDimmed: Boolean = false,
    val isRemoteKeyboardOpen: Boolean = false,
    val isLandscapeRequested: Boolean = false,
    val hasGyroscope: Boolean = true,
    val hasPairedOnce: Boolean = false,
    val isUsbDebuggingEnabled: Boolean? = null,
    val glassesImuState: GlassesImuState = GlassesImuState.NotDetected,
    val conflictingAccessibilityServices: List<String> = emptyList(),
    val wirelessPairingState: WirelessPairingState = WirelessPairingState.Idle,
) {
    val isAnyDragActive: Boolean
        get() = isGestureDragging || isAirTriggerHeld
}

class PointerViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val displayMonitor = DisplayMonitor(application)
    private val localDaemonDriver = LocalDaemonUhidDriver(application)
    private val glassesImuController = GlassesImuController(application)

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        application.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        application.getSystemService(Vibrator::class.java)
    }

    private val _uiState = MutableStateFlow(
        DeskPadUiState(
            settings = settingsRepo.settings.value,
        )
    )
    val uiState: StateFlow<DeskPadUiState> = _uiState.asStateFlow()

    // Separate throttled flow for Air Mouse reticle preview so 200Hz gyro samples
    // never cause full-screen Compose recompositions.
    private val _gyroPreview = MutableStateFlow(0f to 0f)
    val gyroPreview: StateFlow<Pair<Float, Float>> = _gyroPreview.asStateFlow()

    private val _openDeveloperSettingsEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openDeveloperSettingsEvent: SharedFlow<String> = _openDeveloperSettingsEvent.asSharedFlow()

    private var previewX = 0f
    private var previewY = 0f
    private var lastPreviewEmitMs = 0L
    private var pointerScaleSendJob: Job? = null

    @Volatile
    private var appUsbDebuggingEnabled: Boolean? = null

    @Volatile
    private var isAppResumed: Boolean = false

    val touchpadEngine = TouchpadGestureEngine(
        callbacks = object : TouchpadGestureEngine.Callbacks {
            override fun onMove(dx: Float, dy: Float) {
                localDaemonDriver.moveBy(dx, dy)
            }

            override fun onClick(button: MouseButton) {
                localDaemonDriver.click(button)
            }

            override fun onButtonChanged(button: MouseButton, pressed: Boolean) {
                localDaemonDriver.setButton(button, pressed)
            }

            override fun onScroll(vertical: Float, horizontal: Float) {
                localDaemonDriver.scroll(vertical, horizontal)
            }

            override fun onDragStateChanged(isDragging: Boolean) {
                _uiState.update { it.copy(isGestureDragging = isDragging) }
            }

            override fun onHapticTick() {
                performHapticTick()
            }
        }
    )

    private val airMouseController = AirMouseSensorController(
        context = application,
        settingsProvider = { _uiState.value.settings },
        glassesRateProvider = glassesImuController::getLatestAngularRate,
        onDelta = { dx, dy ->
            localDaemonDriver.moveBy(dx, dy)
            previewX = (previewX * 0.85f + dx * 0.25f).coerceIn(-1f, 1f)
            previewY = (previewY * 0.85f + dy * 0.25f).coerceIn(-1f, 1f)
            val now = SystemClock.uptimeMillis()
            if (now - lastPreviewEmitMs >= 33L) {
                lastPreviewEmitMs = now
                _gyroPreview.value = previewX to previewY
            }
        },
    )

    init {
        _uiState.update { it.copy(hasGyroscope = airMouseController.hasGyroscope) }
        displayMonitor.start()
        glassesImuController.register()

        WirelessPairingCoordinator.setOnDaemonStartedCallback {
            connectDaemon()
        }

        viewModelScope.launch {
            localDaemonDriver.state.collect { state ->
                _uiState.update { it.copy(driverState = state) }
            }
        }
        viewModelScope.launch {
            var lastCursorScale: Float? = null
            var lastGlassesComp: Boolean? = null
            var lastAutoLaunch: Boolean? = null
            settingsRepo.settings.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
                if (settings.cursorScale != lastCursorScale) {
                    val isFirst = lastCursorScale == null
                    lastCursorScale = settings.cursorScale
                    if (_uiState.value.driverState is DriverState.Ready) {
                        val targetScale = settings.cursorScale
                        pointerScaleSendJob?.cancel()
                        if (isFirst) {
                            localDaemonDriver.setSystemPointerScale(targetScale)
                        } else {
                            pointerScaleSendJob = viewModelScope.launch {
                                delay(80L)
                                if (_uiState.value.driverState is DriverState.Ready) {
                                    localDaemonDriver.setSystemPointerScale(targetScale)
                                }
                            }
                        }
                    }
                }
                if (settings.airMouseGlassesCompensation != lastGlassesComp) {
                    lastGlassesComp = settings.airMouseGlassesCompensation
                    syncAirMouseSensorState()
                }
                if (settings.autoLaunchOnConnect != lastAutoLaunch) {
                    lastAutoLaunch = settings.autoLaunchOnConnect
                    syncAutoLaunchPreference(settings.autoLaunchOnConnect)
                }
            }
        }
        viewModelScope.launch {
            glassesImuController.state.collect { imuState ->
                _uiState.update { it.copy(glassesImuState = imuState) }
            }
        }
        viewModelScope.launch {
            var lastExternalDisplayId: Int? = null
            displayMonitor.externalDisplay.collect { display ->
                _uiState.update { it.copy(externalDisplay = display) }
                if (display?.displayId != lastExternalDisplayId) {
                    lastExternalDisplayId = display?.displayId
                    glassesImuController.refreshDevices(
                        autoRequestPermission = isAppResumed &&
                            _uiState.value.controlMode == ControlMode.AIR_MOUSE &&
                            _uiState.value.settings.airMouseGlassesCompensation,
                    )
                    if (_uiState.value.driverState is DriverState.Ready) {
                        localDaemonDriver.rebindExternalDisplay()
                    }
                }
            }
        }
        viewModelScope.launch {
            localDaemonDriver.boundToExternalDisplay.collect { bound ->
                _uiState.update { it.copy(boundToExternalDisplay = bound) }
            }
        }
        viewModelScope.launch {
            localDaemonDriver.usbDebuggingEnabled.collect { daemonUsb ->
                _uiState.update {
                    it.copy(isUsbDebuggingEnabled = daemonUsb ?: appUsbDebuggingEnabled)
                }
            }
        }
        viewModelScope.launch {
            WirelessPairingCoordinator.state.collect { pairingState ->
                val pairedOnDisk = DeskPadAdbManager.hasPairedOnce(getApplication())
                _uiState.update {
                    it.copy(
                        wirelessPairingState = pairingState,
                        hasPairedOnce = pairedOnDisk || pairingState is WirelessPairingState.Success,
                    )
                }
            }
        }

        refreshSystemStatuses()
        connectDaemon()
    }

    fun refreshSystemStatuses() {
        val app = getApplication<Application>()
        displayMonitor.refresh()
        glassesImuController.refreshDevices(autoRequestPermission = false)
        val conflicts = AccessibilityConflictChecker.findConflictingServices(app)
        val pairedOnce = DeskPadAdbManager.hasPairedOnce(app)
        appUsbDebuggingEnabled = DeskPadAdbManager.isUsbDebuggingEnabled(app)
        val effectiveUsbDebugging = localDaemonDriver.usbDebuggingEnabled.value ?: appUsbDebuggingEnabled
        _uiState.update {
            it.copy(
                hasPairedOnce = pairedOnce,
                isUsbDebuggingEnabled = effectiveUsbDebugging,
                conflictingAccessibilityServices = conflicts,
            )
        }
    }

    fun connectDaemon() {
        viewModelScope.launch {
            refreshSystemStatuses()
            clearHeldButtons()
            val result = localDaemonDriver.connect()
            if (result.isSuccess) {
                localDaemonDriver.setSystemPointerScale(_uiState.value.settings.cursorScale)
                localDaemonDriver.setAutoLaunchOnExternalDisplay(_uiState.value.settings.autoLaunchOnConnect)
                WirelessPairingCoordinator.clearStatus(getApplication())
            }
        }
    }

    fun startNotificationPairing() {
        WirelessPairingCoordinator.startNotificationPairingFlow(getApplication())
    }

    fun pairManuallyAndStart(host: String, port: Int, code: String) {
        WirelessPairingCoordinator.pairAndStartDaemon(getApplication(), host, port, code)
    }

    fun startLocalDaemonViaWirelessAdb() {
        viewModelScope.launch {
            // 1. First try connecting directly to an already-running local UHID daemon (100% offline,
            // zero Wi-Fi needed — e.g. in a car or airplane!).
            val localResult = localDaemonDriver.connect()
            if (localResult.isSuccess) {
                localDaemonDriver.setSystemPointerScale(_uiState.value.settings.cursorScale)
                localDaemonDriver.setAutoLaunchOnExternalDisplay(_uiState.value.settings.autoLaunchOnConnect)
                WirelessPairingCoordinator.clearStatus(getApplication())
                return@launch
            }
            // 2. Otherwise try Wireless Debugging immediately; if it's currently OFF, listen for
            // _adb-tls-connect._tcp via mDNS and emit a lifecycle-safe event to open Developer Options.
            WirelessPairingCoordinator.startDaemonOrWaitForWirelessDebugging(
                getApplication(),
                onNeedDeveloperSettings = {
                    _openDeveloperSettingsEvent.tryEmit("toggle_adb_wireless")
                },
            )
        }
    }

    fun rebindExternalDisplay() {
        localDaemonDriver.rebindExternalDisplay()
        performHapticTick()
    }

    fun disconnectDaemon() {
        clearHeldButtons()
        localDaemonDriver.disconnect()
        _uiState.update {
            it.copy(
                boundToExternalDisplay = false,
                isUsbDebuggingEnabled = appUsbDebuggingEnabled,
                driverState = DriverState.Disconnected,
            )
        }
    }

    fun setControlMode(mode: ControlMode) {
        if (_uiState.value.controlMode == mode) return
        touchpadEngine.reset()
        setAirTriggerHeld(false)
        setClutched(false)
        previewX = 0f
        previewY = 0f
        _gyroPreview.value = 0f to 0f
        _uiState.update {
            it.copy(
                controlMode = mode,
                // Air Mouse stays portrait for comfortable pointing
                isLandscapeRequested = if (mode == ControlMode.AIR_MOUSE) false else it.isLandscapeRequested,
            )
        }
        syncAirMouseSensorState()
        performHapticTick()
    }

    fun toggleLandscapeMode() {
        if (_uiState.value.controlMode != ControlMode.TOUCHPAD) return
        touchpadEngine.reset()
        _uiState.update { it.copy(isLandscapeRequested = !it.isLandscapeRequested) }
        performHapticTick()
    }

    fun onAppResumed() {
        isAppResumed = true
        refreshSystemStatuses()
        val liveState = localDaemonDriver.state.value
        when (liveState) {
            is DriverState.Ready -> {
                // Verify the background UHID daemon is genuinely still alive (e.g. wasn't killed
                // if the user disabled debugging in Settings while DeskPad was paused), and rebind
                // if the external display slept & woke while DeskPad was frozen in background.
                viewModelScope.launch {
                    if (!localDaemonDriver.verifyConnection()) {
                        connectDaemon()
                    } else if (_uiState.value.externalDisplay != null && !localDaemonDriver.boundToExternalDisplay.value) {
                        localDaemonDriver.rebindExternalDisplay()
                    }
                }
            }
            is DriverState.Connecting -> Unit
            else -> connectDaemon()
        }
        syncAirMouseSensorState()
    }

    fun requestGlassesImuPermission() {
        glassesImuController.requestPermission()
        performHapticTick()
    }

    fun onAppPaused() {
        isAppResumed = false
        airMouseController.stop()
        glassesImuController.stopStreaming()
        clearHeldButtons()
    }

    fun onTouchpadFrame(pointers: List<TouchpadGestureEngine.TouchPoint>) {
        touchpadEngine.onTouchFrame(pointers, _uiState.value.settings)
    }

    fun onTouchpadCancel() {
        touchpadEngine.reset()
    }

    fun onAirTriggerClick() {
        localDaemonDriver.click(MouseButton.LEFT)
        performHapticTick()
    }

    fun onAirRightClick() {
        localDaemonDriver.click(MouseButton.RIGHT)
        performHapticTick()
    }

    fun setAirTriggerHeld(held: Boolean) {
        if (_uiState.value.isAirTriggerHeld == held) return
        _uiState.update { it.copy(isAirTriggerHeld = held) }
        if (held) {
            airMouseController.notifyButtonDown()
            performHapticTick()
        }
        localDaemonDriver.setButton(MouseButton.LEFT, held)
    }

    fun setClutched(clutched: Boolean) {
        airMouseController.setClutched(clutched)
        _uiState.update { it.copy(isClutched = clutched) }
        if (clutched) performHapticTick()
    }

    fun recenterPointer() {
        airMouseController.recenter()
        localDaemonDriver.recenter()
        previewX = 0f
        previewY = 0f
        _gyroPreview.value = 0f to 0f
        performHapticTick()
    }

    fun onScrollStripDelta(dyPx: Float) {
        val settings = _uiState.value.settings
        // Scrollbar semantics: dragging the scrollbar strip DOWN scrolls DOWN the page (negative HID wheel)
        val delta = -dyPx * 0.055f * settings.scrollSpeed
        localDaemonDriver.scroll(vertical = delta, horizontal = 0f)
    }

    fun setOledDimmed(dimmed: Boolean) {
        touchpadEngine.reset()
        setAirTriggerHeld(false)
        setClutched(false)
        _uiState.update {
            it.copy(
                isOledDimmed = dimmed,
                isRemoteKeyboardOpen = if (dimmed) false else it.isRemoteKeyboardOpen,
            )
        }
        performHapticTick()
    }

    fun setRemoteKeyboardOpen(open: Boolean) {
        _uiState.update { it.copy(isRemoteKeyboardOpen = open) }
        performHapticTick()
    }

    fun sendTextToExternalDisplay(text: String, pressEnter: Boolean) {
        val cleanedText = if (pressEnter) text.trimEnd('\r', '\n') else text
        if (cleanedText.isEmpty() && !pressEnter) return
        if (cleanedText.isNotEmpty()) {
            val clipboard = getApplication<Application>().getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("DeskPad", cleanedText))
        }
        _uiState.update { it.copy(isRemoteKeyboardOpen = false) }
        performHapticTick()
        viewModelScope.launch {
            // Wait long enough for both normal and floating phone keyboards (e.g. Gboard / voice IME)
            // to close and for FLAG_NOT_FOCUSABLE to return focus cleanly to the external display
            // in both Portrait and Landscape Touchpad modes.
            delay(320L)
            if (cleanedText.isNotEmpty()) {
                localDaemonDriver.sendExternalKeyAction(
                    keyCode = KeyEvent.KEYCODE_PASTE,
                    followUpKeyCode = if (pressEnter) KeyEvent.KEYCODE_ENTER else 0,
                )
            } else if (pressEnter) {
                localDaemonDriver.sendExternalKeyAction(KeyEvent.KEYCODE_ENTER)
            }
            if (pressEnter) {
                // Queued sequentially on the daemon's single-threaded bgExecutor AFTER PASTE+ENTER finishes.
                // Waiting 650ms post-Enter lets Chrome/search bars close their IME and navigate first so
                // we never race with navigation and send an unwanted KEYCODE_BACK.
                localDaemonDriver.hideExternalKeyboard(settleDelayMs = 650)
            }
        }
    }

    fun sendExternalKey(keyCode: Int) {
        performHapticTick()
        localDaemonDriver.sendExternalKeyAction(keyCode)
    }

    fun hideExternalKeyboard() {
        performHapticTick()
        localDaemonDriver.hideExternalKeyboard()
    }

    fun updateSettings(transform: (PointerSettings) -> PointerSettings) {
        settingsRepo.update(transform)
    }

    private fun syncAutoLaunchPreference(enabled: Boolean) {
        val app = getApplication<Application>()
        runCatching {
            val component = ComponentName(app.packageName, "${app.packageName}.UsbAutoLaunchActivity")
            val desiredState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            app.packageManager.setComponentEnabledSetting(
                component,
                desiredState,
                PackageManager.DONT_KILL_APP,
            )
        }
        if (_uiState.value.driverState is DriverState.Ready) {
            localDaemonDriver.setAutoLaunchOnExternalDisplay(enabled)
        }
    }

    private fun syncAirMouseSensorState() {
        val state = _uiState.value
        if (state.controlMode == ControlMode.AIR_MOUSE) {
            airMouseController.start()
            if (state.settings.airMouseGlassesCompensation) {
                glassesImuController.startStreaming(autoRequestPermission = true)
            } else {
                glassesImuController.stopStreaming()
            }
        } else {
            airMouseController.stop()
            glassesImuController.stopStreaming()
        }
    }

    private fun clearHeldButtons() {
        touchpadEngine.reset()
        airMouseController.setClutched(false)
        if (_uiState.value.isAirTriggerHeld) {
            localDaemonDriver.setButton(MouseButton.LEFT, false)
        }
        _uiState.update {
            it.copy(
                isGestureDragging = false,
                isAirTriggerHeld = false,
                isClutched = false,
            )
        }
    }

    private fun performHapticTick() {
        if (!_uiState.value.settings.hapticFeedback) return
        val vib = vibrator ?: return
        try {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Throwable) {
        }
    }

    override fun onCleared() {
        super.onCleared()
        pointerScaleSendJob?.cancel()
        WirelessPairingCoordinator.setOnDaemonStartedCallback(null)
        airMouseController.stop()
        glassesImuController.unregister()
        displayMonitor.stop()
        localDaemonDriver.shutdown()
    }
}
