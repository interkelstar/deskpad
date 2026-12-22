package me.kelstar.deskpad.ui

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Brightness2
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import me.kelstar.deskpad.R
import me.kelstar.deskpad.adb.WirelessPairingState
import me.kelstar.deskpad.imu.GlassesImuState
import me.kelstar.deskpad.input.TouchpadGestureEngine
import me.kelstar.deskpad.pointer.AdbDaemonCommands
import me.kelstar.deskpad.pointer.DeskPadUiState
import me.kelstar.deskpad.pointer.ControlMode
import me.kelstar.deskpad.pointer.DriverState
import me.kelstar.deskpad.pointer.ExternalDisplayInfo
import me.kelstar.deskpad.pointer.PointerSettings
import me.kelstar.deskpad.ui.theme.DeskPadTheme
import me.kelstar.deskpad.ui.theme.AmberWarn
import me.kelstar.deskpad.ui.theme.CyanAccent
import me.kelstar.deskpad.ui.theme.CyanMuted
import me.kelstar.deskpad.ui.theme.EmeraldOk
import me.kelstar.deskpad.ui.theme.RoseError
import me.kelstar.deskpad.ui.theme.SurfaceDark
import me.kelstar.deskpad.ui.theme.SurfaceElevated
import me.kelstar.deskpad.ui.theme.SurfaceOutline
import me.kelstar.deskpad.ui.theme.TextPrimary
import me.kelstar.deskpad.ui.theme.TextSecondary
import me.kelstar.deskpad.ui.theme.VoidBlack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeskPadScreen(
    state: DeskPadUiState,
    gyroPreviewFlow: StateFlow<Pair<Float, Float>>,
    onSelectMode: (ControlMode) -> Unit,
    onTouchpadFrame: (List<TouchpadGestureEngine.TouchPoint>) -> Unit,
    onTouchpadCancel: () -> Unit = {},
    onAirTriggerClick: () -> Unit,
    onAirTriggerHeld: (Boolean) -> Unit,
    onAirRightClick: () -> Unit,
    onClutchChanged: (Boolean) -> Unit,
    onRecenter: () -> Unit,
    onScrollStripDelta: (Float) -> Unit,
    onToggleLandscape: () -> Unit,
    onSetOledDimmed: (Boolean) -> Unit,
    onSetRemoteKeyboardOpen: (Boolean) -> Unit,
    onSendTextToExternal: (String, Boolean) -> Unit,
    onSendExternalKey: (Int) -> Unit,
    onHideExternalKeyboard: () -> Unit,
    onConnectDaemon: () -> Unit,
    onRebindExternalDisplay: () -> Unit,
    onStartNotificationPairing: () -> Unit,
    onPairManuallyAndStart: (String, Int, String) -> Unit,
    onStartLocalDaemonViaWirelessAdb: () -> Unit,
    onDisconnectDaemon: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenDeveloperSettings: () -> Unit,
    onOpenUsbDebuggingSettings: () -> Unit,
    onOpenAboutPhoneSettings: () -> Unit,
    onRequestGlassesImuPermission: () -> Unit,
    onCopyAdbCommand: (String) -> Unit,
    onUpdateSettings: ((PointerSettings) -> PointerSettings) -> Unit,
) {
    var showConnectionSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    if (state.isOledDimmed) {
        OledDimSurface(
            state = state,
            onTouchpadFrame = onTouchpadFrame,
            onTouchpadCancel = onTouchpadCancel,
            onAirTriggerClick = onAirTriggerClick,
            onAirTriggerHeld = onAirTriggerHeld,
            onAirRightClick = onAirRightClick,
            onScrollStripDelta = onScrollStripDelta,
            onExitDim = { onSetOledDimmed(false) },
        )
        return
    }

    if (isLandscape && state.controlMode == ControlMode.TOUCHPAD) {
        // Widescreen laptop-trackpad layout: compact left control rail + massive rectangular touchpad
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(VoidBlack)
                .displayCutoutPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LandscapeControlRail(
                state = state,
                onOpenConnection = { showConnectionSheet = true },
                onSwitchToAirMouse = { onSelectMode(ControlMode.AIR_MOUSE) },
                onToggleKeyboard = { onSetRemoteKeyboardOpen(!state.isRemoteKeyboardOpen) },
                onToggleDim = { onSetOledDimmed(true) },
                onToggleLandscape = onToggleLandscape,
                onOpenSettings = { showSettingsSheet = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.conflictingAccessibilityServices.isNotEmpty()) {
                    AccessibilityConflictBanner(
                        services = state.conflictingAccessibilityServices,
                        onOpenSettings = onOpenAccessibilitySettings,
                    )
                }
                if (state.isRemoteKeyboardOpen) {
                    RemoteKeyboardBar(
                        onSendText = onSendTextToExternal,
                        onSendKey = onSendExternalKey,
                        onHideExternalKeyboard = onHideExternalKeyboard,
                        onClose = { onSetRemoteKeyboardOpen(false) },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    TouchpadSurface(
                        isDragging = state.isAnyDragActive,
                        onTouchpadFrame = onTouchpadFrame,
                        onTouchpadCancel = onTouchpadCancel,
                    )
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(VoidBlack)
                .displayCutoutPadding()
                .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TopStatusHeader(
                state = state,
                onOpenConnection = { showConnectionSheet = true },
                onToggleKeyboard = { onSetRemoteKeyboardOpen(!state.isRemoteKeyboardOpen) },
                onToggleLandscape = onToggleLandscape,
                onToggleDim = { onSetOledDimmed(true) },
                onOpenSettings = { showSettingsSheet = true },
            )

            if (state.conflictingAccessibilityServices.isNotEmpty()) {
                AccessibilityConflictBanner(
                    services = state.conflictingAccessibilityServices,
                    onOpenSettings = onOpenAccessibilitySettings,
                )
            }

            if (state.isRemoteKeyboardOpen) {
                RemoteKeyboardBar(
                    onSendText = onSendTextToExternal,
                    onSendKey = onSendExternalKey,
                    onHideExternalKeyboard = onHideExternalKeyboard,
                    onClose = { onSetRemoteKeyboardOpen(false) },
                )
            }

            ModeSwitcherBar(
                selected = state.controlMode,
                hasGyro = state.hasGyroscope,
                onSelect = onSelectMode,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when (state.controlMode) {
                    ControlMode.TOUCHPAD -> TouchpadSurface(
                        isDragging = state.isAnyDragActive,
                        onTouchpadFrame = onTouchpadFrame,
                        onTouchpadCancel = onTouchpadCancel,
                    )
                    ControlMode.AIR_MOUSE -> AirMouseSurface(
                        state = state,
                        gyroPreviewFlow = gyroPreviewFlow,
                        onTriggerClick = onAirTriggerClick,
                        onTriggerHeld = onAirTriggerHeld,
                        onRightClick = onAirRightClick,
                        onClutchChanged = onClutchChanged,
                        onRecenter = onRecenter,
                        onScrollStripDelta = onScrollStripDelta,
                        onRequestGlassesImuPermission = onRequestGlassesImuPermission,
                    )
                }
            }
        }
    }

    if (showConnectionSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConnectionSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SurfaceDark,
        ) {
            ConnectionSetupSheet(
                state = state,
                onConnect = onConnectDaemon,
                onRebindExternal = onRebindExternalDisplay,
                onStartNotificationPairing = onStartNotificationPairing,
                onPairManuallyAndStart = onPairManuallyAndStart,
                onStartLocalDaemonViaWirelessAdb = onStartLocalDaemonViaWirelessAdb,
                onDisconnect = onDisconnectDaemon,
                onOpenAccessibility = onOpenAccessibilitySettings,
                onOpenDeveloperSettings = onOpenDeveloperSettings,
                onOpenUsbDebuggingSettings = onOpenUsbDebuggingSettings,
                onOpenAboutPhoneSettings = onOpenAboutPhoneSettings,
                onCopyCommand = onCopyAdbCommand,
            )
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SurfaceDark,
        ) {
            SettingsBottomSheet(
                settings = state.settings,
                glassesImuState = state.glassesImuState,
                onRequestGlassesImuPermission = onRequestGlassesImuPermission,
                onUpdate = onUpdateSettings,
            )
        }
    }
}

@Composable
private fun AccessibilityConflictBanner(
    services: List<String>,
    onOpenSettings: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpenSettings),
        color = AmberWarn.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = AmberWarn,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.a11y_conflict_title, services.joinToString(", ")),
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.a11y_conflict_subtitle),
                    color = AmberWarn,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun LandscapeControlRail(
    state: DeskPadUiState,
    onOpenConnection: () -> Unit,
    onSwitchToAirMouse: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onToggleDim: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val dotColor = when (val ds = state.driverState) {
        is DriverState.Ready -> if (ds.nativeSystemCursor) EmeraldOk else AmberWarn
        is DriverState.Connecting -> CyanAccent
        is DriverState.Error -> RoseError
        DriverState.Disconnected -> TextSecondary
    }

    Column(
        modifier = Modifier
            .width(52.dp)
            .fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(
            onClick = onOpenConnection,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceDark)
                .border(1.dp, SurfaceOutline, RoundedCornerShape(14.dp)),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }

        if (state.hasGyroscope) {
            IconButton(
                onClick = onSwitchToAirMouse,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceDark)
                    .border(1.dp, SurfaceOutline, RoundedCornerShape(14.dp)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sensors,
                    contentDescription = stringResource(R.string.cd_switch_air_mouse),
                    tint = TextSecondary,
                )
            }
        }

        IconButton(
            onClick = onToggleKeyboard,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (state.isRemoteKeyboardOpen) CyanMuted else SurfaceDark)
                .border(
                    1.dp,
                    if (state.isRemoteKeyboardOpen) CyanAccent else SurfaceOutline,
                    RoundedCornerShape(14.dp),
                ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Keyboard,
                contentDescription = stringResource(R.string.cd_remote_keyboard),
                tint = if (state.isRemoteKeyboardOpen) CyanAccent else TextSecondary,
            )
        }

        IconButton(
            onClick = onToggleLandscape,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(CyanMuted)
                .border(1.dp, CyanAccent, RoundedCornerShape(14.dp)),
        ) {
            Icon(
                imageVector = Icons.Rounded.ScreenRotation,
                contentDescription = stringResource(R.string.cd_return_portrait),
                tint = CyanAccent,
            )
        }

        Spacer(Modifier.weight(1f))

        IconButton(
            onClick = onToggleDim,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceDark)
                .border(1.dp, SurfaceOutline, RoundedCornerShape(14.dp)),
        ) {
            Icon(
                imageVector = Icons.Rounded.Brightness2,
                contentDescription = stringResource(R.string.cd_oled_dim),
                tint = TextSecondary,
            )
        }

        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceDark)
                .border(1.dp, SurfaceOutline, RoundedCornerShape(14.dp)),
        ) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = stringResource(R.string.cd_settings),
                tint = TextSecondary,
            )
        }
    }
}

