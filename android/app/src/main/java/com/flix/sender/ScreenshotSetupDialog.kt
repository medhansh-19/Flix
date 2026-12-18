package com.flix.sender

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@Composable
internal fun ScreenshotSetupDialog(close: () -> Unit) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf(ScreenshotWatch.photosAllowed(context)) }
    var overlay by remember { mutableStateOf(ScreenshotWatch.overlayAllowed(context)) }
    var restricted by remember { mutableStateOf(ScreenshotWatch.restrictedSettingsBlocked(context)) }
    var attemptedOverlay by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf<String?>(null) }
    val pauseOwner = remember { Any() }
    // Our own floating card must not cover Android's permission controls.
    DisposableEffect(Unit) {
        ScreenshotWatch.setSettingsVisible(pauseOwner, true)
        ScreenshotService.hidePreview()
        onDispose { ScreenshotWatch.setSettingsVisible(pauseOwner, false) }
    }
    fun openSettings(action: String) {
        settingsError = null
        ScreenshotWatch.enteringPermissionSettings()
        runCatching { context.startActivity(Intent(action, Uri.parse("package:${context.packageName}"))) }
            .onFailure { settingsError = "Open Android Settings → Apps → Flix to change permissions." }
    }
    var hideSystem by remember { mutableStateOf(ScreenshotDismissService.requested(context)) }
    var replacementEnabled by remember { mutableStateOf(ScreenshotDismissService.enabled(context)) }
    var enabled by remember { mutableStateOf(ScreenshotWatch.enabled(context)) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        photos = ScreenshotWatch.photosAllowed(context)
        denied = !photos
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { ScreenshotWatch.setSettingsVisible(pauseOwner, false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ScreenshotWatch.setSettingsVisible(pauseOwner, true)
        ScreenshotWatch.returningFromPermissionSettings()
        photos = ScreenshotWatch.photosAllowed(context)
        restricted = ScreenshotWatch.restrictedSettingsBlocked(context)
        overlay = ScreenshotWatch.overlayAllowed(context)
        if (attemptedOverlay && !overlay) showHelp = true
        enabled = ScreenshotWatch.enabled(context)
        replacementEnabled = ScreenshotDismissService.enabled(context)
    }
    AlertDialog(onDismissRequest = close, title = { Text("Screenshot preview") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Keep Flix ready while you use other apps. Each new screenshot gets a small Flix preview: swipe up to send to Mac left or drag across and release for center or right. Swipe down to dismiss or tap to edit.")
            Text("The Flix preview appears on the left for 20 seconds. To remove the duplicate Android preview, enable the optional replacement below.")
            TextButton(onClick = {
                hideSystem = !hideSystem
                ScreenshotDismissService.request(context, hideSystem)
            }) { Text(if (hideSystem) "Hide Android preview: on" else "Hide Android preview: off") }
            if (hideSystem) {
                Text(if (replacementEnabled) "Replacement helper is enabled." else "Enable Flix screenshot preview replacement in Accessibility. The helper only presses System UI’s Dismiss screenshot control; Android may briefly show its preview first.")
                if (!replacementEnabled) {
                    Text("If Android blocks this helper, open Flix app info → ⋮ → Allow restricted settings, complete its confirmation, then return to Accessibility.")
                    TextButton(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("Open Flix app info") }
                }
                TextButton(onClick = {
                    ScreenshotWatch.enteringPermissionSettings()
                    val intent = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                        .putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(context, ScreenshotDismissService::class.java))
                    runCatching { context.startActivity(intent) }.onFailure {
                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            .onFailure { settingsError = "Open Android Settings → Accessibility → Flix screenshot preview replacement." }
                    }
                }) { Text("Open replacement settings") }
            }
            Text("Photo access lets Flix find newly saved screenshots. Display over other apps lets it show the preview. Nothing is sent until you choose. Originals stay unchanged.")
            Text("Photos: ${if (photos) "allowed" else "needed"} · Overlay: ${if (overlay) "allowed" else "needed"}")
            if (!overlay && (restricted || showHelp)) {
                Text("If Android says ‘App was denied access’, this sideloaded copy has a restricted-settings block. The app cannot approve that setting itself.")
                Text("Open Flix app info → ⋮ (More options) → Allow restricted settings. Complete Android’s confirmation, then return here and allow Display over other apps.")
                Text("If that menu item is missing, first tap the blocked Display over other apps switch once, close the warning, then reopen Flix app info.")
                if (!restricted) TextButton(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("Open Flix app info") }
            } else if (Build.VERSION.SDK_INT >= 33 && !overlay) {
                TextButton(onClick = { showHelp = true }) { Text("Permission blocked?") }
            }
            settingsError?.let { Text(it) }
            if (denied) Text("Choose Allow all photos for automatic screenshot previews. Selected photos cannot include future screenshots. You can also continue sharing to Flix without these permissions.")
            if (enabled) Text("Preview is on. Use Stop here or in the ongoing Flix notification. After a reboot or force stop, open Flix to resume.")
        }
    }, confirmButton = {
        Button(onClick = {
            when {
                enabled -> { ScreenshotWatch.setEnabled(context, false); enabled = false }
                !photos && denied -> openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                !photos -> permission.launch(if (Build.VERSION.SDK_INT >= 34)
                    arrayOf(ScreenshotWatch.permission(), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    else arrayOf(ScreenshotWatch.permission()))
                !overlay && restricted -> openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                !overlay -> {
                    attemptedOverlay = true
                    openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                }
                else -> {
                    ScreenshotWatch.setEnabled(context, true); enabled = true
                    if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }) { Text(when { enabled -> "Stop preview"; !photos && denied -> "Open app permissions"; !photos -> "Allow photos"; !overlay && restricted -> "Open Flix app info"; !overlay -> "Allow preview"; else -> "Enable preview" }) }
    }, dismissButton = { TextButton(onClick = close) { Text("Done") } })
}
