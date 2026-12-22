package me.kelstar.deskpad.uhid

import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Binds our virtual UHID mouse port ([UhidProtocol.UHID_PHYS_PORT]) exclusively to any connected
 * external display (AR glasses, portable monitor, HDMI TV) via IInputManager.addUniqueIdAssociationByPort,
 * removes Display 0 from DisplayTopology while bound so the cursor can never fall onto the phone screen,
 * and wakes the external display group so it never sleeps while DeskPad is active.
 */
object DisplayBindingHelper {

    data class ExternalDisplayTarget(
        val displayId: Int,
        val uniqueId: String,
        val width: Int = 1920,
        val height: Int = 1080,
        val densityDpi: Int = 200,
    )

    data class BindingResult(
        val bound: Boolean,
        val displayId: Int? = null,
        val displayUniqueId: String? = null,
        val width: Int = 1920,
        val height: Int = 1080,
        val densityDpi: Int = 200,
        val detail: String,
    )

    private val savedSettingsLock = Any()

    @Volatile
    private var savedTopologySetting: String? = null

    @Volatile
    private var savedPointerScale: String? = null

    @Volatile
    private var lastBoundUniqueId: String? = null

    @Volatile
    private var lastBoundDisplayId: Int? = null

    fun bindVirtualMouseToExternalDisplay(
        inputPort: String = UhidProtocol.UHID_PHYS_PORT,
        force: Boolean = false,
    ): BindingResult {
        val target = findExternalDisplay()
            ?: run {
                unbindVirtualMouse(inputPort)
                return BindingResult(
                    bound = false,
                    detail = "No external display connected; restored default topology",
                )
            }

        if (!force && lastBoundUniqueId == target.uniqueId && lastBoundDisplayId == target.displayId) {
            return BindingResult(
                bound = true,
                displayId = target.displayId,
                displayUniqueId = target.uniqueId,
                width = target.width,
                height = target.height,
                densityDpi = target.densityDpi,
                detail = "Already bound $inputPort -> displayId=${target.displayId} (${target.uniqueId})",
            )
        }

        return try {
            val iInputManager = getIInputManager()
                ?: return BindingResult(false, target.displayId, target.uniqueId, target.width, target.height, target.densityDpi, "IInputManager service unavailable")

            runCatching { removeAssociation(iInputManager, inputPort) }
            addAssociation(iInputManager, inputPort, target.uniqueId)
            lastBoundUniqueId = target.uniqueId
            lastBoundDisplayId = target.displayId

            // Exclude Display 0 (phone) from DisplayTopology while bound so the system cursor
            // is strictly trapped inside the external display and never conflicts with phone touch!
            lockCursorOutOfPhoneDisplay()

            // Wake external display group in case it went to sleep
            wakeExternalDisplay(target.displayId)

            BindingResult(
                bound = true,
                displayId = target.displayId,
                displayUniqueId = target.uniqueId,
                width = target.width,
                height = target.height,
                densityDpi = target.densityDpi,
                detail = "Bound $inputPort -> displayId=${target.displayId} (${target.width}x${target.height}@${target.densityDpi}dpi, ${target.uniqueId}), phone excluded from topology",
            )
        } catch (e: Throwable) {
            BindingResult(
                bound = false,
                displayId = target.displayId,
                displayUniqueId = target.uniqueId,
                width = target.width,
                height = target.height,
                densityDpi = target.densityDpi,
                detail = "Association failed: ${e.cause?.message ?: e.message}",
            )
        }
    }

    fun unbindVirtualMouse(inputPort: String = UhidProtocol.UHID_PHYS_PORT) {
        lastBoundUniqueId = null
        lastBoundDisplayId = null
        try {
            val iInputManager = getIInputManager()
            if (iInputManager != null) {
                removeAssociation(iInputManager, inputPort)
            }
        } catch (_: Throwable) {
        }
        loadPersistedSavedSettingsIfUnloaded()
        restorePhoneDisplayTopology()
        restorePointerScale()
        clearPersistedSavedSettingsFile()
    }

    fun setSystemPointerScale(scale: Float) {
        val clamped = scale.coerceIn(1.0f, 3.0f)
        try {
            synchronized(savedSettingsLock) {
                loadPersistedSavedSettingsIfUnloaded()
                if (savedPointerScale == null) {
                    val current = runCommandOutput("settings", "get", "system", POINTER_SCALE_KEY)
                    val normalized = normalizeOriginalSettingValue(current) ?: return
                    savedPointerScale = normalized
                    persistSavedSettingsLocked()
                }
            }
            val formatted = String.format(java.util.Locale.US, "%.2f", clamped)
            runCommandQuietly("settings", "put", "system", POINTER_SCALE_KEY, formatted)
        } catch (_: Throwable) {
        }
    }