@Composable
private fun TopStatusHeader(
    state: DeskPadUiState,
    onOpenConnection: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onToggleLandscape: () -> Unit,
    onToggleDim: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val (dotColor, statusLabel) = when (val ds = state.driverState) {
        is DriverState.Ready -> {
            val c = if (ds.nativeSystemCursor) EmeraldOk else AmberWarn
            val label = when {
                state.boundToExternalDisplay -> stringResource(R.string.status_bound_external)
                else -> stringResource(R.string.status_system_cursor)
            }
            c to label
        }
        is DriverState.Connecting -> CyanAccent to stringResource(R.string.status_connecting)
        is DriverState.Error -> RoseError to stringResource(R.string.status_setup_cursor)
        DriverState.Disconnected -> TextSecondary to stringResource(R.string.status_disconnected)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Row 1: full-width connection & external display status bar
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenConnection),
            color = SurfaceDark,
            border = BorderStroke(1.dp, SurfaceOutline),
            shape = RoundedCornerShape(14.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = statusLabel,
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val displaySub = state.externalDisplay?.let {
                        "${it.name} • ${it.width}×${it.height}"
                    } ?: stringResource(R.string.status_no_external_display)
                    Text(
                        text = displaySub,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = stringResource(R.string.cd_connection),
                    tint = CyanAccent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Row 2: spacious quick-action toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.controlMode == ControlMode.TOUCHPAD) {
                HeaderActionButton(
                    icon = Icons.Rounded.ScreenRotation,
                    label = stringResource(R.string.action_rotate),
                    active = state.isLandscapeRequested,
                    onClick = onToggleLandscape,
                    modifier = Modifier.weight(1f),
                )
            }
            HeaderActionButton(
                icon = Icons.Rounded.Keyboard,
                label = stringResource(R.string.action_type),
                active = state.isRemoteKeyboardOpen,
                onClick = onToggleKeyboard,
                modifier = Modifier.weight(1f),
            )
            HeaderActionButton(
                icon = Icons.Rounded.Brightness2,
                label = stringResource(R.string.action_oled),
                active = false,
                onClick = onToggleDim,
                modifier = Modifier.weight(1f),
            )
            HeaderActionButton(
                icon = Icons.Rounded.Settings,
                label = stringResource(R.string.action_settings_short),
                active = false,
                onClick = onOpenSettings,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HeaderActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = if (active) CyanMuted else SurfaceDark,
        border = BorderStroke(1.dp, if (active) CyanAccent else SurfaceOutline),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) CyanAccent else TextSecondary,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                color = if (active) CyanAccent else TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RemoteKeyboardBar(
    onSendText: (String, Boolean) -> Unit,
    onSendKey: (Int) -> Unit,
    onHideExternalKeyboard: () -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Surface(
        color = SurfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester),
                    placeholder = {
                        Text(
                            stringResource(R.string.remote_kb_placeholder),
                            color = TextSecondary,
                            fontSize = 13.sp,
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            onSendText(text, true)
                            text = ""
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = SurfaceOutline,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = CyanAccent,
                    ),
                )

                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = TextSecondary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = { onSendKey(KeyEvent.KEYCODE_DEL) },
                    modifier = Modifier.height(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Backspace,
                        contentDescription = stringResource(R.string.cd_backspace),
                        modifier = Modifier.size(16.dp),
                    )
                }

                OutlinedButton(
                    onClick = onHideExternalKeyboard,
                    modifier = Modifier.height(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardHide,
                        contentDescription = stringResource(R.string.cd_hide_external_keyboard),
                        modifier = Modifier.size(16.dp),
                    )
                }

                OutlinedButton(
                    onClick = {
                        onSendText(text, false)
                        text = ""
                    },
                    enabled = text.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.remote_kb_paste), fontSize = 12.sp)
                }

                Button(
                    onClick = {
                        onSendText(text, true)
                        text = ""
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardReturn,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.remote_kb_send), fontSize = 12.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSwitcherBar(
    selected: ControlMode,
    hasGyro: Boolean,
    onSelect: (ControlMode) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth(),
    ) {
        SegmentedButton(
            selected = selected == ControlMode.TOUCHPAD,
            onClick = { onSelect(ControlMode.TOUCHPAD) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            colors = SegmentedButtonDefaults.colors(
                activeContainerColor = CyanMuted,
                activeContentColor = TextPrimary,
                inactiveContainerColor = SurfaceDark,
                inactiveContentColor = TextSecondary,
                activeBorderColor = CyanAccent,
                inactiveBorderColor = SurfaceOutline,
            ),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.TouchApp,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
        ) {
            Text(stringResource(R.string.mode_touchpad), fontWeight = FontWeight.Medium)
        }

        SegmentedButton(
            selected = selected == ControlMode.AIR_MOUSE,
            onClick = { onSelect(ControlMode.AIR_MOUSE) },
            enabled = hasGyro,
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            colors = SegmentedButtonDefaults.colors(
                activeContainerColor = CyanMuted,
                activeContentColor = TextPrimary,
                inactiveContainerColor = SurfaceDark,
                inactiveContentColor = TextSecondary,
                activeBorderColor = CyanAccent,
                inactiveBorderColor = SurfaceOutline,
            ),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Sensors,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
        ) {
            Text(stringResource(R.string.mode_air_mouse), fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun TouchpadSurface(
    isDragging: Boolean,
    onTouchpadFrame: (List<TouchpadGestureEngine.TouchPoint>) -> Unit,
    onTouchpadCancel: () -> Unit,
) {
    val borderColor by animateColorAsState(
        targetValue = if (isDragging) CyanAccent else SurfaceOutline,
        label = "touchpadBorder",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(22.dp))
            .background(SurfaceDark)
            .border(if (isDragging) 2.dp else 1.dp, borderColor, RoundedCornerShape(22.dp)),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TouchpadView(ctx).apply {
                    onTouchFrame = onTouchpadFrame
                    onTouchCancel = onTouchpadCancel
                }
            },
            update = { view ->
                view.onTouchFrame = onTouchpadFrame
                view.onTouchCancel = onTouchpadCancel
            },
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp),
        ) {
            if (isDragging) {
                Text(
                    text = stringResource(R.string.touchpad_drag_active),
                    color = CyanAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            } else {
                Text(
                    text = stringResource(R.string.touchpad_hint),
                    color = TextSecondary.copy(alpha = 0.6f),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun AirMouseSurface(
    state: DeskPadUiState,
    gyroPreviewFlow: StateFlow<Pair<Float, Float>>,
    onTriggerClick: () -> Unit,
    onTriggerHeld: (Boolean) -> Unit,
    onRightClick: () -> Unit,
    onClutchChanged: (Boolean) -> Unit,
    onRecenter: () -> Unit,
    onScrollStripDelta: (Float) -> Unit,
    onRequestGlassesImuPermission: () -> Unit,
) {
    val borderColor by animateColorAsState(
        targetValue = when {
            state.isClutched -> AmberWarn
            state.isAnyDragActive -> CyanAccent
            else -> SurfaceOutline
        },
        label = "airBorder",
    )

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.settings.airMouseScrollLeft) {
                ScrollStrip(
                    modifier = Modifier
                        .width(42.dp)
                        .fillMaxHeight(),
                    onScrollDelta = onScrollStripDelta,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (state.isAirTriggerHeld) CyanMuted.copy(alpha = 0.55f) else SurfaceDark)
                    .border(
                        if (state.isAnyDragActive || state.isClutched) 2.dp else 1.dp,
                        borderColor,
                        RoundedCornerShape(22.dp),
                    )
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            // requireUnconsumed = true so tapping clickable child overlays (e.g. IMU Allow pill)
                            // never fires a stray Left-Click / drag on the external display.
                            val down = awaitFirstDown(requireUnconsumed = true)
                            if (down.type != PointerType.Touch) return@awaitEachGesture
                            down.consume()

                            var leftHeld = false
                            var twoFingerRightClick = false
                            var releasedDuringWindow = false

                            // Brief 40ms multi-touch disambiguation window so a 2-finger tap
                            // triggers a pure Right-Click without first firing an accidental Left-Click.
                            withTimeoutOrNull(40L) {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touchChanges = event.changes.filter { it.type == PointerType.Touch }
                                    if (touchChanges.isEmpty()) continue
                                    touchChanges.forEach { it.consume() }
                                    val pressedCount = touchChanges.count { it.pressed }
                                    if (pressedCount >= 2) {
                                        twoFingerRightClick = true
                                        onRightClick()
                                        return@withTimeoutOrNull
                                    }
                                    if (pressedCount == 0) {
                                        releasedDuringWindow = true
                                        onTriggerClick()
                                        return@withTimeoutOrNull
                                    }
                                }
                            }

                            if (releasedDuringWindow) return@awaitEachGesture

                            if (!twoFingerRightClick) {
                                leftHeld = true
                                onTriggerHeld(true)
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touchChanges = event.changes.filter { it.type == PointerType.Touch }
                                    if (touchChanges.isEmpty()) continue
                                    touchChanges.forEach { it.consume() }
                                    val pressedCount = touchChanges.count { it.pressed }
                                    if (pressedCount >= 2 && !twoFingerRightClick) {
                                        twoFingerRightClick = true
                                        if (leftHeld) {
                                            leftHeld = false
                                            onTriggerHeld(false)
                                        }
                                        onRightClick()
                                    }
                                    if (pressedCount == 0) {
                                        break
                                    }
                                }
                            } finally {
                                if (leftHeld) {
                                    onTriggerHeld(false)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                AirMouseReticleCanvas(
                    gyroPreviewFlow = gyroPreviewFlow,
                    isClutched = state.isClutched,
                    modifier = Modifier.fillMaxSize(),
                )

                if (state.settings.airMouseGlassesCompensation && state.glassesImuState !is GlassesImuState.NotDetected) {
                    val (pillText, pillColor, clickable) = when (val imu = state.glassesImuState) {
                        is GlassesImuState.Active -> Triple(
                            stringResource(R.string.air_imu_active, imu.glassesName),
                            EmeraldOk,
                            false,
                        )
                        is GlassesImuState.PermissionRequired -> Triple(
                            stringResource(R.string.air_imu_allow, imu.glassesName),
                            CyanAccent,
                            true,
                        )
                        is GlassesImuState.Error -> Triple(
                            stringResource(R.string.air_imu_retry, imu.glassesName),
                            AmberWarn,
                            true,
                        )
                        GlassesImuState.NotDetected -> Triple("", TextSecondary, false)
                    }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (clickable) Modifier.clickable(onClick = onRequestGlassesImuPermission)
                                else Modifier
                            ),
                        color = VoidBlack.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, pillColor.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = pillText,
                            color = pillColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = when {
                            state.isClutched -> stringResource(R.string.air_status_clutched)
                            state.isAirTriggerHeld -> stringResource(R.string.air_status_dragging)
                            else -> stringResource(R.string.air_status_idle)
                        },
                        color = if (state.isAirTriggerHeld) CyanAccent else TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.air_hint),
                        color = TextSecondary.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                    )
                }
            }

            if (!state.settings.airMouseScrollLeft) {
                ScrollStrip(
                    modifier = Modifier
                        .width(42.dp)
                        .fillMaxHeight(),
                    onScrollDelta = onScrollStripDelta,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1.4f)
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (state.isClutched) AmberWarn.copy(alpha = 0.22f) else SurfaceElevated)
                    .border(
                        1.dp,
                        if (state.isClutched) AmberWarn else SurfaceOutline,
                        RoundedCornerShape(14.dp),
                    )
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            if (down.type != PointerType.Touch) return@awaitEachGesture
                            down.consume()
                            onClutchChanged(true)
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touchChanges = event.changes.filter { it.type == PointerType.Touch }
                                    if (touchChanges.isEmpty()) continue
                                    touchChanges.forEach { it.consume() }
                                    if (touchChanges.none { it.pressed }) {
                                        break
                                    }
                                }
                            } finally {
                                onClutchChanged(false)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PanTool,
                        contentDescription = null,
                        tint = if (state.isClutched) AmberWarn else TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.air_pause_hold),
                        color = if (state.isClutched) AmberWarn else TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            FilledTonalButton(
                onClick = onRecenter,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = SurfaceElevated,
                    contentColor = TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CenterFocusStrong,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.air_center), fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun AirMouseReticleCanvas(
    gyroPreviewFlow: StateFlow<Pair<Float, Float>>,
    isClutched: Boolean,
    modifier: Modifier = Modifier,
) {
    val preview by gyroPreviewFlow.collectAsState()
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = minOf(size.width, size.height) * 0.30f
        drawCircle(
            color = SurfaceOutline.copy(alpha = 0.55f),
            radius = maxRadius,
            center = center,
            style = Stroke(width = 1.5.dp.toPx()),
        )
        drawCircle(
            color = SurfaceOutline.copy(alpha = 0.35f),
            radius = maxRadius * 0.5f,
            center = center,
            style = Stroke(width = 1.dp.toPx()),
        )
        val dotPos = Offset(
            x = center.x + preview.first * maxRadius * 0.85f,
            y = center.y + preview.second * maxRadius * 0.85f,
        )
        val dotColor = if (isClutched) AmberWarn else CyanAccent
        drawCircle(
            color = dotColor.copy(alpha = 0.25f),
            radius = 22.dp.toPx(),
            center = dotPos,
        )
        drawCircle(
            color = dotColor,
            radius = 7.dp.toPx(),
            center = dotPos,
        )
    }
}

@Composable
private fun ScrollStrip(
    modifier: Modifier,
    onScrollDelta: (Float) -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(SurfaceDark)
            .border(1.dp, SurfaceOutline, RoundedCornerShape(16.dp))
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dragAmount ->
                    if (change.type != PointerType.Touch) return@detectVerticalDragGestures
                    change.consume()
                    onScrollDelta(dragAmount)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.UnfoldMore,
            contentDescription = stringResource(R.string.cd_scroll),
            tint = TextSecondary.copy(alpha = 0.6f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun OledDimSurface(
    state: DeskPadUiState,
    onTouchpadFrame: (List<TouchpadGestureEngine.TouchPoint>) -> Unit,
    onTouchpadCancel: () -> Unit,
    onAirTriggerClick: () -> Unit,
    onAirTriggerHeld: (Boolean) -> Unit,
    onAirRightClick: () -> Unit,
    onScrollStripDelta: (Float) -> Unit,
    onExitDim: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (state.controlMode == ControlMode.TOUCHPAD) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TouchpadView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        onTouchFrame = onTouchpadFrame
                        onTouchCancel = onTouchpadCancel
                    }
                },
                update = { view ->
                    view.onTouchFrame = onTouchpadFrame
                    view.onTouchCancel = onTouchpadCancel
                },
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            if (down.type != PointerType.Touch) return@awaitEachGesture
                            down.consume()

                            var leftHeld = false
                            var twoFingerRightClick = false
                            var releasedDuringWindow = false

                            withTimeoutOrNull(40L) {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touchChanges = event.changes.filter { it.type == PointerType.Touch }
                                    if (touchChanges.isEmpty()) continue
                                    touchChanges.forEach { it.consume() }
                                    val pressedCount = touchChanges.count { it.pressed }
                                    if (pressedCount >= 2) {
                                        twoFingerRightClick = true
                                        onAirRightClick()
                                        return@withTimeoutOrNull
                                    }
                                    if (pressedCount == 0) {
                                        releasedDuringWindow = true
                                        onAirTriggerClick()
                                        return@withTimeoutOrNull
                                    }
                                }
                            }

                            if (releasedDuringWindow) return@awaitEachGesture

                            if (!twoFingerRightClick) {
                                leftHeld = true
                                onAirTriggerHeld(true)
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val touchChanges = event.changes.filter { it.type == PointerType.Touch }
                                    if (touchChanges.isEmpty()) continue
                                    touchChanges.forEach { it.consume() }
                                    val pressedCount = touchChanges.count { it.pressed }
                                    if (pressedCount >= 2 && !twoFingerRightClick) {
                                        twoFingerRightClick = true
                                        if (leftHeld) {
                                            leftHeld = false
                                            onAirTriggerHeld(false)
                                        }
                                        onAirRightClick()
                                    }
                                    if (pressedCount == 0) break
                                }
                            } finally {
                                if (leftHeld) {
                                    onAirTriggerHeld(false)
                                }
                            }
                        }
                    },
            )
        }

        // Compact dim "← Back" pill placed in TopStart by default.
        // Reactively moves to TopEnd whenever WindowInsets.displayCutout reports a camera/notch
        // obstructing the top-left corner or left edge (including 180° landscape flips).
        val view = LocalView.current
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val displayCutoutInsets = WindowInsets.displayCutout
        val cutoutLeftPx = displayCutoutInsets.getLeft(density, layoutDirection)
        val cutoutTopPx = displayCutoutInsets.getTop(density)
        val cutoutRightPx = displayCutoutInsets.getRight(density, layoutDirection)
        val displayRotation = view.display?.rotation ?: 0
        val topLeftBlockedByCutout = remember(
            cutoutLeftPx,
            cutoutTopPx,
            cutoutRightPx,
            displayRotation,
            view.width,
            view.height,
        ) {
            if (cutoutLeftPx > 0) return@remember true
            val cutout = view.rootWindowInsets?.displayCutout ?: return@remember false
            val zoneW = with(density) { 150.dp.toPx() }.toInt()
            val zoneH = with(density) { 88.dp.toPx() }.toInt()
            val topLeftZone = android.graphics.Rect(0, 0, zoneW, zoneH)
            cutout.boundingRects.any { rect -> android.graphics.Rect.intersects(topLeftZone, rect) }
        }

        // Subtle OLED burn-in protection: smoothly shift the button by a few dp every 45s
        // along an 8-point loop so no static pixels stay lit in the same position for long sessions.
        val shiftSteps = remember {
            listOf(
                0.dp to 0.dp,
                4.dp to 0.dp,
                6.dp to 4.dp,
                4.dp to 8.dp,
                0.dp to 8.dp,
                (-4).dp to 6.dp,
                (-4).dp to 2.dp,
                0.dp to (-2).dp,
            )
        }
        var shiftIndex by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(45_000L)
                shiftIndex = (shiftIndex + 1) % shiftSteps.size
            }
        }
        val (shiftX, shiftY) = shiftSteps[shiftIndex]

        Surface(
            modifier = Modifier
                .align(if (topLeftBlockedByCutout) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft)
                .displayCutoutPadding()
                .padding(top = 12.dp, start = 14.dp, end = 14.dp)
                .offset(x = shiftX, y = shiftY)
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onExitDim),
            color = Color(0xFF0A0D13),
            border = BorderStroke(1.dp, Color(0xFF1A2230)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_exit_oled),
                    tint = Color(0xFF56657A),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.action_back),
                    color = Color(0xFF56657A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (state.controlMode == ControlMode.AIR_MOUSE) {
            Box(
                modifier = Modifier
                    .align(if (state.settings.airMouseScrollLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .width(40.dp)
                    .fillMaxHeight(0.6f)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures { change, dragAmount ->
                            if (change.type != PointerType.Touch) return@detectVerticalDragGestures
                            change.consume()
                            onScrollStripDelta(dragAmount)
                        }
                    },
            )
        }
    }
}

