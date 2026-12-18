package com.flix.sender

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal data class MotionStatus(val ready: Boolean = false, val landing: Double = 0.5,
                                 val canAim: Boolean = false)

internal class WristMotion(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val gyro = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val linear = manager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rotation = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val available get() = gyro != null
    val canAim get() = rotation != null
    private var detector = FlickDetector(false)
    private val aim = AimTracker()
    private val matrix = FloatArray(9)
    private val remapped = FloatArray(9)
    private var callback: ((Double) -> Unit)? = null
    private var report: ((MotionStatus) -> Unit)? = null
    private var aiming = false
    private var wrist = false
    private var displayRotation = Surface.ROTATION_0
    private var lastAim = 0.5
    private var previousMotion = 0f
    private var lastStatus = MotionStatus()

    fun recenter() { aim.recenter(); lastAim = 0.5; publish() }

    fun start(aiming: Boolean, displayRotation: Int, wrist: Boolean = true,
              status: (MotionStatus) -> Unit = {}, sent: (Double) -> Unit): Boolean {
        stop()
        this.displayRotation = displayRotation
        this.wrist = wrist
        previousMotion = 0f
        callback = sent
        report = status
        val gyroRegistered = gyro?.let { manager?.registerListener(this, it, 10_000) } == true
        val linearRegistered = wrist && gyroRegistered &&
            linear?.let { manager?.registerListener(this, it, 10_000) } == true
        detector = FlickDetector(linearRegistered)
        this.aiming = aiming && rotation?.let { manager?.registerListener(this, it, 20_000) } == true
        publish(force = true)
        return wrist && gyroRegistered
    }

    fun stop() {
        manager?.unregisterListener(this)
        callback = null
        report = null
    }

    private fun publish(force: Boolean = false) {
        val value = MotionStatus(wrist && detector.ready, if (aiming) lastAim else 0.5, aiming)
        if (force || value.ready != lastStatus.ready || value.canAim != lastStatus.canAim ||
            abs(value.landing - lastStatus.landing) >= 0.01) {
            lastStatus = value
            report?.invoke(value)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (callback == null) return
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> detector.acceleration(event.timestamp,
                event.values[0], event.values[1], event.values[2])
            Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> if (
                previousMotion < 1.2f && !detector.inFlight) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                val (x, y) = when (displayRotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(matrix, x, y, remapped)
                // Top edge minus screen normal: points away from the holder both
                // with the screen flat and upright. Euler azimuth loses heading
                // when the phone's top edge points vertically.
                AimHeading.fromMatrix(remapped)?.let { aim.update(it); lastAim = aim.landing }
                publish()
            }
            Sensor.TYPE_GYROSCOPE -> {
                val (forward, sideways) = when (displayRotation) {
                    Surface.ROTATION_90 -> -event.values[1] to event.values[0]
                    Surface.ROTATION_180 -> event.values[0] to event.values[1]
                    Surface.ROTATION_270 -> event.values[1] to -event.values[0]
                    else -> -event.values[0] to -event.values[1]
                }
                previousMotion = maxOf(abs(forward), abs(sideways), abs(event.values[2]))
                if (wrist && detector.gyro(event.timestamp, forward, sideways, event.values[2])) {
                    val send = callback
                    val landing = if (aiming) lastAim else 0.5
                    stop()
                    send?.invoke(landing)
                } else publish()
            }
        }
    }
}

/** Horizontal heading independent of the phone's normal reading pitch. */
internal object AimHeading {
    fun fromMatrix(matrix: FloatArray): Float? {
        val x = matrix[1] - matrix[2]
        val y = matrix[4] - matrix[5]
        return if (x.isFinite() && y.isFinite() && hypot(x, y) > 0.15f) atan2(x, y) else null
    }
}
