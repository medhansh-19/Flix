package com.flix.sender

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Size
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.zxing.client.android.Intents
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PairingScannerActivity : ComponentActivity() {
    companion object { const val ERROR = "com.flix.sender.SCAN_ERROR" }
    internal lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var lightButton: Button
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var binding = false
    private var delivered = false
    private var light = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) startCamera()
        else fail("Camera access is off. Allow it in Android settings, or use Scan from image.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(232, 237, 231)
        window.navigationBarColor = Color.rgb(232, 237, 231)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(232, 237, 231))
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
            fitsSystemWindows = true
        }
        root.addView(TextView(this).apply {
            text = "Scan the Mac pairing code"
            textSize = 22f
            setTextColor(Color.rgb(32, 44, 36))
            setPadding(0, 0, 0, 16)
        })
        preview = PreviewView(this).apply {
            // SurfaceView displays camera frames directly, independently of QR analysis.
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            contentDescription = "Live camera preview"
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    view.performClick()
                    focusAt(event.x, event.y)
                }
                true
            }
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        status = TextView(this).apply {
            text = "Include the entire square and white border. Tap the code to focus."
            setTextColor(Color.rgb(32, 44, 36))
            setPadding(0, 12, 0, 12)
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        val actions = LinearLayout(this)
        lightButton = Button(this).apply {
            text = "Light"
            isEnabled = false
            setOnClickListener {
                val current = camera ?: return@setOnClickListener
                light = !light
                current.cameraControl.enableTorch(light)
                text = if (light) "Light off" else "Light"
            }
        }
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            actions.addView(lightButton, LinearLayout.LayoutParams(0, -2, 1f))
        }
        actions.addView(Button(this).apply {
            text = "Cancel"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        setContentView(root)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        if (binding || delivered || isDestroyed) return
        binding = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (isDestroyed || isFinishing || delivered) return@addListener
            try {
                val current = future.get()
                provider = current
                val resolution = ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                ).build()
                val feed = Preview.Builder().setResolutionSelector(resolution).build()
                feed.setSurfaceProvider(preview.surfaceProvider)
                val decoder = PairingFrameDecoder()
                val frames = ImageAnalysis.Builder()
                    .setResolutionSelector(resolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis = frames
                frames.setAnalyzer(analysisExecutor) { image ->
                    val value = try {
                        val plane = image.planes[0]
                        decoder.decode(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
                    } catch (_: Exception) { null }
                    finally { image.close() }
                    if (value != null) runOnUiThread { acceptCode(value) }
                }
                val selector = if (current.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else CameraSelector.DEFAULT_FRONT_CAMERA
                camera = current.bindToLifecycle(this, selector, feed, frames)
                lightButton.isEnabled = camera?.cameraInfo?.hasFlashUnit() == true
                camera?.cameraInfo?.cameraState?.observe(this) { state ->
                    if (state.error != null) fail("Couldn't open the camera. Try Scan from image or pairing details.")
                }
                preview.previewStreamState.observe(this) { state ->
                    if (state == PreviewView.StreamState.STREAMING) {
                        focusAt(preview.width / 2f, preview.height / 2f)
                    }
                }
            } catch (_: Exception) {
                fail("Couldn't open the camera. Try Scan from image or pairing details.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun focusAt(x: Float, y: Float) {
        val point = preview.meteringPointFactory.createPoint(x, y)
        camera?.cameraControl?.startFocusAndMetering(
            FocusMeteringAction.Builder(point).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        )
    }

    private fun acceptCode(value: String) {
        if (delivered || isFinishing || isDestroyed) return
        try {
            PairingCode.parse(value)
            delivered = true
            analysis?.clearAnalyzer()
            setResult(RESULT_OK, Intent().putExtra(Intents.Scan.RESULT, value)
                .putExtra(Intents.Scan.RESULT_FORMAT, "QR_CODE"))
            finish()
        } catch (failure: Exception) {
            val message = failure.message ?: "Show a Flix pairing code from your Mac."
            if (status.text.toString() != message) status.text = message
        }
    }

    override fun onDestroy() {
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    private fun fail(message: String) {
        if (delivered || isFinishing || isDestroyed) return
        delivered = true
        setResult(RESULT_CANCELED, Intent().putExtra(ERROR, message))
        finish()
    }
}
