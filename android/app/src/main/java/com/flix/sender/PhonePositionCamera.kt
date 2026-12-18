package com.flix.sender

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.Decoder
import com.google.zxing.qrcode.decoder.QRCodeDecoderMetaData
import com.google.zxing.qrcode.detector.Detector
import kotlin.math.abs

/** Foreground-only camera. Frames remain in memory on this phone. */
internal class PhonePositionCamera(private val context: Context, private val mac: String,
    private val texture: SurfaceTexture, private val displayDegrees: Int,
    private val configurePreview: (Size, Int) -> Unit,
    private val report: (Double?, String) -> Unit) {
    private var worker: HandlerThread? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    @Volatile private var closed = true
    private val main = Handler(context.mainLooper)
    private val stable = PositionStability()
    private var lastFrame = 0L

    fun start() {
        if (!closed) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            report(null, "Allow camera access to track the Mac marker."); return
        }
        closed = false
        val thread = HandlerThread("Flix phone position").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        try {
            val manager = context.getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.sortedBy { if (it == "0") "" else it }.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: error("No rear camera is available.")
            val info = manager.getCameraCharacteristics(id)
            val sizes = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputSizes(ImageFormat.YUV_420_888)
            val size = sizes.filter { it.width in 640..1440 && it.height <= 1080 }.minByOrNull {
                abs(it.width*it.height - 1280*720)
            } ?: sizes.minBy { abs(it.width*it.height-1280*720) }
            val active = info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]!!
            val aspect = size.width.toDouble()/size.height
            val cropW = minOf(active.width().toDouble(),active.height()*aspect)
            val cropH = cropW/aspect
            val left = active.left+(active.width()-cropW)/2
            val top = active.top+(active.height()-cropH)/2
            val intrinsics = info[CameraCharacteristics.LENS_INTRINSIC_CALIBRATION]
            val physical = info[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
            val pixels = info[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE]
            val focal = info[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
            val fx = intrinsics?.get(0)?.toDouble() ?: (if (physical != null && pixels != null && focal != null)
                focal/physical.width*pixels.width.toDouble() else active.width()*.9)
            val fy = intrinsics?.get(1)?.toDouble() ?: (if (physical != null && pixels != null && focal != null)
                focal/physical.height*pixels.height.toDouble() else fx)
            val cx = intrinsics?.get(2)?.toDouble() ?: active.exactCenterX().toDouble()
            val cy = intrinsics?.get(3)?.toDouble() ?: active.exactCenterY().toDouble()
            val lens = CameraLens(fx*size.width/cropW,fy*size.height/cropH,
                (cx-left)*size.width/cropW,(cy-top)*size.height/cropH)
            val rotation = ((info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90)-displayDegrees+360)%360
            texture.setDefaultBufferSize(size.width, size.height)
            configurePreview(size, rotation)
            val preview = Surface(texture).also { previewSurface = it }
            val input = ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,2).also { reader=it }
            input.setOnImageAvailableListener({ source ->
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now=SystemClock.elapsedRealtime()
                    if (closed || now-lastFrame<140) return@setOnImageAvailableListener
                    lastFrame=now
                    val plane=image.planes[0]; val buffer=plane.buffer; val offset=buffer.position()
                    val bytes = ByteArray(image.width * image.height)
                    for (row in 0 until image.height) {
                        if (plane.pixelStride == 1) {
                            buffer.position(offset + row * plane.rowStride)
                            buffer.get(bytes, row * image.width, image.width)
                        } else {
                            for (x in 0 until image.width) {
                                bytes[row * image.width + x] =
                                    buffer.get(offset + row * plane.rowStride + x * plane.pixelStride)
                            }
                        }
                    }
                    var landing:Double?=null
                    var message="Find the marker. On Mac: Flix → Show Phone Position Marker."
                    try {
                        val bitmap=BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(bytes,image.width,image.height,0,0,image.width,image.height,false)))
                        val detected=Detector(bitmap.blackMatrix).detect()
                        val decoded=Decoder().decode(detected.bits)
                        val marker=MacPositionMarker.parse(decoded.text,mac)
                        val mirrored=(decoded.other as? QRCodeDecoderMetaData)?.isMirrored == true
                        if(marker==null) message="This marker does not belong to your paired Mac."
                        else if(detected.points.size!=4 || mirrored) message="Move closer and keep the full marker visible."
                        else {
                            val raw=PhonePositionMath.landing(detected.points.map { ImagePoint(it.x.toDouble(),it.y.toDouble()) },
                                detected.bits.width,lens,marker.screenWidth)
                            landing=raw?.let { stable.update(it,now) }
                            message=if(landing!=null) "Tracking physical phone position · approximate" else "Hold steady while the position settles."
                        }
                    } catch (_: Exception) { }
                    main.post { if (!closed) report(landing, message) }
                } catch (_: Exception) { main.post { if(!closed) report(null, "Couldn’t read the camera. Close tracking and try again.") } }
                finally { image.close() }
            },handler)
            @Suppress("MissingPermission")
            manager.openCamera(id,object:CameraDevice.StateCallback(){
                override fun onOpened(camera:CameraDevice){
                    if(closed){camera.close();return};device=camera
                    @Suppress("DEPRECATION")
                    camera.createCaptureSession(listOf(preview, input.surface),object:CameraCaptureSession.StateCallback(){
                        override fun onConfigured(config:CameraCaptureSession){
                            if(closed){config.close();return};session=config
                            try {
                                val request=camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(preview)
                                    addTarget(input.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                                    if (Build.VERSION.SDK_INT>=30 && info[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.contains(1f)==true)
                                        set(CaptureRequest.CONTROL_ZOOM_RATIO,1f)
                                }
                                config.setRepeatingRequest(request.build(),null,handler)
                            } catch (_:Exception){main.post{if(!closed)report(null, "Couldn’t start the rear camera.")}}
                        }
                        override fun onConfigureFailed(config:CameraCaptureSession){main.post{if(!closed)report(null, "This camera configuration is unavailable.")}}
                    },handler)
                }
                override fun onDisconnected(camera:CameraDevice){camera.close();main.post{if(!closed)report(null, "Camera disconnected. Reopen tracking.")}}
                override fun onError(camera:CameraDevice,error:Int){camera.close();main.post{if(!closed)report(null, "Camera unavailable. Close other camera apps and try again.")}}
            },handler)
        } catch (failure:Exception){report(null, failure.message ?: "Couldn’t open the camera.");stop()}
    }
    fun stop(){
        closed=true
        session?.close();session=null;device?.close();device=null;reader?.close();reader=null
        previewSurface?.release(); previewSurface = null
        worker?.quitSafely();worker=null
        main.removeCallbacksAndMessages(null)
    }
}
