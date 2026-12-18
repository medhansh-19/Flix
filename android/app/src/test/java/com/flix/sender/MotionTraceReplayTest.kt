package com.flix.sender

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in real-phone validation. Filenames must be flick-*.csv or ordinary-*.csv. */
class MotionTraceReplayTest {
    @Test fun replayLabeledPortraitPhoneTraces() {
        val root = System.getenv("FLIX_FLICK_TRACE_DIR")?.let(::File)
        assumeTrue("No labeled physical-phone traces supplied", root?.isDirectory == true)
        val flicks = root!!.listFiles()!!.filter { it.name.startsWith("flick-") && it.extension == "csv" }
        val ordinary = root.listFiles()!!.filter { it.name.startsWith("ordinary-") && it.extension == "csv" }
        assertTrue("Capture at least 20 deliberate flicks", flicks.size >= 20)
        assertTrue("Capture at least 30 ordinary movements", ordinary.size >= 30)

        fun replay(file: File): Int {
            val rows = file.readLines().drop(1).map { it.split(',') }
            val detector = FlickDetector(rows.any { it.getOrNull(1) == "10" })
            var sends = 0
            for (row in rows) {
                val time = row[0].toLong()
                val x = row[2].toFloat()
                val y = row[3].toFloat()
                val z = row[4].toFloat()
                when (row[1].toInt()) {
                    10 -> detector.acceleration(time, x, y, z)
                    4 -> if (detector.gyro(time, -x, -y, z)) sends++
                }
            }
            assertTrue("Duplicate send: ${file.name}", sends <= 1)
            return sends
        }
        val recognized = flicks.sumOf(::replay)
        val accidental = ordinary.sumOf(::replay)
        println("Physical traces: $recognized/${flicks.size} deliberate, $accidental/${ordinary.size} accidental")
        assertTrue("Recognize at least 95% of deliberate flicks", recognized.toDouble() / flicks.size >= 0.95)
        assertEquals("No ordinary movements may send", 0, accidental)
    }
}
