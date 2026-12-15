package me.kelstar.deskpad.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AirMouseEngineTest {

    @Test
    fun pointingRightWhenFlat_movesCursorRight() {
        val engine = AirMouseEngine()
        engine.updateGravity(0f, 0f, 9.81f) // flat, screen up

        // Clockwise yaw around +Z is negative wz
        val delta = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -0.6f,
            dtSeconds = 0.02f,
            sensitivity = 1.5f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
        )

        assertTrue("Expected positive dx when turning right, got ${delta.dx}", delta.dx > 0f)
        assertEquals(0f, delta.dy, 0.001f)
    }

    @Test
    fun tiltingUpWhenFlat_movesCursorUp() {
        val engine = AirMouseEngine()
        engine.updateGravity(0f, 0f, 9.81f)

        // Tilting top edge upward is positive rotation around +X
        val delta = engine.processGyroSample(
            wx = 0.5f,
            wy = 0f,
            wz = 0f,
            dtSeconds = 0.02f,
            sensitivity = 1.5f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
        )

        assertTrue("Expected negative dy (up) when pitching up, got ${delta.dy}", delta.dy < 0f)
    }

    @Test
    fun clutchedMode_suppressesAllMovement() {
        val engine = AirMouseEngine()
        engine.isClutched = true

        val delta = engine.processGyroSample(
            wx = 1.2f,
            wy = 0.5f,
            wz = -1.5f,
            dtSeconds = 0.02f,
            sensitivity = 2.0f,
            deadzone = 0.01f,
            invertY = false,
            rollCompensation = true,
        )

        assertEquals(0f, delta.dx, 0.0f)
        assertEquals(0f, delta.dy, 0.0f)
    }

    @Test
    fun microTremorBelowDeadzone_isFilteredOut() {
        val engine = AirMouseEngine()
        val delta = engine.processGyroSample(
            wx = 0.008f,
            wy = 0.005f,
            wz = -0.01f,
            dtSeconds = 0.02f,
            sensitivity = 2.0f,
            deadzone = 0.02f,
            invertY = false,
            rollCompensation = true,
        )

        assertEquals(0f, delta.dx, 0.0f)
        assertEquals(0f, delta.dy, 0.0f)
    }

    @Test
    fun clickStabilization_suppressesSmallThumbTapWobbleButAllowsIntentionalDrag() {
        val engine = AirMouseEngine()
        engine.updateGravity(0f, 0f, 9.81f)
        engine.triggerClickStabilization()

        // Small wobble during thumb press is suppressed
        val wobble = engine.processGyroSample(
            wx = 0.12f,
            wy = 0f,
            wz = -0.10f,
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
        )
        assertEquals(0f, wobble.dx, 0.0f)
        assertEquals(0f, wobble.dy, 0.0f)

        // Deliberate fast swipe passes through immediately even during stabilization
        val fastDrag = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -0.8f,
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
        )
        assertTrue(fastDrag.dx > 0f)
    }

    @Test
    fun glassesBodyTurnCompensation_cancelsWholeBodyTurnWithoutDraggingOnHeadGlance() {
        val engine = AirMouseEngine()
        engine.updateGravity(0f, 0f, 9.81f)

        // 1. Turning whole body + phone right together at +0.8 rad/s -> cursor stays still!
        val bodyTurn = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -0.8f, // phone turning right (+0.8 yawRate)
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
            glassesYawRate = 0.8f,
            glassesPitchRate = 0f,
        )
        assertEquals(0f, bodyTurn.dx, 0.001f)

        // 2. Holding hand still while turning ONLY head right -> cursor must NOT drag left!
        val headOnly = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = 0f,
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
            glassesYawRate = 0.9f,
            glassesPitchRate = 0f,
        )
        assertEquals(0f, headOnly.dx, 0.001f)

        // 3. Turning body right (+0.5) AND flicking wrist right (+1.2 total) -> passes only +0.7 wrist motion
        val combined = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -1.2f,
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
            glassesYawRate = 0.5f,
            glassesPitchRate = 0f,
        )
        val uncompensated = engine.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -1.2f,
            dtSeconds = 0.02f,
            sensitivity = 1.8f,
            deadzone = 0.015f,
            invertY = false,
            rollCompensation = true,
        )
        assertTrue(combined.dx > 0f && combined.dx < uncompensated.dx)
    }
}
