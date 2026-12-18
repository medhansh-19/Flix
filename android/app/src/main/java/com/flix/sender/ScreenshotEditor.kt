package com.flix.sender

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

internal data class InkStroke(val color: Int, val points: List<PointF>)
internal data class ScreenshotEdit(val crop: RectF = RectF(0f, 0f, 1f, 1f), val strokes: List<InkStroke> = emptyList()) {
    val changed get() = crop != RectF(0f, 0f, 1f, 1f) || strokes.isNotEmpty()
    fun render(source: Bitmap): Bitmap {
        val left = (crop.left * source.width).toInt().coerceIn(0, source.width - 1)
        val top = (crop.top * source.height).toInt().coerceIn(0, source.height - 1)
        val right = (crop.right * source.width).toInt().coerceIn(left + 1, source.width)
        val bottom = (crop.bottom * source.height).toInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888).also { output ->
            val canvas = Canvas(output)
            canvas.translate(-left.toFloat(), -top.toFloat())
            canvas.drawBitmap(source, 0f, 0f, null)
            strokes.forEach { drawInk(canvas, it, RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())) }
        }
    }
}

internal fun drawInk(canvas: Canvas, stroke: InkStroke, image: RectF) {
    if (stroke.points.isEmpty()) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stroke.color; strokeWidth = minOf(image.width(), image.height()) * 0.008f
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    fun x(p: PointF) = image.left + p.x * image.width()
    fun y(p: PointF) = image.top + p.y * image.height()
    if (stroke.points.size == 1) {
        paint.style = Paint.Style.FILL
        canvas.drawCircle(x(stroke.points[0]), y(stroke.points[0]), paint.strokeWidth / 2, paint)
    } else {
        val path = Path().apply {
            moveTo(x(stroke.points[0]), y(stroke.points[0]))
            for (index in 1 until stroke.points.size) {
                val point = stroke.points[index]
                lineTo(x(point), y(point))
            }
        }
        canvas.drawPath(path, paint)
    }
}

internal class ScreenshotEditorModel(app: Application) : AndroidViewModel(app) {
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
        private set
    private var source: File? = null
    private var loadedUri: Uri? = null
    private val history = mutableListOf(ScreenshotEdit())
    private var cursor = 0
    val edit get() = history[cursor]
    val canUndo get() = cursor > 0
    val canRedo get() = cursor < history.lastIndex

    fun load(uri: Uri) {
        if (loadedUri == uri) return
        loadedUri = uri
        busy = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    require(uri.scheme == "content")
                    val extension = if (resolver.getType(uri) == "image/jpeg") "jpg" else "png"
                    val directory = directory(getApplication())
                    val file = File(directory, "source-${UUID.randomUUID()}.$extension")
                    try {
                        resolver.openInputStream(uri)?.use { input -> file.outputStream().use { out ->
                            val buffer = ByteArray(65536)
                            var total = 0L
                            while (true) {
                                val n = input.read(buffer); if (n < 0) break
                                total += n
                                if (total > SharedItem.MAX_BYTES) throw IOException("Choose an image under 64 MiB.")
                                out.write(buffer, 0, n)
                            }
                        } } ?: throw IOException("This screenshot is no longer available.")
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.path, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 32_000_000)
                            throw IOException("This image is too large to edit on the phone.")
                        file to (BitmapFactory.decodeFile(file.path) ?: throw IOException("Couldn't open this screenshot."))
                    } catch (failure: Throwable) { file.delete(); throw failure }
                }
                source = result.first; bitmap = result.second
                history.clear(); history += ScreenshotEdit(); cursor = 0; revision++
            } catch (failure: Exception) { message = failure.message ?: "Couldn't open this screenshot." }
            finally { busy = false }
        }
    }
    fun commit(value: ScreenshotEdit) {
        if (busy) return
        while (history.size > cursor + 1) history.removeAt(history.lastIndex)
        history += value.copy(crop = RectF(value.crop)); cursor++
        if (history.size > 41) { history.removeAt(0); cursor-- }
        revision++
    }
    fun undo() { if (canUndo && !busy) { cursor--; revision++ } }
    fun redo() { if (canRedo && !busy) { cursor++; revision++ } }

    fun export(action: (Uri) -> Unit) {
        if (busy || bitmap == null) return
        val snapshot = edit
        val original = source ?: return
        val image = bitmap ?: return
        busy = true
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    if (!snapshot.changed) original else {
                        val output = File(directory(getApplication()), "Flix-edit-${UUID.randomUUID()}.png")
                        val rendered = snapshot.render(image)
                        try { output.outputStream().use { check(rendered.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
                        finally { rendered.recycle() }
                        output
                    }
                }
                action(FileProvider.getUriForFile(getApplication(), "com.flix.sender.edits", file))
            } catch (failure: Exception) { message = failure.message ?: "Couldn't prepare this edit." }
            finally { busy = false }
        }
    }
    fun save(destination: Uri, finished: () -> Unit) {
        if (busy) return
        val snapshot = edit; val image = bitmap ?: return
        busy = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val rendered = snapshot.render(image)
                    try {
                        getApplication<Application>().contentResolver.openOutputStream(destination, "w")?.use {
                            check(rendered.compress(Bitmap.CompressFormat.PNG, 100, it))
                        } ?: throw IOException("Couldn't write this location.")
                    } finally { rendered.recycle() }
                }
                finished()
            } catch (_: Exception) { message = "Couldn't save the edit. Try another location." }
            finally { busy = false }
        }
    }
    companion object {
        fun directory(context: Context) = File(context.cacheDir, "screenshot-edits").apply {
            mkdirs()
            // Shared copies remain usable by another app for 24 hours.
            listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000 }?.forEach { it.delete() }
        }
    }
}

