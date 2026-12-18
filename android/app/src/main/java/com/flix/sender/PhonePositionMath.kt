package com.flix.sender

import kotlin.math.abs
import kotlin.math.sqrt

internal data class ImagePoint(val x: Double, val y: Double)
internal data class CameraLens(val fx: Double, val fy: Double, val cx: Double, val cy: Double)
internal data class MacPositionMarker(val fingerprint: String, val screenWidth: Double) {
    companion object {
        fun parse(text: String, expectedMac: String): MacPositionMarker? = runCatching {
            val fields = text.split(':')
            require(fields.size == 4 && fingerprintPattern.matches(expectedMac))
            val ratio = when {
                fields[0] == "FLIXPOS" && fields[1] == "2" -> {
                    require(fields[2] == expectedMac.take(16).uppercase(java.util.Locale.ROOT))
                    fields[3].toInt() / 1_000.0
                }
                fields[0] == "flix-position" && fields[1] == "1" -> {
                    require(fields[2] == expectedMac)
                    fields[3].toDouble()
                }
                else -> error("Unrecognized marker")
            }
            require(ratio.isFinite() && ratio in 1.0..30.0)
            MacPositionMarker(expectedMac, ratio)
        }.getOrNull()
    }
}

/** Planar pose from QR finder/alignment centers, in raw camera image coordinates.
 * Unlike image-centroid steering this separates camera rotation from translation.
 */
internal object PhonePositionMath {
    fun landing(points: List<ImagePoint>, modules: Int, lens: CameraLens, screenWidth: Double): Double? {
        if (points.size != 4 || modules !in 25..177 || (modules - 21) % 4 != 0 ||
            listOf(lens.fx, lens.fy, screenWidth).any { !it.isFinite() || it <= 0 } ||
            points.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        val n = modules.toDouble()
        // ZXing: bottom-left finder, top-left finder, top-right finder, alignment.
        val world = listOf(ImagePoint(3.5, n - 3.5), ImagePoint(3.5, 3.5),
            ImagePoint(n - 3.5, 3.5), ImagePoint(n - 6.5, n - 6.5))
        val rows = Array(8) { DoubleArray(9) }
        for (i in 0..3) {
            val x = world[i].x; val y = world[i].y
            val u = (points[i].x - lens.cx) / lens.fx; val v = (points[i].y - lens.cy) / lens.fy
            rows[2*i] = doubleArrayOf(x,y,1.0,0.0,0.0,0.0,-u*x,-u*y,u)
            rows[2*i+1] = doubleArrayOf(0.0,0.0,0.0,x,y,1.0,-v*x,-v*y,v)
        }
        for (c in 0..7) {
            val pivot = (c..7).maxBy { abs(rows[it][c]) }
            if (abs(rows[pivot][c]) < 1e-10) return null
            val swap = rows[c]; rows[c] = rows[pivot]; rows[pivot] = swap
            val scale = rows[c][c]
            for (j in c..8) rows[c][j] /= scale
            for (r in 0..7) if (r != c) {
                val factor = rows[r][c]
                for (j in c..8) rows[r][j] -= factor * rows[c][j]
            }
        }
        val h = DoubleArray(8) { rows[it][8] }
        val a = doubleArrayOf(h[0],h[3],h[6]); val b = doubleArrayOf(h[1],h[4],h[7])
        val t = doubleArrayOf(h[2],h[5],1.0)
        fun dot(x: DoubleArray,y: DoubleArray) = x.indices.sumOf { x[it]*y[it] }
        val na = sqrt(dot(a,a)); val nb = sqrt(dot(b,b))
        if (na < 1e-8 || nb < 1e-8 || na/nb !in .7..1.4 || abs(dot(a,b)/(na*nb)) > .25) return null
        val scale = 2/(na+nb)
        val r1 = DoubleArray(3) { a[it]/na }
        val cameraX = -dot(r1,t)*scale
        val position = .5 + (cameraX - n/2)/(screenWidth*(n+8))
        return position.takeIf { it.isFinite() && it in -2.0..3.0 }?.coerceIn(0.0,1.0)
    }
}

internal class PositionStability {
    private val samples = ArrayDeque<Double>()
    private var smoothed: Double? = null
    var lastSeen = 0L
        private set
    fun update(value: Double, time: Long): Double? {
        if (!value.isFinite()) return null
        if (time - lastSeen > 500) { samples.clear(); smoothed = null }
        lastSeen = time
        samples.addLast(value); if (samples.size > 5) samples.removeFirst()
        if (samples.size < 3 || samples.max()-samples.min() > .15) return null
        val median = samples.sorted()[samples.size/2]
        val filtered = smoothed?.let { it*.6+median*.4 } ?: median
        smoothed = filtered
        return filtered
    }
}
