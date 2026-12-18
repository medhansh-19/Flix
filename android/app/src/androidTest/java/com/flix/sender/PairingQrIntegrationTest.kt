package com.flix.sender

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.camera.view.PreviewView
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairingQrIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule(order = 0) val setup = object : ExternalResource() {
        override fun before() {
            context.getSharedPreferences("paired-mac", 0).edit().clear().commit()
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun macRenderedQrDecodesAtDifferentSizesThenPairsFromItsImage() {
        compose.waitUntil(30_000) { compose.activity.model.state.value.step == Step.Empty }
        val config = JSONObject(File(context.filesDir, "qr-config.json").readText())
        val image = File(context.filesDir, "test-fixtures/Pairing.png")
        val bitmap = BitmapFactory.decodeFile(image.path)
        assertNotNull(bitmap)
        for (size in listOf(336, 504, 672)) {
            val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
            assertEquals(config.getString("qrPayload"), PairingQrDecoder.decode(scaled))
            if (scaled !== bitmap) scaled.recycle()
        }
        bitmap.recycle()
        val uri = FileProvider.getUriForFile(context, "com.flix.sender.test-fixtures", image)
        compose.runOnUiThread { compose.activity.model.pairFromImage(uri, "10.0.2.2") }
        compose.waitUntil(30_000) { compose.activity.model.state.value.mac != null }
        assertEquals(config.getString("certificateSHA256"), compose.activity.model.state.value.mac!!.fingerprint)
    }

    @Test fun scannerStreamsItsBackCameraAndResumesAfterBackgrounding() {
        ActivityScenario.launch(PairingScannerActivity::class.java).use { scenario ->
            var active = false
            val deadline = System.currentTimeMillis() + 10_000
            while (!active && System.currentTimeMillis() < deadline) {
                scenario.onActivity { active = it.preview.previewStreamState.value == PreviewView.StreamState.STREAMING }
                if (!active) Thread.sleep(50)
            }
            assertTrue("Camera did not start", active)
            scenario.onActivity {
                assertEquals(PreviewView.ImplementationMode.PERFORMANCE, it.preview.implementationMode)
                assertEquals(PreviewView.ScaleType.FIT_CENTER, it.preview.scaleType)
            }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            active = false
            val resumeDeadline = System.currentTimeMillis() + 10_000
            while (!active && System.currentTimeMillis() < resumeDeadline) {
                scenario.onActivity { active = it.preview.previewStreamState.value == PreviewView.StreamState.STREAMING }
                if (!active) Thread.sleep(50)
            }
            assertTrue("Camera did not resume", active)
            val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(context.filesDir, "integration-scanner.png").outputStream().use {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun pairingDetailsAreThePrimaryActionAndValidateWithoutOpeningTheCamera() {
        compose.onAllNodesWithText("Pair a Mac").onFirst().performClick()
        compose.onNodeWithText("Enter pairing details").performClick()
        compose.onNodeWithText("Pair via pairing details").assertIsNotEnabled()
        compose.onNodeWithText("Pairing details").performTextInput("invalid details")
        compose.onNodeWithText("Pair via pairing details").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { compose.activity.model.state.value.pairingError != null }
        compose.onNodeWithText("Pair via pairing details").assertIsEnabled()
        compose.onNodeWithText("Scan via QR").assertIsEnabled()
    }

    @Test fun qrAlternativeOpensCameraFromDetailsAndCancelKeepsTypedDetails() {
        compose.onAllNodesWithText("Pair a Mac").onFirst().performClick()
        compose.onNodeWithText("Enter pairing details").performClick()
        compose.onNodeWithText("Pairing details").performTextInput("keep these details")
        compose.onNodeWithText("Scan via QR").performClick()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.waitUntil(10_000) {
            var scanning = false
            instrumentation.runOnMainSync {
                scanning = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .any { it is PairingScannerActivity && it.preview.previewStreamState.value == PreviewView.StreamState.STREAMING }
            }
            scanning
        }
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitForIdle()
        compose.onNodeWithText("Pair via pairing details").assertIsEnabled()
        compose.onNodeWithText("Pairing details").assertIsEnabled()
    }
}