    /**
     * Forces Android's SettingsProvider ContentObserver in InputManagerService / PointerChoreographer
     * to fire even if pointer_scale already holds the same value, guaranteeing the cursor bitmap
     * reloads using the external display's final settled densityDpi regardless of plug-in order.
     */
    fun forceRefreshPointerScale(scale: Float) {
        val clamped = scale.coerceIn(1.0f, 3.0f)
        val nudge = if (clamped >= 2.95f) clamped - 0.02f else clamped + 0.02f
        setSystemPointerScale(nudge)
        try {
            Thread.sleep(60L)
        } catch (_: InterruptedException) {
        }
        setSystemPointerScale(clamped)
    }

    private fun restorePointerScale() {
        val original = synchronized(savedSettingsLock) {
            savedPointerScale.also { savedPointerScale = null }
        } ?: return
        try {
            val cmd = buildRestoreSettingCommand("system", POINTER_SCALE_KEY, original)
            runCommandQuietly(*cmd)
        } catch (_: Throwable) {
        }
    }

    fun wakeExternalDisplay(displayId: Int) {
        if (displayId <= 0) return
        runCommandQuietly("input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP")
    }

    fun sendExternalKeyEvent(displayId: Int, keyCode: Int, followUpKeyCode: Int = 0) {
        if (displayId <= 0 || keyCode <= 0) return
        try {
            dispatchKeyEvent(displayId, keyCode)
            if (followUpKeyCode > 0) {
                // Give Chrome omnibox / web inputs enough time to finish async clipboard paste
                // and settle autocomplete before dispatching Enter.
                Thread.sleep(220L)
                dispatchKeyEvent(displayId, followUpKeyCode)
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Safely dismisses the on-screen keyboard on the external display ONLY if an IME is actively
     * shown and rendered on that specific external displayId (fail-closed: never fires KEYCODE_BACK
     * if the IME is on Display 0, already hiding, or cannot be confirmed on [displayId]).
     *
     * @return true if an external IME was confirmed visible and KEYCODE_BACK was dispatched.
     */
    fun hideExternalKeyboardIfShown(displayId: Int): Boolean {
        if (displayId <= 0) return false
        return try {
            val imeDump = runCommandOutput("dumpsys", "input_method") ?: return false
            val windowDump = runCommandOutput("dumpsys", "window", "windows") ?: return false
            if (!isExternalImeVisibleInDumps(displayId, imeDump, windowDump)) {
                return false
            }
            dispatchKeyEvent(displayId, KeyEvent.KEYCODE_BACK)
            true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun isExternalImeVisibleInDumps(
        displayId: Int,
        inputMethodDump: String,
        windowDump: String,
    ): Boolean {
        if (displayId <= 0) return false
        if (!inputMethodDump.contains("mInputShown=true")) return false

        // Require explicit display match in dumpsys input_method (Android 16+ uses mSelectedDisplayId,
        // Android 12-15 uses mCurTokenDisplayId). Fail closed if neither matches [displayId].
        val imeDisplayRegex = Regex("""\b(?:mSelectedDisplayId|mCurTokenDisplayId)=$displayId\b""")
        if (!imeDisplayRegex.containsMatchIn(inputMethodDump)) return false

        // Cross-check WindowManager: an InputMethod window must actually live on [displayId]
        // and currently be visibly drawn on screen (not hidden or mid-teardown).
        val displayRegex = Regex("""\bmDisplayId=$displayId\b""")
        val windowBlocks = windowDump.split(Regex("""(?m)(?=^\s*Window #\d+\s)"""))
        return windowBlocks.any { block ->
            val header = block.lineSequence().firstOrNull() ?: return@any false
            header.contains("InputMethod}") &&
                displayRegex.containsMatchIn(block) &&
                block.contains("mViewVisibility=0x0") &&
                block.contains("mHasSurface=true") &&
                block.contains("isOnScreen=true") &&
                !block.contains("mLastHidden=true")
        }
    }

    private fun dispatchKeyEvent(displayId: Int, keyCode: Int) {
        if (injectKeyEventFast(displayId, keyCode)) return
        runCommandQuietly("input", "-d", displayId.toString(), "keyevent", keyCode.toString())
    }

    private fun injectKeyEventFast(displayId: Int, keyCode: Int): Boolean {
        return try {
            val iim = getIInputManager() ?: return false
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(
                now,
                now,
                KeyEvent.ACTION_DOWN,
                keyCode,
                0,
                0,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD,
            )
            val up = KeyEvent(
                now,
                now + 10L,
                KeyEvent.ACTION_UP,
                keyCode,
                0,
                0,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD,
            )
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(down, displayId)
            setDisplayId.invoke(up, displayId)

            val inject = iim.javaClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
            )
            // INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH = 2
            val okDown = inject.invoke(iim, down, 2) as? Boolean ?: false
            val okUp = inject.invoke(iim, up, 2) as? Boolean ?: false
            okDown && okUp
        } catch (_: Throwable) {
            false
        }
    }

    private fun lockCursorOutOfPhoneDisplay() {
        try {
            synchronized(savedSettingsLock) {
                loadPersistedSavedSettingsIfUnloaded()
                if (savedTopologySetting == null) {
                    val current = runCommandOutput("settings", "get", "secure", TOPOLOGY_KEY)
                    val normalized = normalizeOriginalSettingValue(current) ?: return
                    savedTopologySetting = normalized
                    persistSavedSettingsLocked()
                }
            }
            runCommandQuietly("settings", "put", "secure", TOPOLOGY_KEY, "0")
        } catch (_: Throwable) {
        }
    }

    private fun restorePhoneDisplayTopology() {
        val original = synchronized(savedSettingsLock) {
            savedTopologySetting.also { savedTopologySetting = null }
        } ?: return
        val cmd = buildRestoreSettingCommand("secure", TOPOLOGY_KEY, original)
        runCommandQuietly(*cmd)
    }

    internal fun normalizeOriginalSettingValue(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || trimmed == "null") SENTINEL_UNSET else trimmed
    }

    internal fun buildRestoreSettingCommand(
        namespace: String,
        key: String,
        savedValue: String,
    ): Array<String> {
        return if (savedValue == SENTINEL_UNSET || savedValue.isBlank() || savedValue == "null") {
            arrayOf("settings", "delete", namespace, key)
        } else {
            arrayOf("settings", "put", namespace, key, savedValue)
        }
    }

    private fun loadPersistedSavedSettingsIfUnloaded() {
        synchronized(savedSettingsLock) {
            if (savedTopologySetting != null && savedPointerScale != null) return
            val file = File(SAVED_SETTINGS_PATH)
            if (!file.exists()) return
            runCatching {
                val props = Properties()
                file.inputStream().use { props.load(it) }
                if (savedTopologySetting == null) {
                    props.getProperty(PROP_TOPOLOGY)?.takeIf { it.isNotBlank() }?.let {
                        savedTopologySetting = it
                    }
                }
                if (savedPointerScale == null) {
                    props.getProperty(PROP_POINTER_SCALE)?.takeIf { it.isNotBlank() }?.let {
                        savedPointerScale = it
                    }
                }
            }
        }
    }

    private fun persistSavedSettingsLocked() {
        runCatching {
            val props = Properties()
            savedTopologySetting?.let { props.setProperty(PROP_TOPOLOGY, it) }
            savedPointerScale?.let { props.setProperty(PROP_POINTER_SCALE, it) }
            File(SAVED_SETTINGS_PATH).outputStream().use { props.store(it, "DeskPad pre-bind settings") }
        }
    }

    private fun clearPersistedSavedSettingsFile() {
        synchronized(savedSettingsLock) {
            if (savedTopologySetting == null && savedPointerScale == null) {
                runCatching { File(SAVED_SETTINGS_PATH).delete() }
            }
        }
    }

    fun launchDeskPadOnPhoneDisplay(packageName: String = "me.kelstar.deskpad") {
        runCommandQuietly(
            "am", "start",
            "-n", "$packageName/.MainActivity",
            "--display", "0",
            "--activity-single-top",
        )
    }

    fun readUsbDebuggingEnabled(): Boolean? {
        runBoundedCommandOutput(500L, "cmd", "settings", "get", "global", "adb_enabled")
            ?.let { parseUsbDebuggingSetting(it) }
            ?.let { return it }
        return runBoundedCommandOutput(500L, "settings", "get", "global", "adb_enabled")
            ?.let { parseUsbDebuggingSetting(it) }
    }

    internal fun parseUsbDebuggingSetting(rawOutput: String?): Boolean? {
        val value = rawOutput?.trim() ?: return null
        return when (value) {
            "1" -> true
            "0", "null" -> false
            else -> null
        }
    }

    private fun runCommandQuietly(vararg cmd: String) {
        runBoundedProcess(
            timeoutMs = 3_000L,
            requireZeroExit = false,
            captureOutput = false,
            cmd = cmd,
        )
    }

    private fun runBoundedCommandOutput(timeoutMs: Long, vararg cmd: String): String? {
        return runBoundedProcess(
            timeoutMs = timeoutMs,
            requireZeroExit = true,
            captureOutput = true,
            cmd = cmd,
        )
    }

    fun readCursorSpriteDebugLine(): String? {
        val out = runCommandOutput("dumpsys", "SurfaceFlinger") ?: return null
        val lines = out.lineSequence().iterator()
        while (lines.hasNext()) {
            val line = lines.next()
            if (line.contains("[BBQ] Sprite#")) {
                val sb = StringBuilder(line.trim())
                repeat(2) {
                    if (lines.hasNext()) {
                        sb.append(" | ").append(lines.next().trim())
                    }
                }
                return sb.toString()
            }
        }
        return null
    }

    private fun runCommandOutput(vararg cmd: String): String? {
        return runBoundedProcess(
            timeoutMs = 5_000L,
            requireZeroExit = true,
            captureOutput = true,
            cmd = cmd,
        )
    }

    /**
     * Executes a child process with a genuine wall-clock timeout and concurrent stdout/stderr
     * draining on a daemon gobbler thread — preventing both >64KB pipe-buffer deadlocks and
     * indefinite blocking when a system service (`dumpsys` / `settings` / `input`) stalls.
     */
    internal fun runBoundedProcess(
        timeoutMs: Long,
        requireZeroExit: Boolean,
        captureOutput: Boolean,
        vararg cmd: String,
    ): String? {
        var proc: Process? = null
        var readerThread: Thread? = null
        return try {
            val started = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            proc = started
            runCatching { started.outputStream.close() }

            val captured = AtomicReference<String?>(null)
            val gobbler = Thread({
                try {
                    started.inputStream.use { inp ->
                        if (captureOutput) {
                            captured.set(inp.bufferedReader().readText())
                        } else {
                            val drainBuf = ByteArray(1024)
                            while (inp.read(drainBuf) >= 0) {
                                // Drain merged stdout/stderr so child never blocks on pipe buffer
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }, "deskpad-proc-gobbler").apply {
                isDaemon = true
                start()
            }
            readerThread = gobbler

            val finished = started.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                started.destroyForcibly()
                closeProcessStreams(started)
                gobbler.interrupt()
                runCatching { gobbler.join(200L) }
                return null
            }
            runCatching { gobbler.join(300L) }
            if (requireZeroExit && started.exitValue() != 0) {
                return null
            }
            if (captureOutput) captured.get() ?: "" else ""
        } catch (_: Throwable) {
            proc?.let { runCatching { it.destroyForcibly() } }
            readerThread?.interrupt()
            null
        } finally {
            proc?.let { closeProcessStreams(it) }
        }
    }

    private fun closeProcessStreams(proc: Process) {
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
        runCatching { proc.outputStream.close() }
    }

    internal fun isEligibleExternalDisplay(
        displayId: Int,
        uniqueId: String?,
        type: Int,
        state: Int,
    ): Boolean {
        if (displayId <= 0) return false
        if (uniqueId.isNullOrBlank()) return false
        // Reject virtual, overlay, and internal displays (screen recorders, scrcpy, MediaProjection, etc.)
        if (type == DISPLAY_TYPE_VIRTUAL || type == DISPLAY_TYPE_OVERLAY || type == DISPLAY_TYPE_INTERNAL) {
            return false
        }
        // Skip powered-off displays
        if (state == DISPLAY_STATE_OFF) return false
        return true
    }

    fun findExternalDisplay(): ExternalDisplayTarget? {
        findViaDisplayManagerGlobal()?.let { return it }
        findViaIDisplayManager()?.let { return it }
        return null
    }

    private fun selectBestExternalDisplay(
        displayIds: IntArray,
        infoProvider: (Int) -> Any?,
    ): ExternalDisplayTarget? {
        var fallbackCandidate: ExternalDisplayTarget? = null
        for (id in displayIds) {
            if (id <= 0) continue
            val info = infoProvider(id) ?: continue
            val uniqueId = runCatching { info.javaClass.getField("uniqueId").get(info) as? String }.getOrNull()
            val type = runCatching { info.javaClass.getField("type").getInt(info) }.getOrDefault(DISPLAY_TYPE_UNKNOWN)
            val state = runCatching { info.javaClass.getField("state").getInt(info) }.getOrDefault(DISPLAY_STATE_UNKNOWN)
            if (!isEligibleExternalDisplay(id, uniqueId, type, state)) continue
            val width = runCatching { info.javaClass.getField("logicalWidth").getInt(info) }.getOrDefault(1920)
            val height = runCatching { info.javaClass.getField("logicalHeight").getInt(info) }.getOrDefault(1080)
            val dpi = runCatching { info.javaClass.getField("logicalDensityDpi").getInt(info) }.getOrDefault(200)
            val target = ExternalDisplayTarget(
                displayId = id,
                uniqueId = uniqueId!!,
                width = if (width > 0) width else 1920,
                height = if (height > 0) height else 1080,
                densityDpi = if (dpi > 0) dpi else 200,
            )
            // Prefer physical wired external displays (USB-C AR glasses / HDMI) over Wi-Fi / unknown
            if (type == DISPLAY_TYPE_EXTERNAL) {
                return target
            }
            if (fallbackCandidate == null) {
                fallbackCandidate = target
            }
        }
        return fallbackCandidate
    }

    private fun findViaDisplayManagerGlobal(): ExternalDisplayTarget? {
        return try {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val instance = dmgClass.getMethod("getInstance").invoke(null) ?: return null
            val displayIds = dmgClass.getMethod("getDisplayIds").invoke(instance) as? IntArray
                ?: return null
            val getDisplayInfo = dmgClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            selectBestExternalDisplay(displayIds) { id ->
                getDisplayInfo.invoke(instance, id)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun findViaIDisplayManager(): ExternalDisplayTarget? {
        return try {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, "display") as? IBinder ?: return null
            val stubClass = Class.forName("android.hardware.display.IDisplayManager\$Stub")
            val dm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return null
            val ids = runCatching {
                dm.javaClass.getMethod("getDisplayIds", Boolean::class.javaPrimitiveType)
                    .invoke(dm, false) as? IntArray
            }.getOrNull() ?: runCatching {
                dm.javaClass.getMethod("getDisplayIds").invoke(dm) as? IntArray
            }.getOrNull() ?: return null

            val getDisplayInfo = dm.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            selectBestExternalDisplay(ids) { id ->
                getDisplayInfo.invoke(dm, id)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun getIInputManager(): Any? {
        val smClass = Class.forName("android.os.ServiceManager")
        val binder = smClass.getMethod("getService", String::class.java)
            .invoke(null, "input") as? IBinder ?: return null
        val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
        return stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }

    private fun addAssociation(iInputManager: Any, inputPort: String, displayUniqueId: String) {
        val cls = iInputManager.javaClass
        val method = runCatching {
            cls.getMethod("addUniqueIdAssociationByPort", String::class.java, String::class.java)
        }.getOrElse {
            cls.getMethod("addUniqueIdAssociation", String::class.java, String::class.java)
        }
        method.invoke(iInputManager, inputPort, displayUniqueId)
    }

    private fun removeAssociation(iInputManager: Any, inputPort: String) {
        val cls = iInputManager.javaClass
        val method = runCatching {
            cls.getMethod("removeUniqueIdAssociationByPort", String::class.java)
        }.getOrElse {
            cls.getMethod("removeUniqueIdAssociation", String::class.java)
        }
        method.invoke(iInputManager, inputPort)
    }

    private const val TOPOLOGY_KEY = "include_default_display_in_topology"
    private const val POINTER_SCALE_KEY = "pointer_scale"
    private const val SAVED_SETTINGS_PATH = "/data/local/tmp/deskpad_saved_settings.prop"
    private const val PROP_TOPOLOGY = "topology"
    private const val PROP_POINTER_SCALE = "pointer_scale"
    internal const val SENTINEL_UNSET = "__UNSET__"

    // Android android.view.Display constants (kept numeric so DisplayBindingHelper stays unit-testable)
    internal const val DISPLAY_TYPE_UNKNOWN = 0
    internal const val DISPLAY_TYPE_INTERNAL = 1
    internal const val DISPLAY_TYPE_EXTERNAL = 2
    internal const val DISPLAY_TYPE_WIFI = 3
    internal const val DISPLAY_TYPE_OVERLAY = 4
    internal const val DISPLAY_TYPE_VIRTUAL = 5
    internal const val DISPLAY_STATE_UNKNOWN = 0
    internal const val DISPLAY_STATE_OFF = 1
    internal const val DISPLAY_STATE_ON = 2
}
