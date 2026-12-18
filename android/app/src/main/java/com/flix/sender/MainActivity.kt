package com.flix.sender

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    internal val model by viewModels<SenderModel>()
    internal val updates by viewModels<UpdateModel>()
    internal var requestedUpdates by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, 0x66000000)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        if (savedInstanceState == null) acceptShare(intent)
        requestedUpdates = intent.getBooleanExtra(UpdateNotifications.SHOW, false)
        UpdateNotifications.schedule(this)
        setContent {
            MaterialTheme(colorScheme = senderColors) {
                val state by model.state.collectAsStateWithLifecycle()
                val update by updates.state.collectAsStateWithLifecycle()
                FlixScreen(state, model, update, updates, requestedUpdates) { requestedUpdates = false }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updates.foreground(true)
        ScreenshotWatch.resumeIfEnabled(this)
    }

    override fun onPause() {
        updates.foreground(false)
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        model.startDiscovery()
    }

    override fun onStop() {
        model.stopDiscovery()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(UpdateNotifications.SHOW, false)) requestedUpdates = true
        acceptShare(intent)
    }

    private fun acceptShare(intent: Intent) {
        // Redeem only a one-use request generated by our own visible overlay.
        ScreenshotWatch.consume(intent)?.let {
            model.accept(listOf(it.uri), sendWhenReady = it.send, requestedLanding = it.landing)
            return
        }
        if (intent.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val streams = runCatching {
            if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            } else {
                listOfNotNull(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            }.take(17)
        }.getOrDefault(emptyList())
        if (streams.isNotEmpty()) {
            model.accept(streams)
            return
        }
        val clip = intent.clipData
        val uris = if (clip == null) emptyList() else
            (0 until minOf(clip.itemCount, 17)).mapNotNull { clip.getItemAt(it).uri }
        if (intent.action == Intent.ACTION_SEND && (uris.isEmpty() || intent.type?.startsWith("text/") == true)) {
            val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
                ?: clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
            if (text != null) {
                model.acceptText(text.toString())
                return
            }
        }
        if (uris.isEmpty()) model.missingShare() else model.accept(uris)
    }
}


private val desk = Color(0xFFF5F5F0)
private val paper = Color(0xFFFCFBF6)
private val ink = Color(0xFF202C24)
private val muted = Color(0xFF525C54)
private val edge = ink.copy(alpha = .10f)
private val green = Color(0xFF24533E)
private val previewShape = RoundedCornerShape(20.dp)
private val controlShape = RoundedCornerShape(12.dp)
private val paperEase = CubicBezierEasing(.22f, 1f, .36f, 1f)
private val senderColors = lightColorScheme(
    primary = green, onPrimary = Color.White,
    secondary = Color(0xFF536B5B), background = desk, onBackground = ink,
    surface = paper, surfaceContainerHigh = paper, surfaceContainerHighest = desk, onSurface = ink,
    outlineVariant = edge,
    secondaryContainer = Color(0xFFD7E5D9), onSecondaryContainer = ink,
    onSurfaceVariant = muted, outline = muted,
)

