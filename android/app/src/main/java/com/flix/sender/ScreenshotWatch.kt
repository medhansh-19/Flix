package com.flix.sender

import android.Manifest
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** User-started companion; observes only newly saved screenshot media rows. */
internal object ScreenshotWatch {
    private val settingsOwners = mutableSetOf<Any>()
    val settingsOpen get() = settingsOwners.isNotEmpty()
    fun setSettingsVisible(owner: Any, visible: Boolean) {
        if (visible) settingsOwners.add(owner) else settingsOwners.remove(owner)
    }
    private var settingsUntil = 0L
    val previewsPaused get() = settingsOpen || android.os.SystemClock.elapsedRealtime() < settingsUntil
    fun enteringPermissionSettings() { settingsUntil = android.os.SystemClock.elapsedRealtime() + 90_000 }
    fun returningFromPermissionSettings() { settingsUntil = 0L }
    // This is a separate gate from SYSTEM_ALERT_WINDOW on sideloaded apps.
    fun restrictedSettingsBlocked(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return runCatching {
            @Suppress("DEPRECATION")
            val mode = context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
                "android:access_restricted_settings", android.os.Process.myUid(), context.packageName)
            mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
        }.getOrDefault(false)
    }
    // Android may retain the restricted-settings flag after overlay access has
    // already been granted. The public overlay API is the runtime authority;
    // use the restriction flag only to explain a denied setup request.
    fun overlayAllowed(context: Context) = Settings.canDrawOverlays(context)
    const val OPEN = "com.flix.sender.OPEN_SCREENSHOT"
    private const val REQUEST = "screenshot_request"
    private var pending: Pair<String, ScreenshotRequest>? = null
    fun previewIntent(context: Context, uri: Uri, send: Boolean, landing: Double = 0.5): Intent {
        val token = java.util.UUID.randomUUID().toString()
        pending = token to ScreenshotRequest(uri, send, landing, android.os.SystemClock.elapsedRealtime())
        return Intent(context, MainActivity::class.java).setAction(OPEN).putExtra(REQUEST, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    fun consume(intent: Intent): ScreenshotRequest? {
        if (intent.action != OPEN) return null
        val request = pending ?: return null
        if (intent.getStringExtra(REQUEST) != request.first) return null
        pending = null
        return request.second.takeIf { android.os.SystemClock.elapsedRealtime() - it.created <= 30_000 }
    }
    const val STOP = "stop_screenshot_preview"
    fun permission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
    fun photosAllowed(context: Context) = ContextCompat.checkSelfPermission(context, permission()) == PackageManager.PERMISSION_GRANTED
    fun enabled(context: Context) = context.getSharedPreferences("screenshots", 0).getBoolean("enabled", false)
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("screenshots", 0).edit().putBoolean("enabled", enabled).apply()
        if (enabled) resumeIfEnabled(context) else context.stopService(Intent(context, ScreenshotService::class.java))
    }
    fun resumeIfEnabled(context: Context) {
        if (!enabled(context)) return
        if (!photosAllowed(context) || !overlayAllowed(context)) {
            setEnabled(context, false)
            return
        }
        try {
            ContextCompat.startForegroundService(context, Intent(context, ScreenshotService::class.java))
        } catch (_: SecurityException) {
            setEnabled(context, false)
        } catch (_: IllegalStateException) {
            // Android can restrict foreground starts while the app is backgrounded.
            // Retry on the next foreground resume.
        }
    }
}

/** One-use capability prevents external intents from forging a swipe-up send. */
internal data class ScreenshotRequest(val uri: Uri, val send: Boolean, val landing: Double, val created: Long)

internal data class ScreenshotRow(val id: Long, val name: String, val path: String, val added: Long)
internal object ScreenshotFilter {
    fun matches(row: ScreenshotRow, startedSeconds: Long): Boolean = row.added >= startedSeconds &&
        (row.name.contains("screenshot", ignoreCase = true) || row.name.contains("screen_shot", ignoreCase = true) ||
            row.name.contains("screen-shot", ignoreCase = true) || row.path.split('/').any {
                it.equals("Screenshots", ignoreCase = true) || it.equals("Screen captures", ignoreCase = true)
            })
}

