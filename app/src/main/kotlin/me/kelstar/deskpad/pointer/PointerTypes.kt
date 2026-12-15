package me.kelstar.deskpad.pointer

import kotlinx.coroutines.flow.StateFlow

enum class MouseButton(val hidMask: Int) {
    LEFT(0x01),
    RIGHT(0x02),
    MIDDLE(0x04),
}

enum class ControlMode {
    TOUCHPAD,
    AIR_MOUSE,
}

sealed interface DriverState {
    data object Disconnected : DriverState
    data object Connecting : DriverState
    data class Ready(val detail: String, val nativeSystemCursor: Boolean) : DriverState
    data class Error(val message: String) : DriverState
}

data class ExternalDisplayInfo(
    val displayId: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
    val isExternal: Boolean,
)

data class PointerSettings(
    val touchpadSensitivity: Float = 0.75f,
    val touchpadAcceleration: Boolean = true,
    val cursorScale: Float = 1.5f,
    val airMouseSensitivity: Float = 1.8f,
    val airMouseDeadzone: Float = 0.015f,
    val airMouseInvertY: Boolean = false,
    val airMouseRollCompensation: Boolean = true,
    val airMouseGlassesCompensation: Boolean = true,
    val airMouseScrollLeft: Boolean = false,
    val autoLaunchOnConnect: Boolean = true,
    val scrollSpeed: Float = 1.0f,
    val naturalScroll: Boolean = true,
    val tapToClick: Boolean = true,
    val doubleTapToDrag: Boolean = true,
    val hapticFeedback: Boolean = true,
    val keepScreenOn: Boolean = true,
)

interface PointerDriver {
    val state: StateFlow<DriverState>

    suspend fun connect(): Result<Unit>
    fun disconnect()

    fun moveBy(dx: Float, dy: Float)
    fun setButton(button: MouseButton, pressed: Boolean)
    fun click(button: MouseButton)
    fun scroll(vertical: Float, horizontal: Float = 0f)
    fun recenter()
}
