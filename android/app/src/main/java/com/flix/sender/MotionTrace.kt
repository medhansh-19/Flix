package com.flix.sender

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class MotionTrace(private val context: Context) {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensors = listOf(
        Sensor.TYPE_GYROSCOPE to "Gyroscope",
        Sensor.TYPE_ACCELEROMETER to "Accelerometer",
        Sensor.TYPE_LINEAR_ACCELERATION to "Linear acceleration",
        Sensor.TYPE_ROTATION_VECTOR to "Rotation vector",
    ).map { (type, label) -> label to manager.getDefaultSensor(type) }
    val inventory = sensors.map { (label, sensor) -> "$label: ${sensor?.name ?: "Unavailable"}" }
    val available = sensors.any { it.second != null }

    suspend fun record(): File {
        val rows = StringBuilder("elapsed_ns,sensor_type,x,y,z,w,heading_accuracy\n")
        val start = SystemClock.elapsedRealtimeNanos()
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (event.timestamp < start) return
                rows.append(event.timestamp - start).append(',').append(event.sensor.type)
                repeat(5) { index -> rows.append(',').append(event.values.getOrNull(index)?.toString().orEmpty()) }
                rows.append('\n')
            }
        }
        try {
            check(sensors.mapNotNull { it.second }.map {
                manager.registerListener(listener, it, 10_000)
            }.any { it })
            delay(3_000)
        } finally {
            manager.unregisterListener(listener)
        }
        val csv = rows.toString()
        return withContext(Dispatchers.IO) {
            val directory = File(context.filesDir, "motion-traces").apply { mkdirs() }
            val trace = File(directory, "trace-${System.currentTimeMillis()}.csv")
            trace.writeText(csv)
            directory.listFiles()?.sortedByDescending { it.name }?.drop(20)?.forEach { it.delete() }
            trace
        }
    }
}
