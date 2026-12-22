package me.kelstar.deskpad.input

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import me.kelstar.deskpad.pointer.PointerSettings

/**
 * Android SensorManager bridge for AirMouseEngine.
 * Uses TYPE_GYROSCOPE + TYPE_GRAVITY (falling back to TYPE_ACCELEROMETER) for drift-free pointing.
 */
class AirMouseSensorController(
    context: Context,
    private val settingsProvider: () -> PointerSettings,
    private val glassesRateProvider: () -> Pair<Float, Float> = { 0f to 0f },
    private val onDelta: (dx: Float, dy: Float) -> Unit,
) : SensorEventListener {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val engine = AirMouseEngine()
    private var lastGyroTimestampNs: Long = 0L
    private var isRunning: Boolean = false

    val hasGyroscope: Boolean
        get() = gyroSensor != null

    fun setClutched(clutched: Boolean) {
        engine.isClutched = clutched
    }

    fun notifyButtonDown() {
        engine.triggerClickStabilization()
    }

    fun recenter() {
        engine.resetCalibration()
    }

    fun start(): Boolean {
        if (isRunning) return true
        val gyro = gyroSensor ?: return false
        lastGyroTimestampNs = 0L
        sensorManager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        gravitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        isRunning = true
        return true
    }

    fun stop() {
        engine.isClutched = false
        if (!isRunning) return
        sensorManager.unregisterListener(this)
        isRunning = false
        lastGyroTimestampNs = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                engine.updateGravity(event.values[0], event.values[1], event.values[2])
            }
            Sensor.TYPE_GYROSCOPE -> {
                val ts = event.timestamp
                val prev = lastGyroTimestampNs
                lastGyroTimestampNs = ts
                if (prev == 0L) return
                val dtSeconds = (ts - prev) / 1_000_000_000f
                val settings = settingsProvider()
                val (glassesYaw, glassesPitch) = if (settings.airMouseGlassesCompensation) {
                    glassesRateProvider()
                } else {
                    0f to 0f
                }
                val delta = engine.processGyroSample(
                    wx = event.values[0],
                    wy = event.values[1],
                    wz = event.values[2],
                    dtSeconds = dtSeconds,
                    sensitivity = settings.airMouseSensitivity,
                    deadzone = settings.airMouseDeadzone,
                    invertY = settings.airMouseInvertY,
                    rollCompensation = settings.airMouseRollCompensation,
                    glassesYawRate = glassesYaw,
                    glassesPitchRate = glassesPitch,
                )
                if (delta.dx != 0f || delta.dy != 0f) {
                    onDelta(delta.dx, delta.dy)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