@Composable
private fun ConnectionSetupSheet(
    state: DeskPadUiState,
    onConnect: () -> Unit,
    onRebindExternal: () -> Unit,
    onStartNotificationPairing: () -> Unit,
    onPairManuallyAndStart: (String, Int, String) -> Unit,
    onStartLocalDaemonViaWirelessAdb: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenDeveloperSettings: () -> Unit,
    onOpenUsbDebuggingSettings: () -> Unit,
    onOpenAboutPhoneSettings: () -> Unit,
    onCopyCommand: (String) -> Unit,
) {
    var showAdvancedManual by remember { mutableStateOf(false) }
    var manualHost by remember { mutableStateOf("127.0.0.1") }
    var manualPort by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }

    val isDaemonReady = state.driverState is DriverState.Ready
    val isAdbBusy = state.driverState is DriverState.Connecting ||
        state.wirelessPairingState is WirelessPairingState.PairingInProgress ||
        state.wirelessPairingState is WirelessPairingState.LaunchingDaemon

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.setup_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )

        if (state.conflictingAccessibilityServices.isNotEmpty()) {
            AccessibilityConflictBanner(
                services = state.conflictingAccessibilityServices,
                onOpenSettings = onOpenAccessibility,
            )
        }

        BackendCard(
            title = stringResource(R.string.setup_driver_title),
            subtitle = when {
                state.boundToExternalDisplay -> stringResource(R.string.setup_driver_sub_bound)
                isDaemonReady -> stringResource(R.string.setup_driver_sub_ready)
                else -> stringResource(R.string.setup_driver_sub_idle)
            },
            badge = when {
                state.boundToExternalDisplay -> stringResource(R.string.setup_badge_bound)
                isDaemonReady -> stringResource(R.string.setup_badge_ready)
                else -> stringResource(R.string.setup_badge_stopped)
            },
            badgeColor = if (isDaemonReady) EmeraldOk else CyanAccent,
            isActive = isDaemonReady,
        ) {
            val pairingStatusText = when (val ps = state.wirelessPairingState) {
                WirelessPairingState.Idle -> null
                WirelessPairingState.SearchingPairingService -> stringResource(R.string.pairing_searching)
                is WirelessPairingState.PairingServiceFound -> stringResource(R.string.pairing_found, ps.port)
                WirelessPairingState.PairingInProgress -> stringResource(R.string.pairing_in_progress)
                WirelessPairingState.WaitingForWirelessDebugging -> stringResource(R.string.pairing_waiting_wireless)
                WirelessPairingState.LaunchingDaemon -> stringResource(R.string.pairing_launching)
                is WirelessPairingState.Success -> ps.message
                is WirelessPairingState.Error -> ps.message
            }
            val pairingStatusColor = when (state.wirelessPairingState) {
                is WirelessPairingState.Error -> RoseError
                is WirelessPairingState.Success -> EmeraldOk
                else -> CyanAccent
            }

            // Live 3-step checklist so users always see exact state (USB Debugging, Pairing, Driver)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val usbOn = state.isUsbDebuggingEnabled == true
                val usbOff = state.isUsbDebuggingEnabled == false
                SetupChecklistRow(
                    title = stringResource(R.string.checklist_usb_title),
                    subtitle = when (state.isUsbDebuggingEnabled) {
                        true -> stringResource(R.string.checklist_usb_on)
                        false -> stringResource(R.string.checklist_usb_off)
                        null -> stringResource(R.string.checklist_usb_unknown)
                    },
                    status = when {
                        usbOn -> ChecklistStatus.DONE
                        usbOff -> ChecklistStatus.WARN
                        isDaemonReady -> ChecklistStatus.INFO
                        else -> ChecklistStatus.PENDING
                    },
                    stepNumber = "1",
                    onClick = if (!usbOn) onOpenUsbDebuggingSettings else null,
                )

                val paired = state.hasPairedOnce || isDaemonReady
                SetupChecklistRow(
                    title = stringResource(R.string.checklist_pair_title),
                    subtitle = if (paired) {
                        stringResource(R.string.checklist_pair_done)
                    } else {
                        stringResource(R.string.checklist_pair_needed)
                    },
                    status = if (paired) ChecklistStatus.DONE else ChecklistStatus.PENDING,
                    stepNumber = "2",
                    onClick = if (!paired && !isAdbBusy) onStartNotificationPairing else null,
                    trailingActionLabel = if (paired && !isAdbBusy) stringResource(R.string.checklist_pair_redo) else null,
                    onTrailingAction = if (paired && !isAdbBusy) onStartNotificationPairing else null,
                )

                val waitingWireless = state.wirelessPairingState is WirelessPairingState.WaitingForWirelessDebugging
                SetupChecklistRow(
                    title = stringResource(R.string.checklist_driver_title),
                    subtitle = when {
                        isDaemonReady -> stringResource(R.string.checklist_driver_active)
                        isAdbBusy -> stringResource(R.string.checklist_driver_starting)
                        waitingWireless -> stringResource(R.string.checklist_driver_waiting)
                        !paired -> stringResource(R.string.checklist_driver_needs_pair)
                        else -> stringResource(R.string.checklist_driver_stopped)
                    },
                    status = when {
                        isDaemonReady -> ChecklistStatus.DONE
                        isAdbBusy || waitingWireless -> ChecklistStatus.ACTIVE
                        else -> ChecklistStatus.PENDING
                    },
                    stepNumber = "3",
                    onClick = when {
                        isAdbBusy -> null
                        waitingWireless -> onOpenDeveloperSettings
                        !isDaemonReady && paired -> onStartLocalDaemonViaWirelessAdb
                        else -> null
                    },
                )
            }

            Spacer(Modifier.height(10.dp))

            if (pairingStatusText != null) {
                Surface(
                    color = VoidBlack,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, pairingStatusColor.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = pairingStatusText,
                            color = pairingStatusColor,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                        if (state.wirelessPairingState is WirelessPairingState.WaitingForWirelessDebugging ||
                            state.wirelessPairingState is WirelessPairingState.Error
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onOpenDeveloperSettings,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(stringResource(R.string.setup_btn_dev_options), fontSize = 11.sp)
                                }
                                if (state.wirelessPairingState is WirelessPairingState.Error) {
                                    TextButton(
                                        onClick = onStartNotificationPairing,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            stringResource(R.string.checklist_pair_redo),
                                            fontSize = 11.sp,
                                            color = CyanAccent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val primaryIsPair = !isDaemonReady && !state.hasPairedOnce
                Button(
                    onClick = {
                        when {
                            isDaemonReady -> onRebindExternal()
                            primaryIsPair -> onStartNotificationPairing()
                            else -> onStartLocalDaemonViaWirelessAdb()
                        }
                    },
                    enabled = !isAdbBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = when {
                            isDaemonReady -> Icons.Rounded.DisplaySettings
                            primaryIsPair -> Icons.Rounded.Wifi
                            else -> Icons.Rounded.PlayArrow
                        },
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = when {
                            isDaemonReady -> stringResource(R.string.setup_btn_rebind)
                            primaryIsPair -> stringResource(R.string.setup_btn_pair_start)
                            else -> stringResource(R.string.setup_btn_start)
                        },
                        fontSize = 12.sp,
                    )
                }

                if (!isDaemonReady) {
                    OutlinedButton(
                        onClick = if (primaryIsPair) onStartLocalDaemonViaWirelessAdb else onOpenDeveloperSettings,
                        enabled = !primaryIsPair || !isAdbBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = if (primaryIsPair) Icons.Rounded.PlayArrow else Icons.Rounded.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (primaryIsPair) stringResource(R.string.setup_btn_start)
                            else stringResource(R.string.setup_btn_dev_options),
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.setup_no_dev_options),
                color = CyanAccent,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenAboutPhoneSettings)
                    .padding(vertical = 2.dp),
            )

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showAdvancedManual = !showAdvancedManual }) {
                    Text(
                        if (showAdvancedManual) stringResource(R.string.setup_manual_hide)
                        else stringResource(R.string.setup_manual_show),
                        fontSize = 12.sp,
                        color = CyanAccent,
                    )
                }
                if (!isDaemonReady) {
                    TextButton(onClick = onConnect) {
                        Text(stringResource(R.string.setup_btn_check), fontSize = 12.sp, color = TextSecondary)
                    }
                }
            }

            if (showAdvancedManual) {
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.hasPairedOnce || isDaemonReady) {
                        OutlinedButton(
                            onClick = onStartNotificationPairing,
                            enabled = !isAdbBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.setup_btn_repair), fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text(stringResource(R.string.setup_field_port), fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = manualCode,
                            onValueChange = { manualCode = it.filter { c -> c.isDigit() }.take(6) },
                            label = { Text(stringResource(R.string.setup_field_code), fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1.2f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onOpenDeveloperSettings,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.setup_btn_dev_options), fontSize = 11.sp)
                        }
                        val validManualPort = manualPort.toIntOrNull()?.takeIf { it in 1..65535 }
                        Button(
                            onClick = {
                                val p = validManualPort ?: return@Button
                                onPairManuallyAndStart(manualHost, p, manualCode)
                            },
                            enabled = validManualPort != null && manualCode.length == 6 && !isAdbBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.setup_btn_pair_start), fontSize = 11.sp)
                        }
                    }

                    HorizontalDivider(color = SurfaceOutline)
                    Text(stringResource(R.string.setup_adb_pc_hint), color = TextSecondary, fontSize = 11.sp)
                    Surface(
                        color = VoidBlack,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, SurfaceOutline),
                    ) {
                        Text(
                            text = AdbDaemonCommands.launchCommand,
                            color = CyanAccent,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = { onCopyCommand(AdbDaemonCommands.launchCommand) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.setup_btn_copy_adb), fontSize = 12.sp)
                    }
                }
            }
        }

        Surface(
            color = SurfaceElevated,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, SurfaceOutline),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DisplaySettings,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.setup_external_display_info),
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }

        if (isDaemonReady) {
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.setup_btn_disconnect), color = RoseError)
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

