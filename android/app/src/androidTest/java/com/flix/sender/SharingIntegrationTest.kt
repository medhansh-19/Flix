package com.flix.sender

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.view.ViewConfiguration
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ExternalResource

/** Uses an isolated real Mac receiver configured by verify-android.py. */
@RunWith(AndroidJUnit4::class)
class SharingIntegrationTest {
    @get:Rule(order = 0) val setup = object : ExternalResource() {
        override fun before() {
            val config = JSONObject(File(context.filesDir, "integration.json").readText())
            context.getSharedPreferences("paired-mac", 0).edit()
                .putString("fingerprint", config.getString("certificateSHA256"))
                .putString("token", config.getString("token")).putString("name", "Integration Mac")
                .putString("host", config.getString("host")).putInt("port", config.getInt("port"))
                .putBoolean("wrist", false).putBoolean("aiming", false).commit()
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext get() = InstrumentationRegistry.getInstrumentation().context

    private fun fixture(name: String): Uri {
        val file = File(context.filesDir, "test-fixtures/$name")
        file.parentFile!!.mkdirs()
        testContext.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", file)
    }

    private fun waitFor(step: Step) {
        compose.waitUntil(30_000) { compose.activity.model.state.value.step == step }
    }

    @Test fun galleryHoldAndSlideSendsOneUnchangedImage() {
        waitFor(Step.Empty)
        val name = "Flix Gallery Fixture.png"
        val scanned = CountDownLatch(1)
        MediaScannerConnection.scanFile(context, arrayOf("/sdcard/Pictures/$name"), arrayOf("image/png")) { _, _ ->
            scanned.countDown()
        }
        assertTrue("Gallery fixture did not finish indexing", scanned.await(10, TimeUnit.SECONDS))
        compose.onNodeWithText("Gallery").performClick()
        val tile = compose.onNodeWithContentDescription(name)
        fun waitForTile() = compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()
        }
        fun holdTile() {
            tile.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        }
        waitForTile()
        saveScreen("integration-gallery.png")
        tile.performTouchInput {
            swipe(center, center - Offset(0f, height.toFloat()), durationMillis = 200)
        }
        assertEquals(Step.Empty, compose.activity.model.state.value.step)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Gallery").performClick()
        waitForTile()
        holdTile()
        tile.performTouchInput { up() }
        assertEquals(Step.Empty, compose.activity.model.state.value.step)
        holdTile()
        tile.performTouchInput {
            moveTo(center + Offset(0f, height.toFloat()))
            up()
        }
        assertEquals(Step.Empty, compose.activity.model.state.value.step)

        tile.performClick()
        waitFor(Step.Armed)
        compose.onNodeWithText("Clear items").performClick()
        waitFor(Step.Empty)
        compose.onNodeWithText("Gallery").performClick()
        waitForTile()
        holdTile()
        tile.performTouchInput {
            moveTo(center - Offset(0f, height.toFloat()))
            up()
        }
        waitFor(Step.Sent)
        assertEquals(1, compose.activity.model.state.value.completed)
    }

    @Test fun shareThreeOriginalsAndALinkThroughTheRealReceiverWithoutDuplicateSends() {
        waitFor(Step.Empty)
        val launchIntent = compose.activity.intent
        val uris = arrayListOf(fixture("Demo Screenshot.png"), fixture("Demo Document.pdf"), fixture("Demo Video.mp4"))
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE)
            .setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
        waitFor(Step.Armed)
        compose.onNodeWithText("Item 1 of 3").assertExists()
        saveScreen("integration-preview.png")
        val offered = compose.activity.model.state.value.items.map { it.id.toString() }
        // Two send sources racing must still result in one batch.
        compose.onNodeWithTag("send-preview").performTouchInput {
            swipe(center, center - Offset(width * .36f, 0f))
        }
        compose.runOnUiThread { compose.activity.model.sendAt(0.1) }
        waitFor(Step.Sent)
        assertEquals(3, compose.activity.model.state.value.completed)
        assertTrue(compose.activity.model.state.value.items.isEmpty())

        val link = "https://example.org/flix-integration?from=android"
        context.startActivity(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, link).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor(Step.Armed)
        compose.onNodeWithText("Link preview").assertExists()
        saveScreen("integration-link.png")
        val linkId = compose.activity.model.state.value.item!!.id.toString()
        compose.onNodeWithTag("send-preview").performTouchInput {
            swipe(center, center + Offset(width * .40f, -height * .40f))
        }
        waitFor(Step.Sent)
        // The visible overlay issues a one-use request. It reuses the existing
        // activity/model so a second activity cannot race the shared draft store.
        context.startActivity(ScreenshotWatch.previewIntent(context, fixture("Demo Screenshot.png"), true, landing = 1.0))
        compose.waitUntil(30_000) { compose.activity.model.state.value.total == 1 &&
            compose.activity.model.state.value.step == Step.Sent }
        assertEquals(1, compose.activity.model.state.value.completed)

        val note = "  First line\r\nदूसरी पंक्ति 📝\n "
        context.startActivity(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, note).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor(Step.Armed)
        compose.onNodeWithText("Text preview").assertExists()
        compose.onNodeWithText(note).assertExists()
        saveScreen("integration-note.png")
        val noteId = compose.activity.model.state.value.item!!.id.toString()
        compose.onNodeWithTag("send-preview").performTouchInput {
            swipe(center, center - Offset(0f, height * 1.5f))
        }
        waitFor(Step.Sent)

        val clipboardText = "A longer clipboard note\n" + "Keep this line intact. 📝\n".repeat(120)
        compose.runOnUiThread {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Flix test", clipboardText))
        }
        compose.onNodeWithText("Use clipboard").performClick()
        waitFor(Step.Armed)
        assertEquals(clipboardText, compose.activity.model.state.value.item!!.note)
        val clipboardId = compose.activity.model.state.value.item!!.id.toString()
        compose.onNodeWithText("Read text").performClick()
        compose.onNodeWithText(clipboardText).assertExists()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Send to Mac").performClick()
        waitFor(Step.Sent)
        val clipboardLink = "https://example.org/flix-integration?from=clipboard#target"
        compose.runOnUiThread {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Flix test link", clipboardLink))
        }
        compose.onNodeWithText("Use clipboard").performClick()
        waitFor(Step.Armed)
        compose.onNodeWithText("Link preview").assertExists()
        val clipboardItem = compose.activity.model.state.value.item!!
        assertEquals(clipboardLink, clipboardItem.link)
        assertTrue(clipboardItem.openInSafari)
        assertTrue(DraftStore(SharedItem.outbox(context)).load().single().openInSafari)
        compose.onNodeWithText("Send to Mac").performClick()
        waitFor(Step.Sent)
        compose.runOnUiThread {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", ""))
        }

        File(context.filesDir, "integration-result.json").writeText(
            JSONObject().put("ids", org.json.JSONArray(offered)).put("linkId", linkId).put("url", link)
                .put("noteId", noteId).put("note", note).put("clipboardId", clipboardId)
                .put("clipboardText", clipboardText).put("clipboardLink", clipboardLink)
                .put("clipboardLinkId", clipboardItem.id.toString()).toString())
        // ActivityScenario matches lifecycle events against its original intent.
        compose.runOnUiThread { compose.activity.intent = launchIntent }
    }

