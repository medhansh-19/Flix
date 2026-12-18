package com.flix.sender

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** verify-android.py invokes seed and recover in separate, force-stopped processes. */
@RunWith(AndroidJUnit4::class)
class DraftRestartIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun pendingOriginalKeepsItsIdentityAcrossProcessDeath() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val expected = instrumentation.context.assets.open("Demo Screenshot.png").use { it.readBytes() }
        val identity = File(context.filesDir, "restart-item-id")
        if (InstrumentationRegistry.getArguments().getString("stage") == "seed") {
            compose.waitUntil(30_000) { compose.activity.model.state.value.step == Step.Empty }
            val file = File(context.filesDir, "test-fixtures/Restart.png")
            file.parentFile!!.mkdirs()
            file.writeBytes(expected)
            val uri = FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", file)
            val item = runBlocking { SharedItem.prepare(context, uri) }
            DraftStore(SharedItem.outbox(context)).save(listOf(item))
            identity.writeText(item.id.toString())
        } else {
            compose.waitUntil(30_000) { compose.activity.model.state.value.step == Step.Armed }
            val item = compose.activity.model.state.value.item!!
            assertEquals(identity.readText(), item.id.toString())
            assertArrayEquals(expected, item.file.readBytes())
            compose.runOnUiThread { compose.activity.model.clearItems() }
            compose.waitUntil(30_000) { compose.activity.model.state.value.step == Step.Empty }
            identity.delete()
        }
    }
}