@Composable
private fun FlixScreen(state: SenderState, model: SenderModel, update: UpdateState,
                       updater: UpdateModel, requestedUpdates: Boolean, consumedUpdates: () -> Unit) {
    var showPairing by rememberSaveable { mutableStateOf(false) }
    var showMac by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showSendOptions by rememberSaveable { mutableStateOf(false) }
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    var showMotion by rememberSaveable { mutableStateOf(false) }
    var showScreenshots by rememberSaveable { mutableStateOf(false) }
    var showGallery by rememberSaveable { mutableStateOf(false) }
    var showNote by remember(state.item?.id) { mutableStateOf(false) }
    var pairingCode by remember { mutableStateOf("") }
    var host by rememberSaveable { mutableStateOf("") }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(16)) {
        if (it.isNotEmpty()) {
            showGallery = false
            model.accept(it)
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.accept(it)
    }
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(view, state.step) {
        val previous = view.keepScreenOn
        if (state.step == Step.Sending) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    val haptic = LocalHapticFeedback.current
    val motion = remember { WristMotion(context.applicationContext) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var touching by remember { mutableStateOf(false) }
    var motionStarted by remember { mutableStateOf(false) }
    var motionStatus by remember { mutableStateOf(MotionStatus()) }
    var centerVersion by remember { mutableStateOf(0) }
    val sendAimed = { model.sendAt(if (state.aimingEnabled) motionStatus.landing else null) }
    DisposableEffect(state.item?.id) {
        motion.recenter()
        onDispose { }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false; motion.stop() }
    val galleryAvailable = state.step in listOf(Step.Empty, Step.Sent, Step.Closed)
    val galleryOpen = showGallery && galleryAvailable
    val modalOpen = showPairing || showMac || showMotion || showUpdates || showScreenshots ||
        showMenu || showSendOptions || showNote || galleryOpen
    val motionEnabled = resumed && state.step == Step.Armed && (state.wristEnabled || state.aimingEnabled) &&
        !modalOpen && !touching
    DisposableEffect(motionEnabled, state.item?.id, state.aimingEnabled, state.wristEnabled, centerVersion) {
        motionStarted = if (motionEnabled) {
            @Suppress("DEPRECATION")
            motion.start(state.aimingEnabled, view.display?.rotation ?: android.view.Surface.ROTATION_0,
                wrist = state.wristEnabled, status = { motionStatus = it }) { aim ->
                model.sendAt(aim)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
        } else false
        onDispose { motion.stop() }
    }
    val position = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val id = result.data?.getStringExtra("item")
            val aim = result.data?.getDoubleExtra("landing", Double.NaN) ?: Double.NaN
            if (aim.isFinite() && aim in 0.0..1.0 && id == model.state.value.item?.id?.toString()) model.sendAt(aim)
        }
    }
    val openPosition = {
        state.mac?.let { mac ->
            position.launch(Intent(context, PhonePositionActivity::class.java)
                .putExtra("mac", mac.fingerprint).putExtra("item", state.item?.id?.toString()))
        }
        Unit
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val error = result.originalIntent?.getStringExtra(PairingScannerActivity.ERROR)
        if (error != null) model.pairingFailed(error)
        else result.contents?.let { model.pair(it, host) }
    }
    val scanPairingQr = {
        scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setCaptureActivity(PairingScannerActivity::class.java).setOrientationLocked(false)
            .setPrompt("Scan the pairing code on your Mac").setBeepEnabled(false))
    }
    val qrPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        it?.let { uri -> model.pairFromImage(uri, host) }
    }
    val pick = { photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val openPairing = {
        pairingCode = ""
        host = ""
        showDetails = false
        showPairing = true
    }
    val closePairing = {
        model.cancelPairing()
        pairingCode = ""
        host = ""
        showPairing = false
    }
    LaunchedEffect(state.mac, state.nearby) { updater.connection(state.mac, state.nearby) }
    LaunchedEffect(update.prompt, state.step, modalOpen, resumed, requestedUpdates) {
        if (resumed && state.step != Step.Sending && !modalOpen &&
            (update.prompt || requestedUpdates)) {
            showUpdates = true
            consumedUpdates()
        }
    }
    LaunchedEffect(state.mac) {
        if (state.mac != null) {
            showPairing = false
            pairingCode = ""
            host = ""
        }
    }

    LaunchedEffect(state.step) {
        if (state.step != Step.Armed) showSendOptions = false
        if (!galleryAvailable) showGallery = false
    }

    if (galleryOpen) {
        Surface(color = desk, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.TopCenter) {
                PhotoGallery(
                    macName = state.mac?.name,
                    close = { showGallery = false },
                    pick = pick,
                    select = { uri, send ->
                        if (showGallery) {
                            showGallery = false
                            model.selectGalleryPhoto(uri, send)
                        }
                    },
                    modifier = Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
        return
    }

    Surface(color = desk, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 20.dp)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Flix", fontFamily = FontFamily.Serif, fontSize = 34.sp, fontWeight = FontWeight.SemiBold)
                    Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterEnd) {
                        OutlinedButton(
                            enabled = state.step != Step.Sending,
                            onClick = { if (state.mac == null) openPairing() else showMac = true },
                            modifier = Modifier.widthIn(max = 224.dp).heightIn(min = 48.dp),
                            shape = controlShape,
                            border = BorderStroke(1.dp, edge),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ink),
                        ) {
                            Canvas(Modifier.size(16.dp)) {
                                val stroke = 1.5.dp.toPx()
                                drawRoundRect(green, Offset(stroke, stroke), Size(size.width - stroke * 2, size.height * .62f),
                                    CornerRadius(stroke), style = Stroke(stroke))
                                drawLine(green, Offset(size.width * .34f, size.height - stroke),
                                    Offset(size.width * .66f, size.height - stroke), stroke, StrokeCap.Round)
                            }
                            Text(state.mac?.name ?: "Pair a Mac", Modifier.padding(start = 8.dp),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            enabled = state.step != Step.Sending,
                            modifier = Modifier.semantics { contentDescription = "More options" },
                        ) {
                            Canvas(Modifier.size(16.dp)) {
                                for (dot in 1..3) drawCircle(muted, 1.25.dp.toPx(),
                                    Offset(size.width / 2, size.height * dot / 4))
                            }
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(text = { Text("Screenshot preview") }, onClick = {
                                showMenu = false
                                showScreenshots = true
                            })
                            DropdownMenuItem(text = { Text("Motion diagnostics") }, onClick = {
                                showMenu = false
                                showMotion = true
                            })
                            DropdownMenuItem(text = { Text("Updates") }, onClick = {
                                showMenu = false
                                showUpdates = true
                                updater.check()
                            })
                        }
                    }
                }
                HorizontalDivider(color = edge)
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val item = state.item
                    val hasProgress = state.step in listOf(Step.Preparing, Step.Checking, Step.Sending)
                    val showAim = state.step == Step.Armed && state.aimingEnabled && motion.canAim
                    val verifying = state.step == Step.Sending && item != null && state.uploaded >= item.bytes
                    val status = when {
                        state.error != null -> state.error
                        state.step == Step.Preparing -> "Opening the shared item…"
                        state.step == Step.Checking -> "Checking your Mac…"
                        verifying -> "Your Mac is verifying the original…"
                        state.step == Step.Sending && state.usingInternet -> "Sending over Tailscale…"
                        state.step == Step.Sending -> "Sending the original…"
                        state.step == Step.Armed && state.wristEnabled && motionStarted && motionStatus.ready ->
                            "Wrist flick ready · Swipe left, right or up to send"
                        state.step == Step.Armed && state.wristEnabled && motionStarted ->
                            "Hold steady for wrist flick · Or swipe to send"
                        state.step == Step.Armed -> "Swipe left, right or up to send"
                        state.step == Step.Preview && state.mac == null -> "Pair your Mac to send this item"
                        else -> null
                    }
                    val reservedSpace = (if (status == null) 76.dp else 116.dp) + if (showAim) 32.dp else 0.dp
                    val previewHeight = (maxHeight - reservedSpace).coerceIn(184.dp, 600.dp)
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            when {
                                item == null -> "Send to your Mac"
                                state.total > 1 -> "Item ${state.completed + 1} of ${state.total}"
                                else -> "${item.kind.label} preview"
                            },
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        val preview = Modifier.fillMaxWidth().heightIn(min = previewHeight)
                        if (item == null) {
                            EmptyPaper(state.step == Step.Sent, state.total, preview)
                        } else {
                            key(item.id) {
                                val note = item.note
                                val paperModifier = if (note == null) preview.height(previewHeight)
                                    else Modifier.fillMaxWidth().heightIn(max = previewHeight)
                                PreviewPaper(item, state.step == Step.Armed && !modalOpen, state.step == Step.Sending,
                                    model::sendAt, { touching = it }, paperModifier)
                                if (note != null && state.step != Step.Sending) {
                                    TextButton(onClick = { showNote = true }) { Text("Read text") }
                                }
                            }
                        }
                        if (status != null) {
                            Text(
                                status,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.error == null) muted else MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        if (showAim) {
                            LandingGuide(motionStatus.landing)
                        }
                        if (hasProgress) {
                            val track = Modifier.fillMaxWidth().height(4.dp)
                            if (state.step == Step.Sending && item != null && state.uploaded in 1 until item.bytes) {
                                LinearProgressIndicator(progress = { state.uploaded.toFloat() / item.bytes }, track)
                            } else {
                                LinearProgressIndicator(track)
                            }
                        }
                    }
                }

                val (action, perform) = when (state.step) {
                    Step.Empty, Step.Sent, Step.Closed -> "Choose images" to pick
                    Step.Preparing -> "Opening item…" to {}
                    Step.Checking -> "Getting your Mac ready…" to {}
                    Step.Preview -> if (state.mac == null) "Pair a Mac" to openPairing else "Check connection" to model::checkMac
                    Step.Armed -> "Send to Mac" to sendAimed
                    Step.Sending -> "Cancel transfer" to model::cancelSend
                    Step.Retry -> "Retry transfer" to model::send
                }
                val press = remember { MutableInteractionSource() }
                val pressed by press.collectIsPressedAsState()
                val scale by animateFloatAsState(if (pressed) .98f else 1f, tween(140, easing = paperEase),
                    label = "Primary action press")
                Button(
                    onClick = perform,
                    enabled = state.step != Step.Preparing && state.step != Step.Checking,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
                    shape = controlShape,
                    interactionSource = press,
                ) { Text(action, style = MaterialTheme.typography.titleSmall) }
                if (galleryAvailable) {
                    OutlinedButton(
                        onClick = { showGallery = true },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                        shape = controlShape,
                    ) { Text("Gallery") }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (state.item != null || state.step == Step.Preparing) {
                        TextButton(onClick = model::clearItems, enabled = state.step != Step.Sending) { Text("Clear items") }
                    } else if (state.step != Step.Sending) {
                        TextButton(onClick = { files.launch(arrayOf("application/pdf", "text/plain", "video/mp4")) }) {
                            Text("Choose files")
                        }
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                            if (text.isNullOrEmpty()) model.missingClipboardText()
                            else model.acceptText(text.toString(), fromClipboard = true)
                        }) { Text("Use clipboard") }
                    }
                    if (state.step == Step.Armed) {
                        TextButton(onClick = { showSendOptions = true }) { Text("Send options") }
                    }
                }
            }
        }
    }

    if (showSendOptions && state.step == Step.Armed) {
        AlertDialog(
            onDismissRequest = { showSendOptions = false },
            title = { Text("Send options") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (motion.available) "Wrist flick" else "Wrist sensor unavailable", Modifier.weight(1f))
                        Switch(checked = state.wristEnabled && motion.available,
                            onCheckedChange = model::setWrist, enabled = motion.available)
                    }
                    if (motion.canAim) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Aim left or right", Modifier.weight(1f))
                            Switch(checked = state.aimingEnabled, onCheckedChange = model::setAiming)
                        }
                        if (state.aimingEnabled) {
                            Text("Aim toward your Mac. Your right lands on Mac left, and your left lands on Mac right.",
                                style = MaterialTheme.typography.bodySmall, color = muted)
                            TextButton(onClick = {
                                motion.recenter()
                                motionStatus = MotionStatus()
                                centerVersion++
                            }) { Text("Center on Mac") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSendOptions = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = openPosition) { Text("Position with camera") } },
        )
    }

    if (showPairing) {
        AlertDialog(
            onDismissRequest = closePairing,
            title = { Text("Pair your Mac") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("On your Mac, open Flix and choose Pair a Device. Keep both devices on the same Wi-Fi.")
                    val nearby = state.nearby.map { it.name }.distinct().joinToString(", ")
                    if (nearby.isNotEmpty()) Text("Nearby: $nearby", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    state.pairing?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    state.pairingError?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                    if (state.pairing != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = {
                        qrPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, enabled = state.pairing == null) { Text("Scan from image") }
                    if (showDetails) {
                        OutlinedTextField(pairingCode, { pairingCode = it.take(2048) }, label = { Text("Pairing details") },
                            visualTransformation = PasswordVisualTransformation(), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            enabled = state.pairing == null, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(host, { host = it.take(253) }, label = { Text("Mac IP or hostname") }, singleLine = true,
                            enabled = state.pairing == null, modifier = Modifier.fillMaxWidth())
                    } else {
                        TextButton(onClick = { showDetails = true }, enabled = state.pairing == null) { Text("Enter pairing details") }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { if (showDetails) model.pair(pairingCode, host) else scanPairingQr() },
                    enabled = state.pairing == null && (!showDetails || pairingCode.isNotBlank()),
                ) { Text(if (showDetails) "Pair via pairing details" else "Scan via QR") }
            },
            dismissButton = {
                if (showDetails) {
                    TextButton(onClick = scanPairingQr, enabled = state.pairing == null) { Text("Scan via QR") }
                } else {
                    TextButton(onClick = closePairing) { Text("Cancel") }
                }
            },
        )
    }

    if (showMac) {
        var internetHost by rememberSaveable(state.mac?.internet?.host) {
            mutableStateOf(state.mac?.internet?.host.orEmpty())
        }
        val endpoint = tailscaleEndpoint(internetHost)
        val valid = internetHost.isBlank() || endpoint != null
        AlertDialog(
            onDismissRequest = { showMac = false },
            title = { Text("Paired Mac") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(state.mac?.name.orEmpty())
                    OutlinedTextField(
                        internetHost, { internetHost = it.take(32) },
                        label = { Text("Mac’s Tailscale IPv4 address") },
                        singleLine = true, isError = !valid,
                        supportingText = {
                            Text(if (!valid) "Enter the 100.x.x.x address shown in Tailscale."
                                else "Optional. Enable Internet Transfer on your Mac and set up Tailscale Serve.")
                        },
                    )
                    TextButton(onClick = { showMac = false; model.forget() }) { Text("Forget Mac") }
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = { showMac = false; model.setInternetEndpoint(endpoint) }) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(onClick = { showMac = false }) { Text("Cancel") } },
        )
    }
    if (showUpdates) UpdateDialog(update, updater) { updater.later(); showUpdates = false }
    val note = state.item?.note
    if (showNote && note != null) {
        AlertDialog(
            onDismissRequest = { showNote = false },
            title = { Text("Shared text") },
            text = {
                Text(note, Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton(onClick = { showNote = false }) { Text("Done") } },
        )
    }
    if (showScreenshots) ScreenshotSetupDialog { showScreenshots = false }
    if (showMotion) MotionDialog { showMotion = false }
}

@Composable
private fun LandingGuide(landing: Double) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Landing on Mac", Modifier.semantics {
            stateDescription = "${(landing * 100).toInt()} percent from the left"
        }, style = MaterialTheme.typography.labelMedium, color = muted)
        Canvas(Modifier.weight(1f).height(16.dp)) {
            val inset = 4.dp.toPx()
            val y = size.height / 2
            val track = size.width - inset * 2
            drawLine(edge, Offset(inset, y), Offset(size.width - inset, y), 2.dp.toPx(), StrokeCap.Round)
            drawCircle(edge, 2.dp.toPx(), Offset(size.width / 2, y))
            drawCircle(green, inset, Offset(inset + track * landing.toFloat(), y))
        }
    }
}

