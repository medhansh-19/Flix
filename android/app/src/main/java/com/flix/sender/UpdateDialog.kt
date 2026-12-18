package com.flix.sender

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope

@Composable
internal fun UpdateDialog(state: UpdateState, updater: UpdateModel, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notify by remember { mutableStateOf(UpdateNotifications.enabled(context)) }
    var verifying by remember { mutableStateOf(false) }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    fun install() {
        val file = state.downloaded ?: return
        val release = state.release ?: return
        if (!context.packageManager.canRequestPackageInstalls()) {
            return
        }
        scope.launch {
            verifying = true
            try {
                withContext(Dispatchers.IO) { ApkUpdates.verify(context, file, release) }
                installer.launch(ApkUpdates.installer(context, file))
            } catch (error: Exception) {
                updater.installError(error.message ?: "Couldn't open the Android installer.")
            } finally { verifying = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else updater.installError("Installation wasn't allowed. Tap Install update to try again.")
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        notify = allowed
        UpdateNotifications.setEnabled(context, allowed)
    }
    AlertDialog(
        onDismissRequest = { if (!state.downloading && !verifying) close() },
        title = { Text(if (state.release != null) "Flix update available" else "Flix updates") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val installed = remember { ApkUpdates.installed(context) }
                Text("Installed: ${installed.versionName} (${ApkUpdates.version(installed)})")
                state.release?.let {
                    Text("New version: ${it.versionName} (${it.versionCode})", style = MaterialTheme.typography.titleMedium)
                    if (it.notes.isNotBlank()) Text(it.notes)
                }
                Text("Updates come from your paired Mac over local Wi-Fi. Android asks before installing.")
                state.message?.let { Text(it) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (state.checking || verifying) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.downloading) {
                    val total = state.release?.byteCount?.coerceAtLeast(1) ?: 1
                    LinearProgressIndicator(progress = { state.progress.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading ${state.progress * 100 / total}%")
                }
                TextButton(onClick = {
                    if (notify) {
                        notify = false
                        UpdateNotifications.setEnabled(context, false)
                    } else if (Build.VERSION.SDK_INT >= 33 && !UpdateNotifications.allowed(context)) {
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        notify = true
                        UpdateNotifications.setEnabled(context, true)
                    }
                }) { Text(if (notify) "Turn off background update notices" else "Notify me when Flix is closed") }
                Text("While open, Flix checks every 20 seconds. Background notices can be delayed by Android.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = {
                when {
                    state.downloading -> updater.cancelDownload()
                    state.downloaded != null -> {
                        if (context.packageManager.canRequestPackageInstalls()) install()
                        else {
                                            permission.launch(ApkUpdates.permission(context))
                        }
                    }
                    state.release != null -> updater.download()
                    else -> updater.check()
                }
            }, enabled = !state.checking && !verifying) {
                Text(when {
                    state.downloading -> "Cancel download"
                    verifying -> "Verifying…"
                    state.downloaded != null -> "Install update"
                    state.release != null -> "Download update"
                    else -> "Check for updates"
                })
            }
        },
        dismissButton = { TextButton(onClick = close, enabled = !state.downloading && !verifying) { Text("Later") } },
    )
}
