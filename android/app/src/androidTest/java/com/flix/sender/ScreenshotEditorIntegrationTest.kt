package com.flix.sender

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ScreenshotEditorIntegrationTest {
    @Test fun cropAndInkRenderAtOriginalResolution() {
        val bitmap = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val edit = ScreenshotEdit(RectF(.2f, .25f, .8f, .75f),
            listOf(InkStroke(Color.RED, listOf(PointF(.3f, .5f), PointF(.7f, .5f)))))
        val result = edit.render(bitmap)
        assertEquals(60, result.width); assertEquals(100, result.height)
        assertEquals(255, Color.red(result.getPixel(30, 50)))
        assertTrue("Antialiased red ink is rendered", Color.green(result.getPixel(30, 50)) < 200)
        assertEquals(Color.WHITE, result.getPixel(30, 10))
        assertEquals("Original is unchanged", Color.WHITE, bitmap.getPixel(50, 100))
        result.recycle(); bitmap.recycle()
    }

    @Test fun leavingEditorRestoresScreenshotCompanion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val source = File(context.filesDir, "test-fixtures/Editor lifecycle.png").apply { parentFile!!.mkdirs() }
        instrumentation.context.assets.open("Demo Screenshot.png").use { input -> source.outputStream().use { input.copyTo(it) } }
        val uri = FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", source)
        ActivityScenario.launch<ScreenshotEditorActivity>(Intent(context, ScreenshotEditorActivity::class.java).setData(uri)).use { scenario ->
            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse("Background editor must not suppress new screenshots", ScreenshotWatch.settingsOpen)
        }
    }

    @Test fun uneditedExportRetainsBytesAndUndoRedoRetainsEdits() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.filesDir, "test-fixtures/Editor test.png").apply { parentFile!!.mkdirs() }
        val original = instrumentation.context.assets.open("Demo Screenshot.png").use { it.readBytes() }
        file.writeBytes(original)
        val uri = FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", file)
        lateinit var model: ScreenshotEditorModel
        instrumentation.runOnMainSync { model = ScreenshotEditorModel(context.applicationContext as Application); model.load(uri) }
        val deadline = System.currentTimeMillis() + 10_000
        while (model.bitmap == null && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertNotNull(model.bitmap)
        val latch = CountDownLatch(1)
        var bytes: ByteArray? = null
        instrumentation.runOnMainSync { model.export { result -> bytes = context.contentResolver.openInputStream(result)!!.use { it.readBytes() }; latch.countDown() } }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertArrayEquals(original, bytes)
        instrumentation.runOnMainSync {
            val crop = ScreenshotEdit(RectF(.1f, .2f, .9f, .8f))
            model.commit(crop)
            model.commit(model.edit.copy(strokes = listOf(InkStroke(Color.GREEN, listOf(PointF(.5f, .5f))))))
            model.undo(); assertEquals(crop, model.edit)
            model.redo(); assertEquals(1, model.edit.strokes.size)
            model.undo(); model.undo(); assertFalse(model.edit.changed)
        }
        assertArrayEquals(original, file.readBytes())
    }
}
