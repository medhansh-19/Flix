package com.flix.sender

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

class PhonePositionActivity:ComponentActivity(){
    private var camera:PhonePositionCamera?=null
    private var previewView: TextureView? = null
    private var previewSize: Size? = null
    private var previewRotation = 0
    private var landing by mutableStateOf<Double?>(null)
    private var status by mutableStateOf("Camera is off.")
    private var lastSeen by mutableLongStateOf(0)
    private val owner=Any()
    private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){ allowed->
        if(allowed) previewView?.post { startCamera() } else status="Camera access is off. You can close, or deliberately send centered."
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle=SystemBarStyle.dark(android.graphics.Color.BLACK),navigationBarStyle=SystemBarStyle.dark(android.graphics.Color.BLACK))
        setContent{
            MaterialTheme(colorScheme=darkColorScheme()){
                var now by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
                LaunchedEffect(Unit){while(true){delay(100);now=SystemClock.elapsedRealtime()}}
                val valid=landing!=null && now-lastSeen<500
                Surface(Modifier.fillMaxSize()){
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Phone position",style=MaterialTheme.typography.headlineMedium)
                        Text("On your Mac: Flix → Show Phone Position Marker. Point the rear camera at it, then move your phone sideways. Keep the full marker visible.")
                        AndroidView(
                            factory = { context ->
                                TextureView(context).apply {
                                    contentDescription = "Live rear camera"
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                                            startCamera()
                                        }
                                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                                            layoutPreview()
                                        }
                                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                                            stopCamera()
                                            return true
                                        }
                                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                                    }
                                    previewView = this
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        Text(if(!valid && landing!=null) "Marker lost. Bring it back into view." else status)
                        Text(if(valid) "Mac landing: ${(landing!!*100).toInt()}% from the left" else "No position committed")
                        Canvas(Modifier.fillMaxWidth().height(32.dp)){
                            drawLine(Color.Gray,Offset(0f,size.height/2),Offset(size.width,size.height/2),3.dp.toPx())
                            if(valid) drawCircle(Color.White,7.dp.toPx(),Offset(7.dp.toPx()+(size.width-14.dp.toPx())*landing!!.toFloat(),size.height/2))
                        }
                        Button(onClick={if(valid && SystemClock.elapsedRealtime()-lastSeen<500)complete(landing!!)},enabled=valid,modifier=Modifier.fillMaxWidth()){Text("Send at this position")}
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            TextButton(onClick={finish()}){Text("Cancel")}
                            TextButton(onClick={complete(.5)}){Text("Send centered")}
                        }
                        Text("No flick required. Camera frames stay on this phone and are not saved.",style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)permission.launch(Manifest.permission.CAMERA)
    }
    private fun complete(value:Double){
        setResult(Activity.RESULT_OK,Intent().putExtra("landing",value).putExtra("item",intent.getStringExtra("item")))
        finish()
    }
    private fun startCamera(){
        if (camera != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val texture = previewView?.surfaceTexture ?: return
        val mac=intent.getStringExtra("mac") ?: return
        @Suppress("DEPRECATION")
        val degrees=when(windowManager.defaultDisplay.rotation){Surface.ROTATION_90->90;Surface.ROTATION_180->180;Surface.ROTATION_270->270;else->0}
        camera = PhonePositionCamera(this, mac, texture, degrees, { size, rotation ->
            previewSize = size
            previewRotation = rotation
            layoutPreview()
        }) { value, message ->
            status = message
            landing = value
            if (value != null) lastSeen = SystemClock.elapsedRealtime()
        }.also { it.start() }
    }

    private fun layoutPreview() {
        val view = previewView ?: return
        val size = previewSize ?: return
        if (view.width == 0 || view.height == 0) return
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        val quarterTurn = previewRotation % 180 != 0
        val rotatedWidth = if (quarterTurn) size.height else size.width
        val rotatedHeight = if (quarterTurn) size.width else size.height
        val scale = minOf(width / rotatedWidth, height / rotatedHeight)
        val transform = Matrix().apply {
            postTranslate(-width / 2, -height / 2)
            postScale(size.width * scale / width, size.height * scale / height)
            postRotate(previewRotation.toFloat())
            postTranslate(width / 2, height / 2)
        }
        view.setTransform(transform)
    }

    private fun stopCamera() {
        camera?.stop()
        camera = null
        landing = null
    }

    override fun onResume() {
        super.onResume()
        ScreenshotWatch.setSettingsVisible(owner, true)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            previewView?.post { startCamera() }
        }
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }
    override fun onStop(){ScreenshotWatch.setSettingsVisible(owner,false);super.onStop()}
    override fun onDestroy(){ScreenshotWatch.setSettingsVisible(owner,false);super.onDestroy()}
}