private enum class ChecklistStatus { DONE, INFO, WARN, ACTIVE, PENDING }

@Composable
private fun SetupChecklistRow(
    title: String,
    subtitle: String,
    status: ChecklistStatus,
    stepNumber: String,
    onClick: (() -> Unit)? = null,
    trailingActionLabel: String? = null,
    onTrailingAction: (() -> Unit)? = null,
) {
    val borderColor = when (status) {
        ChecklistStatus.DONE -> EmeraldOk.copy(alpha = 0.25f)
        ChecklistStatus.INFO -> SurfaceOutline
        ChecklistStatus.WARN -> AmberWarn.copy(alpha = 0.55f)
        ChecklistStatus.ACTIVE -> CyanAccent.copy(alpha = 0.5f)
        ChecklistStatus.PENDING -> SurfaceOutline
    }
    val bgColor = when (status) {
        ChecklistStatus.WARN -> AmberWarn.copy(alpha = 0.08f)
        ChecklistStatus.ACTIVE -> CyanAccent.copy(alpha = 0.08f)
        else -> VoidBlack.copy(alpha = 0.55f)
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (status) {
                ChecklistStatus.DONE -> Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = EmeraldOk,
                    modifier = Modifier.size(20.dp),
                )
                ChecklistStatus.INFO -> Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
                ChecklistStatus.WARN -> Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = AmberWarn,
                    modifier = Modifier.size(20.dp),
                )
                ChecklistStatus.ACTIVE, ChecklistStatus.PENDING -> Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(if (status == ChecklistStatus.ACTIVE) CyanAccent.copy(alpha = 0.25f) else CyanMuted),
                    contentAlignment = Alignment.Center,
                ) {
                    @Suppress("DEPRECATION")
                    Text(
                        text = stepNumber,
                        color = CyanAccent,
                        style = TextStyle(
                            fontSize = 11.sp,
                            lineHeight = 11.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    color = if (status == ChecklistStatus.WARN) AmberWarn else TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
            if (trailingActionLabel != null && onTrailingAction != null) {
                TextButton(
                    onClick = onTrailingAction,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(trailingActionLabel, fontSize = 11.sp, color = CyanAccent)
                }
            }
        }
    }
}

