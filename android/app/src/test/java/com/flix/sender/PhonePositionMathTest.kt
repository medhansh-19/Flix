package com.flix.sender

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PhonePositionMathTest {
    private val lens=CameraLens(1000.0,1000.0,640.0,360.0)
    private fun project(dx:Double,yaw:Double,n:Int=37):List<ImagePoint>{
        val center=n/2.0
        val points=listOf(ImagePoint(3.5,n-3.5),ImagePoint(3.5,3.5),ImagePoint(n-3.5,3.5),ImagePoint(n-6.5,n-6.5))
        return points.map{
            val x=it.x-center-dx;val y=it.y-center;val z=100.0
            val u=cos(yaw)*x+sin(yaw)*z
            val v=y
            val depth=-sin(yaw)*x+cos(yaw)*z
            ImagePoint(lens.fx*u/depth+lens.cx,lens.fy*v/depth+lens.cy)
        }
    }
    @Test fun separatesPhysicalTranslationFromCameraTurning(){
        for(n in listOf(25,37,57)) for(dx in listOf(-40.0,-15.0,0.0,15.0,40.0)) for(yaw in listOf(-.45,0.0,.45)){
            val value=PhonePositionMath.landing(project(dx,yaw,n),n,lens,4.0)
            assertNotNull("$n/$dx/$yaw",value)
            assertEquals("Turning must not masquerade as translation",(.5+dx/(4*(n+8))).coerceIn(0.0,1.0),value!!,1e-7)
        }
    }
    @Test fun validatesReferenceAndRejectsUnusableGeometry(){
        val pin="a".repeat(64)
        assertNotNull(MacPositionMarker.parse("flix-position:1:$pin:4.600000",pin))
        assertEquals(4.6, MacPositionMarker.parse("FLIXPOS:2:${"A".repeat(16)}:4600", pin)!!.screenWidth, 0.001)
        assertNull(MacPositionMarker.parse("FLIXPOS:2:${"B".repeat(16)}:4600", pin))
        assertNull(MacPositionMarker.parse("flix-position:1:${"b".repeat(64)}:4.6",pin))
        assertNull(MacPositionMarker.parse("flix-position:1:$pin:NaN",pin))
        assertNull(PhonePositionMath.landing(List(4){ImagePoint(1.0,1.0)},37,lens,4.0))
        assertNull(PhonePositionMath.landing(project(0.0,0.0).take(3),37,lens,4.0))
    }
    @Test fun compactMarkerProvidesFourPosePoints() {
        val pin = "a".repeat(64)
        val payload = "FLIXPOS:2:${"A".repeat(16)}:4600"
        val encoded = com.google.zxing.qrcode.QRCodeWriter().encode(
            payload, com.google.zxing.BarcodeFormat.QR_CODE, 480, 480,
            mapOf(com.google.zxing.EncodeHintType.ERROR_CORRECTION to "M"),
        )
        val detected = com.google.zxing.qrcode.detector.Detector(encoded).detect()
        val decoded = com.google.zxing.qrcode.decoder.Decoder().decode(detected.bits)
        val marker = MacPositionMarker.parse(decoded.text, pin)!!
        assertEquals(4, detected.points.size)
        val landing = PhonePositionMath.landing(
            detected.points.map { ImagePoint(it.x.toDouble(), it.y.toDouble()) },
            detected.bits.width, CameraLens(560.0, 560.0, 240.0, 240.0), marker.screenWidth,
        )
        assertEquals(.5, landing!!, .01)
    }

    @Test fun requiresSeveralStableSamplesAndResetsAfterLoss(){
        val tracker=PositionStability()
        assertNull(tracker.update(.2,1000))
        assertNull(tracker.update(.21,1150))
        assertNotNull(tracker.update(.19,1300))
        assertNull(tracker.update(.9,2000))
        assertNull(tracker.update(.91,2150))
        assertNotNull(tracker.update(.89,2300))
    }
}