internal enum class EditTool { Crop, Draw, Original }
internal class ScreenshotEditView(context: Context, private val model: ScreenshotEditorModel) : View(context) {
    var tool = EditTool.Crop
    var inkColor = Color.GREEN
    private val image = RectF()
    private val rect = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint().apply { color = 0x99000000.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f
    }
    private var draftCrop: RectF? = null
    private var draftInk: MutableList<PointF>? = null
    private var start = PointF()
    private var initial = RectF()
    private var corner = -1
    init { contentDescription = "Screenshot editor. Drag crop corners or draw on the screenshot." }
    private fun point(event: MotionEvent) = PointF(((event.x - image.left) / image.width()).coerceIn(0f, 1f),
        ((event.y - image.top) / image.height()).coerceIn(0f, 1f))
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = model.bitmap ?: return
        val scale = minOf((width - 32f) / bitmap.width, (height - 32f) / bitmap.height)
        image.set((width - bitmap.width * scale) / 2, (height - bitmap.height * scale) / 2,
            (width + bitmap.width * scale) / 2, (height + bitmap.height * scale) / 2)
        canvas.drawBitmap(bitmap, null, image, bitmapPaint)
        if (tool == EditTool.Original) return
        model.edit.strokes.forEach { drawInk(canvas, it, image) }
        draftInk?.let { drawInk(canvas, InkStroke(inkColor, it), image) }
        val crop = draftCrop ?: model.edit.crop
        rect.set(image.left + crop.left * image.width(), image.top + crop.top * image.height(),
            image.left + crop.right * image.width(), image.top + crop.bottom * image.height())
        canvas.drawRect(image.left, image.top, image.right, rect.top, shade)
        canvas.drawRect(image.left, rect.bottom, image.right, image.bottom, shade)
        canvas.drawRect(image.left, rect.top, rect.left, rect.bottom, shade)
        canvas.drawRect(rect.right, rect.top, image.right, rect.bottom, shade)
        border.style = Paint.Style.STROKE
        canvas.drawRect(rect, border)
        if (tool == EditTool.Crop) {
            border.style = Paint.Style.FILL
            val radius = 7 * resources.displayMetrics.density
            canvas.drawCircle(rect.left, rect.top, radius, border)
            canvas.drawCircle(rect.right, rect.top, radius, border)
            canvas.drawCircle(rect.right, rect.bottom, radius, border)
            canvas.drawCircle(rect.left, rect.bottom, radius, border)
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (model.busy || model.bitmap == null || image.isEmpty || tool == EditTool.Original) return false
        val p = point(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!image.contains(event.x, event.y)) return false
                parent.requestDisallowInterceptTouchEvent(true)
                start = p; initial = RectF(model.edit.crop)
                if (tool == EditTool.Draw) draftInk = mutableListOf(p)
                else {
                    val corners = listOf(PointF(initial.left, initial.top), PointF(initial.right, initial.top),
                        PointF(initial.right, initial.bottom), PointF(initial.left, initial.bottom))
                    corner = corners.indices.minBy { hypot((p.x - corners[it].x) * image.width(), (p.y - corners[it].y) * image.height()) }
                    if (hypot((p.x - corners[corner].x) * image.width(), (p.y - corners[corner].y) * image.height()) > 48 * resources.displayMetrics.density) corner = -1
                    draftCrop = RectF(initial)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (tool == EditTool.Draw) { if ((draftInk?.size ?: 0) < 4000) draftInk?.add(p) }
                else {
                    val r = RectF(initial)
                    when (corner) {
                        0 -> { r.left = p.x.coerceAtMost(r.right - .03f); r.top = p.y.coerceAtMost(r.bottom - .03f) }
                        1 -> { r.right = p.x.coerceAtLeast(r.left + .03f); r.top = p.y.coerceAtMost(r.bottom - .03f) }
                        2 -> { r.right = p.x.coerceAtLeast(r.left + .03f); r.bottom = p.y.coerceAtLeast(r.top + .03f) }
                        3 -> { r.left = p.x.coerceAtMost(r.right - .03f); r.bottom = p.y.coerceAtLeast(r.top + .03f) }
                        else -> { r.set(minOf(start.x, p.x), minOf(start.y, p.y), maxOf(start.x, p.x), maxOf(start.y, p.y)) }
                    }
                    if (r.width() >= .03f && r.height() >= .03f) draftCrop = r
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                draftInk?.let { model.commit(model.edit.copy(strokes = model.edit.strokes + InkStroke(inkColor, it.toList()))) }
                draftCrop?.takeIf { it != initial }?.let { model.commit(model.edit.copy(crop = it)) }
                draftInk = null; draftCrop = null
                parent.requestDisallowInterceptTouchEvent(false); performClick(); invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { draftInk = null; draftCrop = null; invalidate() }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
