package com.flix.sender

import org.junit.Assert.*
import org.junit.Test

class FlickDetectorTest {
    private class Replay(acceleration: Boolean = false) {
        val detector = FlickDetector(acceleration)
        var time = 1_000_000_000L
        var sends = 0
        fun sample(forward: Float, side: Float = 0f, twist: Float = 0f, acceleration: Float? = null) {
            time += 10_000_000
            acceleration?.let { detector.acceleration(time, 0f, it, 0f) }
            if (detector.gyro(time, forward, side, twist)) sends++
        }
        fun hold() { repeat(70) { sample(0.08f, 0.05f, -0.03f) } }
        fun flick(peak: Float = 5f, acceleration: Float? = null) {
            repeat(7) { sample(peak, acceleration = acceleration) }
            sample(1f)
            sample(0f)
        }
    }

    @Test fun recognizesTwentySyntheticDeliberateFlicksAndFiresOncePerArm() {
        repeat(20) { index ->
            val replay = Replay()
            replay.hold()
            replay.flick(4.6f + index * 0.06f)
            assertEquals("Fixture $index", 1, replay.sends)
            replay.hold()
            repeat(5) { replay.flick() }
            assertEquals("Duplicate send", 1, replay.sends)
        }
    }

    @Test fun recognizesAContinuousRampRatherThanRequiringAnInstantaneousSpike() {
        val replay = Replay()
        replay.hold()
        for (speed in listOf(0.9f, 2f, 3.8f, 4.8f, 5.5f, 5.8f, 5.2f, 3.8f, 2f, 1f, 0f)) {
            replay.sample(speed)
        }
        assertEquals(1, replay.sends)
        val reposition = Replay()
        reposition.hold()
        for (speed in listOf(0.8f, 1f, 1.2f, 1.5f, 2f, 2.5f, 3f, 3.2f, 3.5f, 3.9f, 4.7f, 5.1f, 0f)) {
            reposition.sample(speed)
        }
        assertEquals("Slowly bringing the phone into place must not arm an impulse", 0, reposition.sends)
    }

    @Test fun rejectsThirtySyntheticOrdinaryRepositioningTraces() {
        repeat(30) { index ->
            val replay = Replay()
            replay.hold()
            when (index % 6) {
                0 -> repeat(160) { replay.sample(1.2f) } // slow re-aim
                1 -> repeat(160) { replay.sample(0f, side = 5f) } // turn sideways
                2 -> repeat(160) { replay.sample(0f, twist = 5f) }
                3 -> { replay.sample(9f); replay.sample(0f) } // single sensor spike
                4 -> { repeat(60) { replay.sample(5f) }; replay.sample(0f) } // rotate, don't flick
                else -> { repeat(7) { replay.sample(-6f) }; replay.sample(0f) } // opposite direction
            }
            assertEquals("Ordinary fixture $index", 0, replay.sends)
        }
    }

    @Test fun requiresQuietHoldAndRejectsDiagonalAndSensorGaps() {
        val unarmed = Replay()
        unarmed.flick()
        assertEquals(0, unarmed.sends)
        val diagonal = Replay()
        diagonal.hold()
        repeat(7) { diagonal.sample(6f, 5f) }
        diagonal.sample(0f)
        assertEquals(0, diagonal.sends)
        val gap = Replay()
        gap.hold()
        gap.time += 250_000_000
        gap.flick()
        assertEquals(0, gap.sends)
    }

    @Test fun acceptsPureWristRotationButRejectsHardImpacts() {
        val corroborated = Replay(true).apply { hold(); flick(acceleration = 4f) }
        assertEquals(1, corroborated.sends)
        val missing = Replay(true).apply { hold(); flick() }
        assertEquals("A wrist rotation need not produce a linear acceleration pulse", 1, missing.sends)
        val impact = Replay(true).apply { hold(); flick(acceleration = 32f) }
        assertEquals(0, impact.sends)
        val decayingImpact = Replay(true).apply {
            hold()
            detector.acceleration(time, 0f, 32f, 0f)
            flick(acceleration = 4f)
        }
        assertEquals("A decaying impact must not erase its hard peak", 0, decayingImpact.sends)
    }

    @Test fun recognizesGentlerFlicksAndReportsWhenReady() {
        val replay = Replay(true)
        assertFalse(replay.detector.ready)
        replay.hold()
        assertTrue(replay.detector.ready)
        repeat(9) { replay.sample(3.4f) }
        replay.sample(1f)
        assertEquals(1, replay.sends)
        assertFalse(replay.detector.ready)
    }

    @Test fun headingSurvivesFlatAndUprightPitchWithoutMovingLanding() {
        // Matrix columns are device right, top and screen normal in world space.
        for (degrees in listOf(0, 30, 60, 89, 90)) {
            val pitch = Math.toRadians(degrees.toDouble())
            val c = kotlin.math.cos(pitch).toFloat()
            val s = kotlin.math.sin(pitch).toFloat()
            val matrix = floatArrayOf(1f, 0f, 0f, 0f, c, -s, 0f, s, c)
            assertEquals("Pitch $degrees", 0f, AimHeading.fromMatrix(matrix)!!, 0.001f)
        }
        val yaw = 0.6f
        val c = kotlin.math.cos(yaw); val s = kotlin.math.sin(yaw)
        val uprightRight = floatArrayOf(c, 0f, -s, -s, 0f, -c, 0f, 1f, 0f)
        assertEquals(yaw, AimHeading.fromMatrix(uprightRight)!!, 0.001f)
    }

    @Test fun phoneRightLandsOnMacLeftAndPhoneLeftOnMacRight() {
        val aim = AimTracker()
        aim.update(0f)
        aim.update((Math.PI / 4).toFloat())
        assertEquals("Phone right → Mac left", 0.0, aim.landing, 0.001)
        aim.update(-(Math.PI / 4).toFloat())
        assertEquals("Phone left → Mac right", 1.0, aim.landing, 0.001)
        aim.update(0f)
        assertEquals(0.5, aim.landing, 0.001)
    }

    @Test fun relativeAimWrapsAroundAndClampsAtEdges() {
        val aim = AimTracker()
        aim.update(3.05f)
        assertEquals(0.5, aim.landing, 0.001)
        aim.update(-3.0f)
        assertTrue(aim.landing < 0.5 && aim.landing > 0.3)
        aim.update(1.0f)
        assertEquals(1.0, aim.landing, 0.001)
        aim.recenter()
        aim.update(0f)
        aim.update(1f)
        assertEquals(0.0, aim.landing, 0.001)
    }
}
