package com.flix.sender

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class GalleryPhoto(val uri: Uri, val name: String)

private enum class PhotoAccess { None, Selected, All }

private fun photoAccess(context: Context): PhotoAccess = when {
    ScreenshotWatch.photosAllowed(context) -> PhotoAccess.All
    Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(
        context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    ) == PackageManager.PERMISSION_GRANTED -> PhotoAccess.Selected
    else -> PhotoAccess.None
}

private suspend fun galleryPhotos(context: Context): List<GalleryPhoto> = withContext(Dispatchers.IO) {
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
    val selection = "${MediaStore.Images.Media.MIME_TYPE} IN (?, ?)"
    val order = "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
    val cursor = context.contentResolver.query(collection, columns, selection, arrayOf("image/png", "image/jpeg"), order)
        ?: throw IOException("The photo library is unavailable.")
    cursor.use {
        buildList {
            while (it.moveToNext()) {
                ensureActive()
                add(GalleryPhoto(ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1) ?: "Photo"))
            }
        }
    }
}

@Composable
internal fun PhotoGallery(macName: String?, close: () -> Unit, pick: () -> Unit,
                          select: (Uri, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var access by remember { mutableStateOf(photoAccess(context)) }
    var revision by remember { mutableIntStateOf(0) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = photoAccess(context)
        revision++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = photoAccess(context)
        revision++
    }
    val requestAccess = {
        val photoPermission = ScreenshotWatch.permission()
        if (permissionRequested && access == PhotoAccess.None && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, photoPermission)) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)))
        } else {
            permissionRequested = true
            permission.launch(if (Build.VERSION.SDK_INT >= 34) {
                arrayOf(photoPermission, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            } else arrayOf(photoPermission))
        }
    }
    val photos by key(access, revision) {
        produceState<Result<List<GalleryPhoto>>?>(null) {
            if (access != PhotoAccess.None) {
                value = try {
                    Result.success(galleryPhotos(context))
                } catch (failure: SecurityException) {
                    Result.failure(failure)
                } catch (failure: IOException) {
                    Result.failure(failure)
                }
            }
        }
    }
    val result = photos
    val availablePhotos = result?.getOrNull().orEmpty()
    BackHandler(onBack = close)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Gallery", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = close) { Text("Done") }
        }
        HorizontalDivider()
        if (availablePhotos.isNotEmpty()) {
            Text(
                if (macName == null) "Tap a photo to preview it and pair your Mac."
                else "Hold a photo, slide up, then release to send to $macName.",
                style = MaterialTheme.typography.bodyMedium,
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(100.dp),
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(availablePhotos, key = { it.uri.toString() }) { photo ->
                    GalleryTile(photo, macName != null, open = { select(photo.uri, false) },
                        send = { select(photo.uri, true) })
                }
            }
        } else {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val message = when {
                    access == PhotoAccess.None -> "Allow photo access to browse your PNG and JPEG images in Flix."
                    result == null -> "Loading photos…"
                    result.isFailure -> "Couldn’t open your photos. Try again or use the photo picker."
                    else -> "No PNG or JPEG images in the photos Flix can access."
                }
                Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                when {
                    access == PhotoAccess.None -> Button(onClick = requestAccess) { Text("Allow photo access") }
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    result.isFailure -> Button(onClick = { revision++ }) { Text("Try again") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            if (access == PhotoAccess.Selected) {
                TextButton(onClick = requestAccess) { Text("Manage access") }
            }
            TextButton(onClick = pick) { Text("Use photo picker") }
        }
    }
}

@Composable
private fun GalleryTile(photo: GalleryPhoto, canSend: Boolean, open: () -> Unit, send: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val currentSend by rememberUpdatedState(send)
    var held by remember { mutableStateOf(false) }
    var lift by remember { mutableFloatStateOf(0f) }
    val thumbnail by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo.uri) {
        value = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            try {
                val bitmap = if (Build.VERSION.SDK_INT >= 29) {
                    resolver.loadThumbnail(photo.uri, Size(320, 320), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Thumbnails.getThumbnail(resolver, ContentUris.parseId(photo.uri),
                        MediaStore.Images.Thumbnails.MINI_KIND, null)
                }
                bitmap?.asImageBitmap()
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
    val gesture = if (canSend) Modifier.pointerInput(photo.uri, haptic) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.singleOrNull { it.id == down.id }
                    if (pointer == null || pointer.isConsumed || !pointer.pressed ||
                        event.changes.any { it.id != down.id && it.pressed } ||
                        (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
                true
            }
            if (cancelled == true) return@awaitEachGesture

            held = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.singleOrNull { it.id == down.id } ?: break
                    if (pointer.isConsumed) break
                    pointer.consume()
                    if (event.changes.any { it.id != down.id && it.pressed }) break
                    val travel = pointer.position - down.position
                    lift = travel.y.coerceIn(-32.dp.toPx(), 0f)
                    if (!pointer.pressed) {
                        val rise = -travel.y
                        if (rise >= 64.dp.toPx() && rise >= abs(travel.x) * 1.25f) currentSend()
                        break
                    }
                }
            } finally {
                held = false
                lift = 0f
            }
        }
    } else Modifier

    Box(Modifier.aspectRatio(1f).zIndex(if (held) 1f else 0f).then(gesture)
        .clickable(onClickLabel = "Preview photo", onClick = open)) {
        Surface(
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = lift },
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, if (held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = if (held) 6.dp else 0.dp,
        ) {
            val image = thumbnail
            if (image != null) {
                Image(image, photo.name, Modifier.padding(4.dp).fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                    Text(photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
