package me.kelstar.deskpad.settings

import android.content.Context
import me.kelstar.deskpad.pointer.PointerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<PointerSettings> = _settings.asStateFlow()

    fun update(transform: (PointerSettings) -> PointerSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        save(next)
    }

    private fun load(): PointerSettings {
        val schemaVersion = prefs.getInt(KEY_SCHEMA_VERSION, 1)
        val rawTpSens = prefs.getFloat(KEY_TP_SENS, 0.75f)
        val migratedTpSens = if (schemaVersion < 2 && rawTpSens == 1.6f) 0.75f else rawTpSens
        val rawCursorScale = prefs.getFloat(KEY_CURSOR_SCALE, 1.5f)
        val migratedCursorScale = if (schemaVersion < 3 && rawCursorScale == 1.8f) 1.5f else rawCursorScale
        val loaded = PointerSettings(
            touchpadSensitivity = migratedTpSens,
            touchpadAcceleration = prefs.getBoolean(KEY_TP_ACCEL, true),
            cursorScale = migratedCursorScale,
            airMouseSensitivity = prefs.getFloat(KEY_AIR_SENS, 1.8f),
            airMouseDeadzone = prefs.getFloat(KEY_AIR_DZ, 0.015f),
            airMouseInvertY = prefs.getBoolean(KEY_AIR_INV_Y, false),
            airMouseRollCompensation = prefs.getBoolean(KEY_AIR_ROLL, true),
            airMouseGlassesCompensation = prefs.getBoolean(KEY_AIR_GLASSES_COMP, true),
            airMouseScrollLeft = prefs.getBoolean(KEY_AIR_SCROLL_LEFT, false),
            autoLaunchOnConnect = prefs.getBoolean(KEY_AUTO_LAUNCH, true),
            scrollSpeed = prefs.getFloat(KEY_SCROLL_SPEED, 1.0f),
            naturalScroll = prefs.getBoolean(KEY_NATURAL_SCROLL, true),
            tapToClick = prefs.getBoolean(KEY_TAP_CLICK, true),
            doubleTapToDrag = prefs.getBoolean(KEY_DTAP_DRAG, true),
            hapticFeedback = prefs.getBoolean(KEY_HAPTIC, true),
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true),
        )
        if (schemaVersion < 3) {
            save(loaded)
        }
        return loaded
    }

    private fun save(s: PointerSettings) {
        prefs.edit()
            .putInt(KEY_SCHEMA_VERSION, 3)
            .putFloat(KEY_TP_SENS, s.touchpadSensitivity)
            .putBoolean(KEY_TP_ACCEL, s.touchpadAcceleration)
            .putFloat(KEY_CURSOR_SCALE, s.cursorScale)
            .putFloat(KEY_AIR_SENS, s.airMouseSensitivity)
            .putFloat(KEY_AIR_DZ, s.airMouseDeadzone)
            .putBoolean(KEY_AIR_INV_Y, s.airMouseInvertY)
            .putBoolean(KEY_AIR_ROLL, s.airMouseRollCompensation)
            .putBoolean(KEY_AIR_GLASSES_COMP, s.airMouseGlassesCompensation)
            .putBoolean(KEY_AIR_SCROLL_LEFT, s.airMouseScrollLeft)
            .putBoolean(KEY_AUTO_LAUNCH, s.autoLaunchOnConnect)
            .putFloat(KEY_SCROLL_SPEED, s.scrollSpeed)
            .putBoolean(KEY_NATURAL_SCROLL, s.naturalScroll)
            .putBoolean(KEY_TAP_CLICK, s.tapToClick)
            .putBoolean(KEY_DTAP_DRAG, s.doubleTapToDrag)
            .putBoolean(KEY_HAPTIC, s.hapticFeedback)
            .putBoolean(KEY_KEEP_SCREEN_ON, s.keepScreenOn)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "deskpad_settings"
        private const val KEY_SCHEMA_VERSION = "schema_v"
        private const val KEY_TP_SENS = "tp_sens"
        private const val KEY_TP_ACCEL = "tp_accel"
        private const val KEY_CURSOR_SCALE = "cursor_scale"
        private const val KEY_AIR_SENS = "air_sens"
        private const val KEY_AIR_DZ = "air_dz"
        private const val KEY_AIR_INV_Y = "air_inv_y"
        private const val KEY_AIR_ROLL = "air_roll"
        private const val KEY_AIR_GLASSES_COMP = "air_glasses_comp"
        private const val KEY_AIR_SCROLL_LEFT = "air_scroll_left"
        private const val KEY_AUTO_LAUNCH = "auto_launch"
        private const val KEY_SCROLL_SPEED = "scroll_speed"
        private const val KEY_NATURAL_SCROLL = "natural_scroll"
        private const val KEY_TAP_CLICK = "tap_click"
        private const val KEY_DTAP_DRAG = "dtap_drag"
        private const val KEY_HAPTIC = "haptic"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    }
}
