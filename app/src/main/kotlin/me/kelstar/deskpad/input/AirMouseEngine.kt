package me.kelstar.deskpad.input

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Pure Kotlin gyroscope Air Mouse (Laser Pointer) DSP engine.
 *
 * Features:
 * - Gravity-aligned world-UP (yaw) & horizontal-RIGHT (pitch) projection for roll immunity
 * - Adaptive resting gyro bias estimation (eliminates drift)
 * - Soft deadzone + non-linear precision curve
 * - Brief click stabilization window (90ms) on trigger press to filter thumb-tap wobble
 *   while still passing deliberate fast drags immediately
 */
class AirMouseEngine {

    data class Delta(val dx: Float, val dy: Float)

    private var upX = 0f
    private var upY = 0f
    private var upZ = 1f

    private var biasX = 0f
    private var biasY = 0f
    private var biasZ = 0f

    private var stabilizationRemainingSec = 0f

    var isClutched: Boolean = false

    fun updateGravity(gx: Float, gy: Float, gz: Float) {
        val norm = sqrt((gx * gx + gy * gy + gz * gz).toDouble()).toFloat()
        if (norm > 1.0f) {
            upX = gx / norm
            upY = gy / norm
            upZ = gz / norm
        }
    }

    /** Call right when the user presses down the trigger button to dampen thumb-tap jiggle. */
    fun triggerClickStabilization() {
        stabilizationRemainingSec = CLICK_STABILIZATION_SEC
    }

    fun resetCalibration() {
        biasX = 0f
        biasY = 0f
        biasZ = 0f
        stabilizationRemainingSec = 0f
    }

    fun processGyroSample(
        wx: Float,
        wy: Float,
        wz: Float,
        dtSeconds: Float,
        sensitivity: Float,
        deadzone: Float,
        invertY: Boolean,
        rollCompensation: Boolean,
        glassesYawRate: Float = 0f,
        glassesPitchRate: Float = 0f,
    ): Delta {
        if (dtSeconds <= 0f || dtSeconds > 0.25f) return Delta(0f, 0f)

        val rawMag = sqrt((wx * wx + wy * wy + wz * wz).toDouble()).toFloat()
        if (rawMag < BIAS_STILLNESS_THRESHOLD) {
            val alpha = 0.03f
            biasX += (wx - biasX) * alpha
            biasY += (wy - biasY) * alpha
            biasZ += (wz - biasZ) * alpha
        }

        if (isClutched) return Delta(0f, 0f)

        val effectiveDeadzone = if (stabilizationRemainingSec > 0f) {
            stabilizationRemainingSec = (stabilizationRemainingSec - dtSeconds).coerceAtLeast(0f)
            max(deadzone, CLICK_STABILIZATION_DEADZONE)
        } else {
            deadzone
        }

        val cx = wx - biasX
        val cy = wy - biasY
        val cz = wz - biasZ

        val yawRate: Float
        val pitchRate: Float

        if (rollCompensation) {
            yawRate = -(cx * upX + cy * upY + cz * upZ)
            val rx = upZ
            val rz = -upX
            val rNorm = sqrt((rx * rx + rz * rz).toDouble()).toFloat()
            pitchRate = if (rNorm > 0.25f) {
                -((cx * rx + cz * rz) / rNorm)
            } else {
                -cx
            }
        } else {
            yawRate = -cz
            pitchRate = -cx
        }

        val compensatedYaw = cancelSharedRotation(yawRate, glassesYawRate)
        val compensatedPitch = cancelSharedRotation(pitchRate, glassesPitchRate)

        val shapedX = applyDeadzoneAndCurve(compensatedYaw, effectiveDeadzone)
        val shapedY = applyDeadzoneAndCurve(compensatedPitch, effectiveDeadzone) * if (invertY) -1f else 1f

        val basePixelsPerRad = 680f * sensitivity
        return Delta(
            dx = shapedX * dtSeconds * basePixelsPerRad,
            dy = shapedY * dtSeconds * basePixelsPerRad,
        )
    }

    /**
     * Cancels shared body rotation when both the phone and AR glasses rotate in the same direction
     * (e.g. turning your chair/body left or right while holding the phone steady relative to you),
     * while ignoring head-only glances so looking around never drags the cursor backwards.
     */
    internal fun cancelSharedRotation(phoneRate: Float, glassesRate: Float): Float {
        if (phoneRate == 0f || glassesRate == 0f) return phoneRate
        if (sign(phoneRate) != sign(glassesRate)) return phoneRate
        val shared = minOf(abs(phoneRate), abs(glassesRate))
        return phoneRate - sign(phoneRate) * shared
    }

    private fun applyDeadzoneAndCurve(rateRadPerSec: Float, deadzone: Float): Float {
        val mag = abs(rateRadPerSec)
        if (mag <= deadzone) return 0f
        val effective = mag - deadzone
        val curved = effective + 0.45f * effective.pow(1.45f)
        return sign(rateRadPerSec) * curved
    }

    companion object {
        private const val BIAS_STILLNESS_THRESHOLD = 0.045f
        private const val CLICK_STABILIZATION_SEC = 0.09f
        private const val CLICK_STABILIZATION_DEADZONE = 0.22f
    }
}