@Composable
private fun BackendCard(
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color,
    isActive: Boolean,
    actions: @Composable () -> Unit,
) {
    Surface(
        color = SurfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) badgeColor else SurfaceOutline,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = badgeColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = badge,
                        color = badgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                color = TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(10.dp))
            actions()
        }
    }
}

@Composable
private fun SettingsBottomSheet(
    settings: PointerSettings,
    glassesImuState: GlassesImuState,
    onRequestGlassesImuPermission: () -> Unit,
    onUpdate: ((PointerSettings) -> PointerSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )

        SliderRow(
            label = stringResource(R.string.settings_cursor_scale),
            valueText = String.format(java.util.Locale.US, "%.1fx", settings.cursorScale),
            value = settings.cursorScale,
            range = 1.0f..2.5f,
            onValueChange = { v -> onUpdate { it.copy(cursorScale = v) } },
        )

        SliderRow(
            label = stringResource(R.string.settings_touchpad_sensitivity),
            valueText = String.format(java.util.Locale.US, "%.2fx", settings.touchpadSensitivity),
            value = settings.touchpadSensitivity,
            range = 0.2f..2.5f,
            onValueChange = { v -> onUpdate { it.copy(touchpadSensitivity = v) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_touchpad_accel),
            checked = settings.touchpadAcceleration,
            onCheckedChange = { c -> onUpdate { it.copy(touchpadAcceleration = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_tap_to_click),
            checked = settings.tapToClick,
            onCheckedChange = { c -> onUpdate { it.copy(tapToClick = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_double_tap_drag),
            checked = settings.doubleTapToDrag,
            onCheckedChange = { c -> onUpdate { it.copy(doubleTapToDrag = c) } },
        )

        HorizontalDivider(color = SurfaceOutline)

        SliderRow(
            label = stringResource(R.string.settings_air_sensitivity),
            valueText = String.format(java.util.Locale.US, "%.1fx", settings.airMouseSensitivity),
            value = settings.airMouseSensitivity,
            range = 0.5f..4.0f,
            onValueChange = { v -> onUpdate { it.copy(airMouseSensitivity = v) } },
        )

        SliderRow(
            label = stringResource(R.string.settings_air_deadzone),
            valueText = stringResource(R.string.settings_air_deadzone_unit, (settings.airMouseDeadzone * 1000).roundToInt()),
            value = settings.airMouseDeadzone,
            range = 0.0f..0.06f,
            onValueChange = { v -> onUpdate { it.copy(airMouseDeadzone = v) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_air_roll),
            checked = settings.airMouseRollCompensation,
            onCheckedChange = { c -> onUpdate { it.copy(airMouseRollCompensation = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_air_glasses_comp),
            checked = settings.airMouseGlassesCompensation,
            onCheckedChange = { c -> onUpdate { it.copy(airMouseGlassesCompensation = c) } },
        )

        if (settings.airMouseGlassesCompensation) {
            val (imuStatusText, imuColor, showGrantButton) = when (glassesImuState) {
                is GlassesImuState.Active -> Triple(
                    stringResource(R.string.settings_imu_active, glassesImuState.glassesName),
                    EmeraldOk,
                    false,
                )
                is GlassesImuState.PermissionRequired -> Triple(
                    stringResource(R.string.settings_imu_perm_needed, glassesImuState.glassesName),
                    CyanAccent,
                    true,
                )
                is GlassesImuState.Error -> Triple(
                    "${glassesImuState.glassesName}: ${glassesImuState.message}",
                    AmberWarn,
                    true,
                )
                GlassesImuState.NotDetected -> Triple(
                    stringResource(R.string.settings_imu_supported_hint),
                    TextSecondary,
                    false,
                )
            }
            Surface(
                color = SurfaceElevated,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, imuColor.copy(alpha = 0.4f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = imuStatusText,
                        color = imuColor,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                    if (showGrantButton) {
                        OutlinedButton(
                            onClick = onRequestGlassesImuPermission,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.settings_imu_btn_allow), fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        SwitchRow(
            label = stringResource(R.string.settings_air_scroll_left),
            checked = settings.airMouseScrollLeft,
            onCheckedChange = { c -> onUpdate { it.copy(airMouseScrollLeft = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_air_invert_y),
            checked = settings.airMouseInvertY,
            onCheckedChange = { c -> onUpdate { it.copy(airMouseInvertY = c) } },
        )

        HorizontalDivider(color = SurfaceOutline)

        SliderRow(
            label = stringResource(R.string.settings_scroll_speed),
            valueText = String.format(java.util.Locale.US, "%.1fx", settings.scrollSpeed),
            value = settings.scrollSpeed,
            range = 0.3f..3.0f,
            onValueChange = { v -> onUpdate { it.copy(scrollSpeed = v) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_natural_scroll),
            checked = settings.naturalScroll,
            onCheckedChange = { c -> onUpdate { it.copy(naturalScroll = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_auto_launch),
            checked = settings.autoLaunchOnConnect,
            onCheckedChange = { c -> onUpdate { it.copy(autoLaunchOnConnect = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_haptic),
            checked = settings.hapticFeedback,
            onCheckedChange = { c -> onUpdate { it.copy(hapticFeedback = c) } },
        )

        SwitchRow(
            label = stringResource(R.string.settings_keep_screen_on),
            checked = settings.keepScreenOn,
            onCheckedChange = { c -> onUpdate { it.copy(keepScreenOn = c) } },
        )

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = TextPrimary, fontSize = 13.sp)
            Text(valueText, color = CyanAccent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = CyanAccent,
                activeTrackColor = CyanAccent,
                inactiveTrackColor = SurfaceOutline,
            ),
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = TextPrimary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 915)
@Composable
fun TouchpadModePreview() {
    DeskPadTheme {
        DeskPadScreen(
            state = DeskPadUiState(
                controlMode = ControlMode.TOUCHPAD,
                boundToExternalDisplay = true,
                driverState = DriverState.Ready("UHID • Bound to external display", true),
                externalDisplay = ExternalDisplayInfo(2, "External Display", 1920, 1080, 60f, true),
            ),
            gyroPreviewFlow = remember { MutableStateFlow(0f to 0f) },
            onSelectMode = {},
            onTouchpadFrame = {},
            onAirTriggerClick = {},
            onAirTriggerHeld = {},
            onAirRightClick = {},
            onClutchChanged = {},
            onRecenter = {},
            onScrollStripDelta = {},
            onToggleLandscape = {},
            onSetOledDimmed = {},
            onSetRemoteKeyboardOpen = {},
            onSendTextToExternal = { _, _ -> },
            onSendExternalKey = {},
            onHideExternalKeyboard = {},
            onConnectDaemon = {},
            onRebindExternalDisplay = {},
            onStartNotificationPairing = {},
            onPairManuallyAndStart = { _, _, _ -> },
            onStartLocalDaemonViaWirelessAdb = {},
            onDisconnectDaemon = {},
            onOpenAccessibilitySettings = {},
            onOpenDeveloperSettings = {},
            onOpenUsbDebuggingSettings = {},
            onOpenAboutPhoneSettings = {},
            onRequestGlassesImuPermission = {},
            onCopyAdbCommand = {},
            onUpdateSettings = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 915)
@Composable
fun AirMouseModePreview() {
    DeskPadTheme {
        DeskPadScreen(
            state = DeskPadUiState(
                controlMode = ControlMode.AIR_MOUSE,
                boundToExternalDisplay = true,
                driverState = DriverState.Ready("UHID • Bound to external display", true),
                externalDisplay = ExternalDisplayInfo(2, "External Display", 1920, 1080, 60f, true),
            ),
            gyroPreviewFlow = remember { MutableStateFlow(0.25f to -0.18f) },
            onSelectMode = {},
            onTouchpadFrame = {},
            onAirTriggerClick = {},
            onAirTriggerHeld = {},
            onAirRightClick = {},
            onClutchChanged = {},
            onRecenter = {},
            onScrollStripDelta = {},
            onToggleLandscape = {},
            onSetOledDimmed = {},
            onSetRemoteKeyboardOpen = {},
            onSendTextToExternal = { _, _ -> },
            onSendExternalKey = {},
            onHideExternalKeyboard = {},
            onConnectDaemon = {},
            onRebindExternalDisplay = {},
            onStartNotificationPairing = {},
            onPairManuallyAndStart = { _, _, _ -> },
            onStartLocalDaemonViaWirelessAdb = {},
            onDisconnectDaemon = {},
            onOpenAccessibilitySettings = {},
            onOpenDeveloperSettings = {},
            onOpenUsbDebuggingSettings = {},
            onOpenAboutPhoneSettings = {},
            onRequestGlassesImuPermission = {},
            onCopyAdbCommand = {},
            onUpdateSettings = {},
        )
    }
}
