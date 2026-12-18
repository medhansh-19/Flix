package com.flix.sender

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class ScreenshotEditorActivity : ComponentActivity() {
    private val editor by viewModels<ScreenshotEditorModel>()
    private val pauseOwner = Any()
    private var sourceUri: Uri? = null
    private var retryDelete = false
    private val deleteConfirmation = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            if (retryDelete) deleteOriginal() else finish()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(AndroidColor.BLACK),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.BLACK))
        sourceUri = intent.data
        val uri = sourceUri ?: run { finish(); return }
        ScreenshotService.hidePreview()
        ScreenshotWatch.setSettingsVisible(pauseOwner, true)
        editor.load(uri)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFB9D8C1), surface = Color(0xFF171A18), background = Color.Black)) {
                var tool by rememberSaveable { mutableStateOf(EditTool.Crop) }
                var color by rememberSaveable { mutableIntStateOf(AndroidColor.rgb(52, 181, 86)) }
                var confirmDelete by remember { mutableStateOf(false) }
                val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { destination ->
                    destination?.let { editor.save(it) { Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show(); finish() } }
                }
                val revision = editor.revision
                val ready = editor.bitmap != null && !editor.busy
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Button(onClick = { save.launch("Flix edit.png") }, enabled = ready) { Text("Save") }
                            TextButton(onClick = editor::undo, enabled = ready && editor.canUndo) { Text("Undo") }
                            TextButton(onClick = editor::redo, enabled = ready && editor.canRedo) { Text("Redo") }
                            TextButton(onClick = { confirmDelete = true }, enabled = ready) { Text("Delete") }
                            TextButton(onClick = { editor.export { share(it) } }, enabled = ready) { Text("Share") }
                        }
                        if (editor.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        editor.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        AndroidView(factory = { ScreenshotEditView(it, editor) }, update = {
                            @Suppress("UNUSED_VARIABLE") val changed = revision
                            it.tool = tool; it.inkColor = color; it.invalidate()
                        }, modifier = Modifier.weight(1f).fillMaxWidth())
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EditTool.entries.forEach { option ->
                                FilterChip(selected = tool == option, onClick = { tool = option }, label = { Text(option.name) }, enabled = ready)
                            }
                        }
                        if (tool == EditTool.Draw) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            listOf("Green" to AndroidColor.rgb(52, 181, 86), "Red" to AndroidColor.RED,
                                "Yellow" to AndroidColor.YELLOW, "White" to AndroidColor.WHITE, "Black" to AndroidColor.BLACK).forEach { (name, value) ->
                                Box(Modifier.size(40.dp).clip(CircleShape).background(if (value == color) Color.White else Color.DarkGray)
                                    .padding(3.dp).clip(CircleShape).background(Color(value)).semantics { contentDescription = "$name ink" }
                                    .clickable(enabled = ready) { color = value })
                            }
                        }
                        Text(if (tool == EditTool.Crop) "Drag the corners or draw a crop area." else if (tool == EditTool.Draw)
                            "Draw on the screenshot. Undo and redo keep your crop." else "Original screenshot. Your edits are kept.",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                        Button(onClick = { editor.export { openFlix(it, true) } }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("Send to Mac") }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { finish() }, enabled = !editor.busy) { Text("Close") }
                            TextButton(onClick = { editor.export { openFlix(it, false) } }, enabled = ready) { Text("Preview & wrist flick") }
                        }
                    }
                }
                if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete screenshot?") },
                    text = { Text("Delete the original screenshot from your phone. Android may ask you to confirm. Closing the editor keeps the original.") },
                    confirmButton = { TextButton(onClick = { confirmDelete = false; deleteOriginal() }) { Text("Delete screenshot") } },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } })
            }
        }
    }
    private fun share(uri: Uri) {
        val share = Intent(Intent.ACTION_SEND).setType(contentResolver.getType(uri) ?: "image/png")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("Screenshot", uri) }
        startActivity(Intent.createChooser(share, "Share screenshot"))
    }
    private fun openFlix(uri: Uri, send: Boolean) {
        startActivity(ScreenshotWatch.previewIntent(this, uri, send))
        finish()
    }
    private fun deleteOriginal() {
        val uri = sourceUri ?: return
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                retryDelete = false
                deleteConfirmation.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender).build())
            } else {
                if (contentResolver.delete(uri, null, null) > 0) finish()
                else editor.message = "Couldn't delete this screenshot. You can delete it in Photos."
            }
        } catch (failure: SecurityException) {
            if (Build.VERSION.SDK_INT == 29 && failure is RecoverableSecurityException) {
                retryDelete = true
                deleteConfirmation.launch(IntentSenderRequest.Builder(failure.userAction.actionIntent.intentSender).build())
            } else editor.message = "Delete the original in Photos, or close to keep it."
        } catch (_: Exception) { editor.message = "Couldn't delete this screenshot. You can delete it in Photos." }
    }
    override fun onResume() { super.onResume(); ScreenshotWatch.setSettingsVisible(pauseOwner, true) }
    override fun onStop() {
        // An editor in the background must not suppress screenshots in other apps.
        ScreenshotWatch.setSettingsVisible(pauseOwner, false)
        super.onStop()
    }
    override fun onDestroy() {
        if (!isChangingConfigurations) ScreenshotWatch.setSettingsVisible(pauseOwner, false)
        super.onDestroy()
    }
}

class ScreenshotEditProvider : androidx.core.content.FileProvider()