@Composable
private fun PreviewPaper(
    item: SharedItem, swipe: Boolean, sending: Boolean, send: (Double) -> Unit,
    touch: (Boolean) -> Unit, modifier: Modifier,
) {
    val note = item.note
    val thumbnail = remember(item.id) {
        BitmapFactory.decodeByteArray(item.previewBytes, 0, item.previewBytes.size)?.asImageBitmap()
    }
    val currentSend by rememberUpdatedState(send)
    val currentTouch by rememberUpdatedState(touch)
    val gesture = if (swipe) Modifier.pointerInput(item.id) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            currentTouch(true)
            try {
                var claimed = false
                while (true) {
                    val event = awaitPointerEvent()
                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (pointer.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    val travel = pointer.position - down.position
                    if (!claimed) {
                        if (PreviewFlick.landing(travel.x, travel.y, viewConfiguration.touchSlop) != null) {
                            claimed = true
                        } else if (travel.y > viewConfiguration.touchSlop) {
                            // Let the preview's parent scroll on a downward drag.
                            break
                        }
                    }
                    if (claimed) pointer.consume()
                    if (!pointer.pressed) {
                        if (claimed) PreviewFlick.landing(travel.x, travel.y, 72.dp.toPx())?.let(currentSend)
                        break
                    }
                }
            } finally {
                currentTouch(false)
            }
        }
    } else Modifier
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val arrival by animateFloatAsState(if (entered) 1f else 0f, tween(320, easing = paperEase), label = "Print arrival")
    val departure by animateFloatAsState(if (sending) 1f else 0f, tween(240, easing = paperEase), label = "Print send")
    Surface(
        modifier.testTag("send-preview").then(gesture),
        shape = previewShape, color = paper, border = BorderStroke(1.dp, edge),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.fillMaxWidth().then(if (note == null) Modifier.weight(1f) else Modifier).graphicsLayer {
                    translationY = 12.dp.toPx() * (1f - arrival) - 16.dp.toPx() * departure
                    alpha = arrival * (1f - .35f * departure)
                    scaleX = 1f - .04f * departure
                    scaleY = scaleX
                },
                contentAlignment = Alignment.Center,
            ) {
                if (note != null) {
                    val excerpt = remember(item.id) {
                        if (note.length <= 2048) note else note.take(2048).trimEnd(Char::isHighSurrogate) + "…"
                    }
                    Text(excerpt, Modifier.fillMaxWidth().padding(8.dp),
                        style = MaterialTheme.typography.bodyLarge, maxLines = 10, overflow = TextOverflow.Ellipsis)
                } else if (thumbnail != null) {
                    Image(thumbnail, contentDescription = "${item.kind.label} preview",
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    Text(item.link ?: item.kind.label, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium,
                        maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
            }
            if (note == null) {
                HorizontalDivider(color = edge)
                Text(item.name, Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
        }
    }
}

@Composable
private fun EmptyPaper(sent: Boolean, total: Int, modifier: Modifier) {
    var confirmed by remember { mutableStateOf(false) }
    LaunchedEffect(sent) { confirmed = sent }
    val confirmation by animateFloatAsState(if (confirmed) 1f else 0f, tween(240, easing = paperEase),
        label = "Delivery confirmation")
    Surface(modifier, shape = previewShape, color = paper, border = BorderStroke(1.dp, edge)) {
        Box(Modifier.padding(20.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.size(120.dp)) {
                    val radius = CornerRadius(6.dp.toPx())
                    val outline = Stroke(1.dp.toPx())
                    val printSize = Size(62.dp.toPx(), 76.dp.toPx())
                    val back = Offset(19.dp.toPx(), 26.dp.toPx())
                    val front = Offset(39.dp.toPx(), 17.dp.toPx())
                    rotate(-13f) {
                        drawRoundRect(Color(0xFFE6E8DD), back, printSize, radius)
                        drawRoundRect(edge, back, printSize, radius, style = outline)
                    }
                    rotate(9f) {
                        drawRoundRect(ink.copy(alpha = .08f), front + Offset(0f, 3.dp.toPx()), printSize, radius)
                        drawRoundRect(Color.White, front, printSize, radius)
                        drawRoundRect(edge, front, printSize, radius, style = outline)
                        drawRoundRect(Color(0xFFDCE7DB), front + Offset(7.dp.toPx(), 7.dp.toPx()),
                            Size(48.dp.toPx(), 49.dp.toPx()), CornerRadius(3.dp.toPx()))
                        if (sent) {
                            val a = front + Offset(20.dp.toPx(), 32.dp.toPx())
                            val b = front + Offset(28.dp.toPx(), 39.dp.toPx())
                            val c = front + Offset(43.dp.toPx(), 24.dp.toPx())
                            val checkInk = green.copy(alpha = confirmation)
                            drawLine(checkInk, a, b, 2.dp.toPx(), StrokeCap.Round)
                            drawLine(checkInk, b, c, 2.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
                Text(
                    if (!sent) "No items selected" else if (total > 1) "$total items ready on your Mac" else "Ready on your Mac",
                    Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                )
                if (!sent) {
                    Text("Share images, files, links or text directly to Flix",
                        Modifier.padding(top = 4.dp).widthIn(max = 220.dp),
                        style = MaterialTheme.typography.bodyMedium, color = muted, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun MotionDialog(close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val recorder = remember { MotionTrace(context) }
    var capturing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val practice = remember { WristMotion(context) }
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    var count by remember { mutableStateOf(0) }
    var practiceStatus by remember { mutableStateOf(MotionStatus()) }
    var practiceResumed by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { practiceResumed = true }
    DisposableEffect(capturing, count, practiceResumed) {
        if (!capturing && practiceResumed) {
            practice.start(true, view.display?.rotation ?: android.view.Surface.ROTATION_0,
                status = { practiceStatus = it }) {
                count++
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
        }
        onDispose { practice.stop() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        practiceResumed = false
        practice.stop()
        if (capturing) {
            capturing = false
            status = "Recording stopped when Flix went to the background."
        }
    }
    LaunchedEffect(capturing) {
        if (capturing) {
            status = "Get ready…"
            delay(1_500)
            status = "Hold steady for a second, then move once. Recording for 3 seconds."
            status = try { "Saved ${recorder.record().name} on this phone." }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { "Couldn’t record motion on this phone." }
            capturing = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Motion diagnostics") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Practice here without sending. Hold steady until Ready, then flick the top edge away from you.")
                if (!capturing) {
                    Text(if (practiceStatus.ready) "Ready — flick now" else "Hold steady…")
                    Text("Recognized flicks: $count", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Text("Mac landing: ${(practiceStatus.landing * 100).toInt()}% from the left")
                    TextButton(onClick = { practice.recenter() }) { Text("Center on Mac") }
                }
                Text("Record motion to save a three-second sensor trace for diagnosis. Recording never sends an item.")
                recorder.inventory.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        },
        confirmButton = { Button(onClick = { capturing = true }, enabled = recorder.available && !capturing) { Text("Record motion") } },
        dismissButton = { TextButton(onClick = close) { Text(if (capturing) "Stop" else "Done") } },
    )
}