class ScreenshotService : Service() {
    companion object {
        private var current: ScreenshotService? = null
        val watching get() = current?.registered == true
        fun hidePreview() { current?.dismiss() }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private var card: View? = null
    private var baseline = Long.MAX_VALUE
    private val seen = linkedSetOf<Long>()
    private val startedSeconds = System.currentTimeMillis() / 1000
    private var scan: kotlinx.coroutines.Job? = null
    private var expiry: kotlinx.coroutines.Job? = null
    private var registered = false
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) { scheduleScan() }
    }

    override fun onCreate() {
        super.onCreate()
        current = this
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("screenshots", "Screenshot preview", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 41, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 42, Intent(this, ScreenshotService::class.java).setAction(ScreenshotWatch.STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "screenshots")
            .setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("Flix screenshot preview is on")
            .setContentText("Swipe up to send left, or drag across to choose a side. Swipe down to dismiss.")
            .setContentIntent(open).setOngoing(true).addAction(0, "Stop", stop).build()
        startForeground(41, notification)
        if (!ScreenshotWatch.enabled(this) || !ScreenshotWatch.photosAllowed(this) || !ScreenshotWatch.overlayAllowed(this)) {
            stopSelf(); return
        }
        scope.launch {
            try {
                baseline = withContext(Dispatchers.IO) {
                    contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
                        null, null, "${MediaStore.Images.Media._ID} DESC")?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
                }
                contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
                registered = true
                scheduleScan()
            } catch (_: Exception) { ScreenshotWatch.setEnabled(this@ScreenshotService, false) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ScreenshotWatch.STOP) ScreenshotWatch.setEnabled(this, false)
        return START_NOT_STICKY
    }

    private fun scheduleScan() {
        scan?.cancel()
        scan = scope.launch {
            delay(300) // Wait for the screenshot writer to commit IS_PENDING=0.
            try {
                val rows = withContext(Dispatchers.IO) { newScreenshots() }
                for (row in rows.sortedBy { it.id }) {
                    if (!seen.add(row.id)) continue
                    if (seen.size > 256) seen.remove(seen.first())
                    val unlocked = !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
                        getSystemService(PowerManager::class.java).isInteractive
                    if (unlocked && !ScreenshotWatch.previewsPaused) showPreview(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row.id))
                }
            } catch (_: SecurityException) { ScreenshotWatch.setEnabled(this@ScreenshotService, false) }
            catch (_: Exception) { /* A deleted or still-writing screenshot can be skipped. */ }
        }
    }

    private fun newScreenshots(): List<ScreenshotRow> {
        val path = if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA
        val selection = "${MediaStore.Images.Media._ID} > ?" + if (Build.VERSION.SDK_INT >= 29) " AND ${MediaStore.Images.Media.IS_PENDING} = 0" else ""
        return contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, path, MediaStore.Images.Media.DATE_ADDED),
            selection, arrayOf(baseline.toString()), "${MediaStore.Images.Media._ID} DESC")?.use { cursor ->
            buildList {
                var checked = 0
                while (checked++ < 32 && cursor.moveToNext()) {
                    val row = ScreenshotRow(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(), cursor.getLong(3))
                    if (ScreenshotFilter.matches(row, startedSeconds)) add(row)
                }
            }
        }.orEmpty()
    }

    private suspend fun showPreview(uri: Uri) {
        if (!ScreenshotWatch.overlayAllowed(this)) { ScreenshotWatch.setEnabled(this, false); return }
        val bitmap = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 420) }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        } ?: return
        if (ScreenshotWatch.previewsPaused) return
        dismiss()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { setColor(0xFFFAF9F3.toInt()); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0xFFCAD3C9.toInt()) }
            elevation = dp(8).toFloat()
        }
        layout.addView(ImageView(this).apply {
            setImageBitmap(bitmap); scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "New screenshot. Swipe up to send left, or drag across to choose a side. Swipe down to dismiss. Tap to edit."
        }, LinearLayout.LayoutParams(dp(136), dp(150)))
        val instructions = "↑ Send left · Drag to aim\n↓ Dismiss · Tap to edit"
        val caption = TextView(this).apply {
            text = instructions
            setTextColor(0xFF202C24.toInt())
            textSize = 11f
            minLines = 2
            setPadding(0, dp(8), 0, 0)
        }
        layout.addView(caption, LinearLayout.LayoutParams(dp(136), LinearLayout.LayoutParams.WRAP_CONTENT))
        fun open(landing: Double?) {
            // Start while the overlay is still visible; Android requires visible
            // user interaction to enter an activity from the background.
            try {
                startActivity(if (landing != null) ScreenshotWatch.previewIntent(this, uri, true, landing)
                    else Intent(this, ScreenshotEditorActivity::class.java).setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                dismiss()
            } catch (_: Exception) {
                dismiss()
                Toast.makeText(this, "Open Flix or share this screenshot to Flix.", Toast.LENGTH_LONG).show()
            }
        }
        layout.setOnClickListener { open(null) }
        val restingX = dp(16)
        val restingY = dp(100)
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
                setTitle("Flix screenshot preview")
                gravity = Gravity.BOTTOM or Gravity.LEFT
                x = restingX
                y = restingY
            }
        var downX = 0f
        var downY = 0f
        var startLeft = 0f
        var startTop = 0f
        var singleTouch = false
        val screen = Rect()
        val location = IntArray(2)

        fun moveWindow(x: Int, y: Int) {
            if (params.x == x && params.y == y) return
            params.x = x
            params.y = y
            if (layout.isAttachedToWindow) windows.updateViewLayout(layout, params)
        }

        fun resetDrag() {
            caption.text = instructions
            moveWindow(restingX, restingY)
        }

        layout.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    view.getLocationOnScreen(location)
                    startLeft = location[0].toFloat()
                    startTop = location[1].toFloat()
                    if (Build.VERSION.SDK_INT >= 30) {
                        screen.set(windows.maximumWindowMetrics.bounds)
                    } else {
                        @Suppress("DEPRECATION")
                        val size = Point().also { windows.defaultDisplay.getRealSize(it) }
                        screen.set(0, 0, size.x, size.y)
                    }
                    singleTouch = true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (!singleTouch) return@setOnTouchListener true
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val left = (startLeft + dx).coerceIn(
                        screen.left.toFloat(), maxOf(screen.left, screen.right - view.width).toFloat())
                    val top = (startTop + dy).coerceIn(
                        screen.top.toFloat(), maxOf(screen.top, screen.bottom - view.height).toFloat())
                    val drop = screenshotPreviewDrop(
                        startLeft + view.width / 2f, left + view.width / 2f,
                        screen.left.toFloat(), screen.width().toFloat(),
                        dx, dy, dp(48).toFloat(), dp(12).toFloat(),
                    )
                    if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        // Move the window itself so the card stays visible outside its starting bounds.
                        moveWindow(restingX + (left - startLeft).roundToInt(),
                            restingY - (top - startTop).roundToInt())
                        caption.text = when (drop) {
                            ScreenshotPreviewDrop.Dismiss -> "Release to dismiss"
                            ScreenshotPreviewDrop.Edit, ScreenshotPreviewDrop.Cancel -> instructions
                            else -> "Release for ${drop.label}"
                        }
                    } else {
                        singleTouch = false
                        when (drop) {
                            ScreenshotPreviewDrop.Dismiss -> dismiss()
                            ScreenshotPreviewDrop.Edit -> view.performClick()
                            ScreenshotPreviewDrop.Cancel -> resetDrag()
                            else -> open(drop.landing)
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    singleTouch = false
                    resetDrag()
                }
            }
            true
        }
        try {
            windows.addView(layout, params)
            card = layout
            expiry = scope.launch { delay(20_000); dismiss() }
        } catch (_: Exception) { ScreenshotWatch.setEnabled(this, false) }
    }

    private fun dismiss() {
        expiry?.cancel(); expiry = null
        card?.let { runCatching { windows.removeView(it) } }
        card = null
    }
    override fun onDestroy() {
        if (current === this) current = null
        if (registered) contentResolver.unregisterContentObserver(observer)
        dismiss(); scope.cancel()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
