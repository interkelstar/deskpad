package me.kelstar.deskpad.input

import me.kelstar.deskpad.pointer.MouseButton
import me.kelstar.deskpad.pointer.PointerSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Pure Kotlin touchpad gesture state machine (fully unit-testable).
 *
 * Resilient to accidental palm/edge contacts while holding the phone one-handed:
 * - Tracks primary pointer ID during active 1-finger moves & drags
 * - Recovers seamlessly back to 1-finger move if a 2nd contact lifts instead of locking up
 */
class TouchpadGestureEngine(
    private val callbacks: Callbacks,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    interface Callbacks {
        fun onMove(dx: Float, dy: Float)
        fun onClick(button: MouseButton)
        fun onButtonChanged(button: MouseButton, pressed: Boolean)
        fun onScroll(vertical: Float, horizontal: Float)
        fun onDragStateChanged(isDragging: Boolean)
        fun onHapticTick()
    }

    data class TouchPoint(
        val id: Long,
        val x: Float,
        val y: Float,
    )

    private enum class GesturePhase {
        IDLE,
        ONE_FINGER_MAYBE_TAP,
        ONE_FINGER_MOVE,
        DOUBLE_TAP_DRAG,
        MULTI_FINGER_MAYBE_TAP,
        TWO_FINGER_SCROLL,
    }

    private var phase: GesturePhase = GesturePhase.IDLE
    private var primaryPointerId: Long = -1L
    private var maxPointerCount: Int = 0
    private var gestureStartTimeMs: Long = 0L
    private var lastTapUpTimeMs: Long = 0L
    private var lastTapX: Float = 0f
    private var lastTapY: Float = 0f
    private var downStartX: Float = 0f
    private var downStartY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var multiLiftAnchorId: Long = -1L
    private var multiLiftAnchorX: Float = 0f
    private var multiLiftAnchorY: Float = 0f
    private var lastEventTimeMs: Long = 0L
    private var lastPointerCount: Int = 0

    private var dragLockButtonHeld: Boolean = false

    fun onTouchFrame(pointers: List<TouchPoint>, settings: PointerSettings) {
        val now = clockMs()
        val count = pointers.size

        if (count == 0) {
            handleAllPointersUp(now, settings)
            return
        }

        val cx = pointers.map { it.x }.average().toFloat()
        val cy = pointers.map { it.y }.average().toFloat()

        if (phase == GesturePhase.IDLE) {
            gestureStartTimeMs = now
            maxPointerCount = count
            lastPointerCount = count
            primaryPointerId = pointers.first().id
            downStartX = cx
            downStartY = cy
            lastX = cx
            lastY = cy
            multiLiftAnchorId = -1L
            lastEventTimeMs = now

            val isQuickSecondTap = count == 1 &&
                settings.doubleTapToDrag &&
                (now - lastTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS &&
                hypot((cx - lastTapX).toDouble(), (cy - lastTapY).toDouble()) <= DOUBLE_TAP_SLOP_PX

            if (isQuickSecondTap) {
                phase = GesturePhase.DOUBLE_TAP_DRAG
                dragLockButtonHeld = true
                callbacks.onButtonChanged(MouseButton.LEFT, true)
                callbacks.onDragStateChanged(true)
                callbacks.onHapticTick()
            } else if (count == 1) {
                phase = GesturePhase.ONE_FINGER_MAYBE_TAP
            } else {
                phase = GesturePhase.MULTI_FINGER_MAYBE_TAP
            }
            return
        }

        // If already in 1-finger move or double-tap drag and a palm/2nd finger brushes the screen,
        // keep tracking the primary pointer smoothly instead of aborting cursor movement!
        if (phase == GesturePhase.ONE_FINGER_MOVE || phase == GesturePhase.DOUBLE_TAP_DRAG) {
            val primary = pointers.firstOrNull { it.id == primaryPointerId }
            if (primary != null) {
                val rawDx = primary.x - lastX
                val rawDy = primary.y - lastY
                val dtMs = (now - lastEventTimeMs).coerceIn(1L, 100L)
                lastX = primary.x
                lastY = primary.y
                lastEventTimeMs = now
                lastPointerCount = count
                emitPointerMove(rawDx, rawDy, dtMs, settings)
                return
            } else {
                // Primary finger lifted while another finger remains — seamlessly hand off without jump
                val nextPrimary = pointers.first()
                primaryPointerId = nextPrimary.id
                lastX = nextPrimary.x
                lastY = nextPrimary.y
                lastEventTimeMs = now
                lastPointerCount = count
                return
            }
        }

        // Transition from 1-finger tap candidate to multi-finger tap/scroll (before movement started)
        if (count > maxPointerCount) {
            maxPointerCount = count
            if (phase == GesturePhase.ONE_FINGER_MAYBE_TAP) {
                phase = GesturePhase.MULTI_FINGER_MAYBE_TAP
                downStartX = cx
                downStartY = cy
                lastX = cx
                lastY = cy
                lastEventTimeMs = now
                lastPointerCount = count
                return
            }
        }

        // During MULTI_FINGER_MAYBE_TAP, Android delivers 3-finger landings (2 -> 3) and
        // staggered lifts (3 -> 2) as separate MotionEvents whose centroid jumps by ~1 finger width.
        // Re-anchor on pointer-count changes while >= 2 fingers remain so 3-finger taps aren't
        // misclassified as 2-finger scrolls.
        if (phase == GesturePhase.MULTI_FINGER_MAYBE_TAP && count >= 2 && count != lastPointerCount) {
            downStartX = cx
            downStartY = cy
            lastX = cx
            lastY = cy
            lastEventTimeMs = now
            lastPointerCount = count
            return
        }

        // If 2-finger gesture drops back down to 1 finger (e.g. palm lifted), recover to 1-finger move
        // seamlessly instead of freezing!
        if ((phase == GesturePhase.MULTI_FINGER_MAYBE_TAP || phase == GesturePhase.TWO_FINGER_SCROLL) && count == 1) {
            val remaining = pointers.first()
            primaryPointerId = remaining.id
            if (phase == GesturePhase.TWO_FINGER_SCROLL) {
                phase = GesturePhase.ONE_FINGER_MOVE
                lastX = remaining.x
                lastY = remaining.y
                lastEventTimeMs = now
                lastPointerCount = 1
                return
            }
            // During MULTI_FINGER_MAYBE_TAP, Android always delivers ACTION_POINTER_UP (count=1)
            // before ACTION_UP (count=0). Never compare the remaining finger against the 2-finger
            // centroid (which is ~100px away!); anchor to the remaining finger itself on first drop.
            if (multiLiftAnchorId != remaining.id) {
                multiLiftAnchorId = remaining.id
                multiLiftAnchorX = remaining.x
                multiLiftAnchorY = remaining.y
                lastX = remaining.x
                lastY = remaining.y
                lastEventTimeMs = now
                lastPointerCount = 1
                return
            }
            val dist = hypot(
                (remaining.x - multiLiftAnchorX).toDouble(),
                (remaining.y - multiLiftAnchorY).toDouble(),
            )
            if ((now - gestureStartTimeMs) > MULTI_TAP_MAX_DURATION_MS || dist > MULTI_LIFT_DRAG_SLOP_PX) {
                phase = GesturePhase.ONE_FINGER_MOVE
                lastX = remaining.x
                lastY = remaining.y
                lastEventTimeMs = now
                lastPointerCount = 1
                return
            }
            lastPointerCount = 1
            return
        }

        val rawDx = if (count == lastPointerCount) cx - lastX else 0f
        val rawDy = if (count == lastPointerCount) cy - lastY else 0f
        val dtMs = (now - lastEventTimeMs).coerceIn(1L, 100L)
        lastX = cx
        lastY = cy
        lastEventTimeMs = now
        lastPointerCount = count

        val totalDist = hypot((cx - downStartX).toDouble(), (cy - downStartY).toDouble())

        when (phase) {
            GesturePhase.ONE_FINGER_MAYBE_TAP -> {
                if (totalDist > TAP_SLOP_PX) {
                    phase = GesturePhase.ONE_FINGER_MOVE
                    val primary = pointers.firstOrNull { it.id == primaryPointerId } ?: pointers.first()
                    primaryPointerId = primary.id
                    lastX = primary.x
                    lastY = primary.y
                    emitPointerMove(primary.x - downStartX, primary.y - downStartY, dtMs, settings)
                }
            }
            GesturePhase.MULTI_FINGER_MAYBE_TAP -> {
                if (count >= 2 && totalDist > SCROLL_SLOP_PX) {
                    phase = GesturePhase.TWO_FINGER_SCROLL
                    emitScroll(rawDx, rawDy, settings)
                }
            }
            GesturePhase.TWO_FINGER_SCROLL -> {
                if (count >= 2) {
                    emitScroll(rawDx, rawDy, settings)
                }
            }
            else -> Unit
        }
    }

    fun reset() {
        if (dragLockButtonHeld) {
            dragLockButtonHeld = false
            callbacks.onButtonChanged(MouseButton.LEFT, false)
            callbacks.onDragStateChanged(false)
        }
        phase = GesturePhase.IDLE
        primaryPointerId = -1L
        multiLiftAnchorId = -1L
        maxPointerCount = 0
        lastPointerCount = 0
    }

    private fun handleAllPointersUp(now: Long, settings: PointerSettings) {
        val elapsed = now - gestureStartTimeMs
        when (phase) {
            GesturePhase.ONE_FINGER_MAYBE_TAP -> {
                if (elapsed <= TAP_MAX_DURATION_MS) {
                    if (settings.tapToClick) {
                        callbacks.onClick(MouseButton.LEFT)
                        callbacks.onHapticTick()
                    }
                    // Always record tap timestamp/position so double-tap-to-drag works
                    // even when single-tap-to-click is disabled in settings.
                    lastTapUpTimeMs = now
                    lastTapX = downStartX
                    lastTapY = downStartY
                }
            }
            GesturePhase.DOUBLE_TAP_DRAG -> {
                if (dragLockButtonHeld) {
                    dragLockButtonHeld = false
                    callbacks.onButtonChanged(MouseButton.LEFT, false)
                    callbacks.onDragStateChanged(false)
                }
                lastTapUpTimeMs = 0L
            }
            GesturePhase.MULTI_FINGER_MAYBE_TAP -> {
                if (elapsed <= MULTI_TAP_MAX_DURATION_MS) {
                    when (maxPointerCount) {
                        2 -> {
                            callbacks.onClick(MouseButton.RIGHT)
                            callbacks.onHapticTick()
                        }
                        3 -> {
                            callbacks.onClick(MouseButton.MIDDLE)
                            callbacks.onHapticTick()
                        }
                    }
                }
            }
            else -> Unit
        }
        phase = GesturePhase.IDLE
        primaryPointerId = -1L
        multiLiftAnchorId = -1L
        maxPointerCount = 0
        lastPointerCount = 0
    }

    private fun emitPointerMove(rawDx: Float, rawDy: Float, dtMs: Long, settings: PointerSettings) {
        if (rawDx == 0f && rawDy == 0f) return
        val dist = hypot(rawDx.toDouble(), rawDy.toDouble()).toFloat()
        val gain = if (settings.touchpadAcceleration) {
            // Gentle curve: 0.55x at slow aiming for pixel precision, up to 1.55x on brisk swipes
            val speedPxPerMs = dist / dtMs.toFloat()
            val accelFactor = (0.55f + speedPxPerMs.pow(0.8f) * 0.45f).coerceIn(0.55f, 1.55f)
            settings.touchpadSensitivity * accelFactor
        } else {
            settings.touchpadSensitivity
        }
        callbacks.onMove(rawDx * gain, rawDy * gain)
    }

    private fun emitScroll(rawDx: Float, rawDy: Float, settings: PointerSettings) {
        if (abs(rawDx) < 0.25f && abs(rawDy) < 0.25f) return
        val sign = if (settings.naturalScroll) 1f else -1f
        val scale = 0.045f * settings.scrollSpeed
        val vScroll = rawDy * scale * sign
        val hScroll = -rawDx * scale * sign
        callbacks.onScroll(vScroll, hScroll)
    }

    companion object {
        const val TAP_SLOP_PX = 16f
        const val SCROLL_SLOP_PX = 24f
        const val MULTI_LIFT_DRAG_SLOP_PX = 28f
        const val DOUBLE_TAP_SLOP_PX = 72f
        const val TAP_MAX_DURATION_MS = 240L
        const val MULTI_TAP_MAX_DURATION_MS = 320L
        const val DOUBLE_TAP_WINDOW_MS = 300L
    }
}
