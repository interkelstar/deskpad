package me.kelstar.deskpad.pointer

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import me.kelstar.deskpad.R
import me.kelstar.deskpad.uhid.DisplayBindingHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class DisplayMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _externalDisplay = MutableStateFlow<ExternalDisplayInfo?>(null)
    val externalDisplay: StateFlow<ExternalDisplayInfo?> = _externalDisplay.asStateFlow()

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }

    fun start() {
        refresh()
        displayManager.registerDisplayListener(listener, mainHandler)
    }

    fun stop() {
        displayManager.unregisterDisplayListener(listener)
    }

    fun refresh() {
        val external = selectBestExternalDisplay(displayManager.displays)
        if (external == null) {
            _externalDisplay.value = null
            return
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        external.getRealMetrics(metrics)
        _externalDisplay.value = ExternalDisplayInfo(
            displayId = external.displayId,
            name = external.name.ifBlank {
                appContext.getString(R.string.external_display_fallback, external.displayId)
            },
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            refreshRate = external.refreshRate,
            isExternal = true,
        )
    }

    private fun selectBestExternalDisplay(displays: Array<Display>): Display? {
        var fallbackCandidate: Display? = null
        for (display in displays) {
            if (display.displayId == Display.DEFAULT_DISPLAY) continue
            if (display.state == Display.STATE_OFF) continue
            val type = runCatching {
                display.javaClass.getMethod("getType").invoke(display) as? Int
            }.getOrNull()
            if (type != null) {
                if (type == DisplayBindingHelper.DISPLAY_TYPE_VIRTUAL ||
                    type == DisplayBindingHelper.DISPLAY_TYPE_OVERLAY ||
                    type == DisplayBindingHelper.DISPLAY_TYPE_INTERNAL
                ) {
                    continue
                }
                if (type == DisplayBindingHelper.DISPLAY_TYPE_EXTERNAL) {
                    return display
                }
            } else {
                // Fallback on OEMs restricting Display.getType(): require presentation flag
                if ((display.flags and Display.FLAG_PRESENTATION) == 0) {
                    continue
                }
            }
            if (fallbackCandidate == null) {
                fallbackCandidate = display
            }
        }
        return fallbackCandidate
    }
}
