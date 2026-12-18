package com.flix.sender

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Only dismisses the verified SystemUI screenshot card, never other windows. */
class ScreenshotDismissService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempts = 0
    private val dismissPreview = object : Runnable {
        override fun run() {
            if (!shouldDismiss()) return
            val root = rootInActiveWindow
            val screenshot = root?.packageName?.toString() == "com.android.systemui" &&
                root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/screenshot_preview").isNotEmpty()
            val dismissed = if (screenshot) root?.findAccessibilityNodeInfosByViewId("com.android.systemui:id/screenshot_dismiss_button")
                ?.firstOrNull { it.isVisibleToUser && it.isClickable }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true else false
            // SystemUI inflates and animates its controls after adding the window.
            if (!dismissed && ++attempts < 6) handler.postDelayed(this, 100)
        }
    }
    private fun shouldDismiss() = ScreenshotService.watching && ScreenshotWatch.enabled(this) && !ScreenshotWatch.previewsPaused && requested(this)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != "com.android.systemui" || !shouldDismiss()) return
        attempts = 0
        handler.removeCallbacks(dismissPreview)
        handler.postDelayed(dismissPreview, 40)
    }
    override fun onInterrupt() { handler.removeCallbacks(dismissPreview) }
    override fun onDestroy() { handler.removeCallbacks(dismissPreview); super.onDestroy() }

    companion object {
        fun requested(context: Context) = context.getSharedPreferences("screenshots", 0).getBoolean("hide-system-preview", false)
        fun request(context: Context, value: Boolean) {
            context.getSharedPreferences("screenshots", 0).edit().putBoolean("hide-system-preview", value).apply()
        }
        fun enabled(context: Context): Boolean {
            val component = ComponentName(context, ScreenshotDismissService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
        }
    }
}
