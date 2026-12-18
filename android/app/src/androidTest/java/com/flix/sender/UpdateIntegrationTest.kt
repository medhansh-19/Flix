package com.flix.sender

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule(order = 0) val setup = object : ExternalResource() {
        override fun before() {
            val config = JSONObject(File(context.filesDir, "integration.json").readText())
            context.getSharedPreferences("paired-mac", 0).edit()
                .putString("fingerprint", config.getString("certificateSHA256")).putString("token", config.getString("token"))
                .putString("name", "Integration Mac").putString("host", "10.0.2.2")
                .putInt("port", config.getInt("port")).commit()
            context.getSharedPreferences("android-updates", 0).edit().clear().commit()
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun publishedApkPromptsDownloadsAndVerifiesBeforeOpeningAndroidInstaller() {
        compose.waitUntil(30_000) { compose.activity.updates.state.value.release != null }
        compose.onNodeWithText("Flix update available").assertExists()
        compose.onNodeWithText("Download update").performClick()
        compose.waitUntil(30_000) { compose.activity.updates.state.value.downloaded != null }
        val state = compose.activity.updates.state.value
        assertNotNull(state.release)
        ApkUpdates.verify(context, state.downloaded!!, state.release!!)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.filesDir, "integration-update.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithText("Install update").assertExists()
        // Verify the standard installer handoff without installing over the running test app.
        val intent = ApkUpdates.installer(context, state.downloaded)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content", intent.data?.scheme)
        assertNotNull(context.packageManager.resolveActivity(intent, 0))

        val tampered = File(context.cacheDir, "changed.apk").apply { writeBytes(state.downloaded.readBytes() + 1) }
        assertThrows(java.io.IOException::class.java) { ApkUpdates.verify(context, tampered, state.release) }
        tampered.delete()
        val wrongSigner = File(context.filesDir, "test-fixtures/WrongSignature.apk")
        val wrongHash = java.security.MessageDigest.getInstance("SHA-256").digest(wrongSigner.readBytes()).hex()
        val mismatch = assertThrows(java.io.IOException::class.java) {
            ApkUpdates.verify(context, wrongSigner, state.release.copy(byteCount = wrongSigner.length(), sha256 = wrongHash))
        }
        assertTrue(mismatch.message.orEmpty().contains("different key"))
    }
}
