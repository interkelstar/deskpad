package me.kelstar.deskpad

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import me.kelstar.deskpad.pointer.ControlMode
import me.kelstar.deskpad.pointer.PointerViewModel
import me.kelstar.deskpad.ui.DeskPadScreen
import me.kelstar.deskpad.ui.theme.DeskPadTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PointerViewModel by viewModels()

    private enum class PendingNotificationAction { NONE, PAIR, AUTO_START }

    private var pendingNotificationAction = PendingNotificationAction.NONE

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingNotificationAction
        pendingNotificationAction = PendingNotificationAction.NONE
        when (action) {
            PendingNotificationAction.PAIR -> {
                if (granted) {
                    beginNotificationPairingAndOpenDevSettings()
                } else {
                    Toast.makeText(
                        this,
                        getString(R.string.toast_allow_notifications),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            PendingNotificationAction.AUTO_START -> {
                // Start still works even if user declined notifications
                viewModel.startLocalDaemonViaWirelessAdb()
            }
            PendingNotificationAction.NONE -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_PENDING_NOTIFICATION_ACTION)?.let { saved ->
            pendingNotificationAction = runCatching {
                PendingNotificationAction.valueOf(saved)
            }.getOrDefault(PendingNotificationAction.NONE)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        applyImmersiveFullscreen(enabled = true)

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.openDeveloperSettingsEvent.collect { highlightKey ->
                        if (!isFinishing && !isDestroyed) {
                            openDeveloperSettings(highlightKey)
                        }
                    }
                }
            }

            LaunchedEffect(uiState.settings.keepScreenOn) {
                if (uiState.settings.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(uiState.isOledDimmed) {
                val attrs = window.attributes
                attrs.screenBrightness = if (uiState.isOledDimmed) {
                    0.01f
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                window.attributes = attrs
            }

            // Lock portrait in Air Mouse mode; in Touchpad mode allow landscape (either via Rotate
            // button or device rotation sensor) for a wide laptop-style trackpad.
            LaunchedEffect(uiState.controlMode, uiState.isLandscapeRequested) {
                requestedOrientation = when {
                    uiState.controlMode == ControlMode.AIR_MOUSE ->
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    uiState.isLandscapeRequested ->
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else ->
                        ActivityInfo.SCREEN_ORIENTATION_USER
                }
            }

            // Keep DeskPad in sticky immersive fullscreen whenever the phone keyboard bar is closed
            // so accidental swipes near top/bottom edges never pull down the shade or swipe home.
            // Keep MainActivity non-focusable ONLY while actually bound to an external display and
            // phone keyboard input is closed, so touching the touchpad or Air Mouse trigger never
            // steals window/IME focus from apps running on the external display.
            val keepNonFocusable = uiState.boundToExternalDisplay && !uiState.isRemoteKeyboardOpen
            LaunchedEffect(keepNonFocusable, uiState.isRemoteKeyboardOpen, uiState.controlMode, uiState.isLandscapeRequested) {
                if (!uiState.isRemoteKeyboardOpen) {
                    applyImmersiveFullscreen(enabled = true)
                }
                if (keepNonFocusable) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                    if (uiState.isRemoteKeyboardOpen) {
                        applyImmersiveFullscreen(enabled = false)
                    }
                }
            }

            DeskPadTheme {
                DeskPadScreen(
                    state = uiState,
                    gyroPreviewFlow = viewModel.gyroPreview,
                    onSelectMode = viewModel::setControlMode,
                    onTouchpadFrame = viewModel::onTouchpadFrame,
                    onTouchpadCancel = viewModel::onTouchpadCancel,
                    onAirTriggerClick = viewModel::onAirTriggerClick,
                    onAirTriggerHeld = viewModel::setAirTriggerHeld,
                    onAirRightClick = viewModel::onAirRightClick,
                    onClutchChanged = viewModel::setClutched,
                    onRecenter = viewModel::recenterPointer,
                    onScrollStripDelta = viewModel::onScrollStripDelta,
                    onToggleLandscape = viewModel::toggleLandscapeMode,
                    onSetOledDimmed = viewModel::setOledDimmed,
                    onSetRemoteKeyboardOpen = viewModel::setRemoteKeyboardOpen,
                    onSendTextToExternal = viewModel::sendTextToExternalDisplay,
                    onSendExternalKey = viewModel::sendExternalKey,
                    onHideExternalKeyboard = viewModel::hideExternalKeyboard,
                    onConnectDaemon = viewModel::connectDaemon,
                    onRebindExternalDisplay = viewModel::rebindExternalDisplay,
                    onStartNotificationPairing = ::requestNotificationPairing,
                    onPairManuallyAndStart = viewModel::pairManuallyAndStart,
                    onStartLocalDaemonViaWirelessAdb = ::requestAutoStartOrLaunch,
                    onDisconnectDaemon = viewModel::disconnectDaemon,
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOpenDeveloperSettings = { openDeveloperSettings("toggle_adb_wireless") },
                    onOpenUsbDebuggingSettings = { openDeveloperSettings("enable_adb") },
                    onOpenAboutPhoneSettings = ::openAboutPhoneSettings,
                    onRequestGlassesImuPermission = viewModel::requestGlassesImuPermission,
                    onCopyAdbCommand = { cmd ->
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(ClipData.newPlainText("DeskPad ADB", cmd))
                        Toast.makeText(this, getString(R.string.toast_command_copied), Toast.LENGTH_SHORT).show()
                    },
                    onUpdateSettings = viewModel::updateSettings,
                )
            }
        }
    }

    private fun requestNotificationPairing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingNotificationAction = PendingNotificationAction.PAIR
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        beginNotificationPairingAndOpenDevSettings()
    }

    private fun requestAutoStartOrLaunch() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingNotificationAction = PendingNotificationAction.AUTO_START
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        viewModel.startLocalDaemonViaWirelessAdb()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_NOTIFICATION_ACTION, pendingNotificationAction.name)
    }

    companion object {
        private const val STATE_PENDING_NOTIFICATION_ACTION = "pending_notification_action"
    }

    private fun beginNotificationPairingAndOpenDevSettings() {
        viewModel.startNotificationPairing()
        openDeveloperSettings()
    }

    private fun openAboutPhoneSettings() {
        try {
            startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openDeveloperSettings(highlightKey: String = "toggle_adb_wireless") {
        val highlightArgs = Bundle().apply {
            putString(":settings:fragment_args_key", highlightKey)
        }
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            putExtra(":settings:fragment_args_key", highlightKey)
            putExtra(":settings:show_fragment_args", highlightArgs)
        }
        try {
            startActivity(devIntent)
        } catch (_: Throwable) {
            Toast.makeText(
                this,
                getString(R.string.toast_enable_dev_options),
                Toast.LENGTH_LONG,
            ).show()
            openAboutPhoneSettings()
        }
    }

    private fun applyImmersiveFullscreen(enabled: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !viewModel.uiState.value.isRemoteKeyboardOpen) {
            applyImmersiveFullscreen(enabled = true)
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen(enabled = !viewModel.uiState.value.isRemoteKeyboardOpen)
        viewModel.onAppResumed()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onAppPaused()
    }
}
