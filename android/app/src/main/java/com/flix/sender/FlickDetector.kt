package com.flix.sender

import kotlin.math.abs
import kotlin.math.max

/** Device-independent detector. Inputs are monotonic nanoseconds and rad/s.
 * A quiet hold, directional impulse, then release is required. One arm fires once.
 * Thresholds cover a short wrist rotation; real-phone traces still validate accuracy.
 */
internal class FlickDetector(private val requiresAcceleration: Boolean) {
    private var quietSince: Long? = null
    private var lastTime = 0L
    private var candidateAt: Long? = null
    private var risingAt: Long? = null
    private var risingAngle = 0f
    private var lastAbove = 0L
    private var angle = 0f
    private var peak = 0f
    private var accelerationAt = Long.MIN_VALUE
    private var accelerationPeak = 0f
    private var fired = false
    private var stable = false
    val ready get() = stable && candidateAt == null
    val inFlight get() = risingAt != null || candidateAt != null

    fun acceleration(time: Long, x: Float, y: Float, z: Float) {
        val magnitude = max(abs(x), max(abs(y), abs(z)))
        if (magnitude >= 2.5f) {
            accelerationPeak = if (accelerationAt == Long.MIN_VALUE || time - accelerationAt > 160_000_000)
                magnitude else max(accelerationPeak, magnitude)
            accelerationAt = time
        }
    }

    fun gyro(time: Long, forward: Float, sideways: Float, twist: Float): Boolean {
        if (fired || !listOf(forward, sideways, twist).all { it.isFinite() }) return false
        val previous = lastTime
        lastTime = time
        if (previous != 0L && (time <= previous || time - previous > 100_000_000)) {
            resetHold()
            return false
        }
        val dt = if (previous == 0L) 0f else (time - previous) / 1_000_000_000f
        val magnitude = max(abs(forward), max(abs(sideways), abs(twist)))
        val candidate = candidateAt
        if (candidate == null) {
            if (magnitude < 0.65f) {
                if (risingAt != null) resetHold()
                if (quietSince == null) quietSince = time
                if (time - quietSince!! >= 400_000_000) stable = true
                risingAt = null
                risingAngle = 0f
            } else if (stable && forward > 0f &&
                forward > max(abs(sideways), abs(twist)) * 1.8f) {
                if (risingAt == null) risingAt = time
                risingAngle += forward * dt
                if (time - risingAt!! > 140_000_000 || risingAngle > 0.14f) {
                    resetHold()
                } else if (forward >= 3.2f) {
                    candidateAt = time
                    lastAbove = time
                    angle = risingAngle
                    peak = forward
                }
            } else {
                resetHold()
            }
            return false
        }

        if (time - candidate > 320_000_000 || forward < -2.5f ||
            max(abs(sideways), abs(twist)) > max(2.5f, abs(forward) * 0.8f)) {
            resetHold()
            return false
        }
        angle += max(0f, forward) * dt
        peak = max(peak, forward)
        if (forward >= 2.4f) lastAbove = time
        if (forward < 1.4f) {
            // A nearly pure wrist rotation can have very little linear acceleration.
            // Use it as an impact veto, not a prerequisite that rejects that motion.
            val accelerationMatches = !requiresAcceleration ||
                accelerationAt < candidate - 100_000_000 || time - accelerationAt > 250_000_000 ||
                accelerationPeak < 28f
            val accepted = lastAbove - candidate >= 25_000_000 && angle in 0.20f..1.4f &&
                peak >= 3.2f && time - candidate <= 300_000_000 && accelerationMatches
            resetHold()
            if (accepted) fired = true
            return accepted
        }
        return false
    }

    private fun resetHold() {
        quietSince = null
        stable = false
        candidateAt = null
        risingAt = null
        risingAngle = 0f
        angle = 0f
        peak = 0f
    }
}

internal class AimTracker {
    private var center: Float? = null
    var landing: Double = 0.5
        private set

    fun update(azimuth: Float) {
        if (!azimuth.isFinite()) return
        val origin = center ?: azimuth.also { center = it }
        var delta = azimuth - origin
        while (delta > Math.PI) delta -= (2 * Math.PI).toFloat()
        while (delta < -Math.PI) delta += (2 * Math.PI).toFloat()
        // Phone and Mac face each other: the holder’s right lands on Mac left.
        landing = (0.5 - delta / (Math.PI / 2)).coerceIn(0.0, 1.0)
    }

    fun recenter() { center = null; landing = 0.5 }
}