    private fun saveScreen(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(context.filesDir, name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun sharesAFileBeyondTheOldBatchLimit() {
        waitFor(Step.Empty)
        val launchIntent = compose.activity.intent
        val file = File(context.filesDir, "test-fixtures/Large.txt")
        file.parentFile!!.mkdirs()
        val size = 320L * 1024 * 1024
        try {
            RandomAccessFile(file, "rw").use {
                it.setLength(size)
                it.write("Flix start\n".toByteArray())
                it.seek(size - 8)
                it.write("Flix end".toByteArray())
            }
            val uri = FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", file)
            context.startActivity(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND)
                .setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            waitFor(Step.Armed)
            val item = compose.activity.model.state.value.item!!
            assertEquals(size, item.bytes)
            val restored = DraftStore(SharedItem.outbox(context)).load().single()
            assertEquals(item.id, restored.id)
            assertEquals(item.sha256, restored.sha256)
            compose.onNodeWithText("Send to Mac").performClick()
            compose.waitUntil(90_000) { compose.activity.model.state.value.step == Step.Sent }
            File(context.filesDir, "integration-large.json").writeText(
                JSONObject().put("id", item.id.toString()).put("bytes", size).put("sha256", item.sha256).toString())
        } finally {
            compose.runOnUiThread { compose.activity.intent = launchIntent }
            file.delete()
        }
    }

    @Test fun sourcePreparationKeepsTheOriginalBytesAndRestoresTheQueue() = runBlocking {
        waitFor(Step.Empty)
        val forged = Intent(ScreenshotWatch.OPEN).putExtra("screenshot_request", "forged")
        assertNull(ScreenshotWatch.consume(forged))
        val request = ScreenshotWatch.previewIntent(context, Uri.parse("content://media/external/images/media/1"), true)
        assertNotNull(ScreenshotWatch.consume(request))
        assertNull("A consumed screenshot gesture cannot send twice", ScreenshotWatch.consume(request))
        val source = fixture("Demo Screenshot.png")
        val item = SharedItem.prepare(context, source)
        val expected = testContext.assets.open("Demo Screenshot.png").use { it.readBytes() }
        assertArrayEquals(expected, item.file.readBytes())
        val store = DraftStore(SharedItem.outbox(context))
        store.save(listOf(item))
        val restored = DraftStore(SharedItem.outbox(context)).load()
        assertEquals(item.id, restored.single().id)
        assertArrayEquals(expected, restored.single().file.readBytes())
        store.save(emptyList())
        store.discard(item)
    }
}
