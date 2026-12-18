package com.flix.sender

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenshotPreviewDropTest {
    private fun drop(endCenter: Float, dx: Float, dy: Float) = screenshotPreviewDrop(
        startCenter = 85f,
        endCenter = endCenter,
        screenLeft = 20f,
        screenWidth = 360f,
        dx = dx,
        dy = dy,
        swipeDistance = 48f,
        tapSlop = 12f,
    )

    @Test fun swipeUpFromTheStartingSpotSendsLeft() {
        assertEquals(ScreenshotPreviewDrop.Left, drop(85f, dx = 0f, dy = -90f))
    }

    @Test fun horizontalAndDiagonalDragsSendToTheReleaseZone() {
        assertEquals(ScreenshotPreviewDrop.Center, drop(200f, dx = 115f, dy = 0f))
        assertEquals(ScreenshotPreviewDrop.Right, drop(310f, dx = 225f, dy = 0f))
        assertEquals(ScreenshotPreviewDrop.Center, drop(200f, dx = 115f, dy = -90f))
        assertEquals(ScreenshotPreviewDrop.Right, drop(310f, dx = 225f, dy = -90f))
    }

    @Test fun zonesUseTheCardCenterAndAccountForDisplayOrigin() {
        assertEquals(ScreenshotPreviewDrop.Left, drop(139f, dx = 54f, dy = -90f))
        assertEquals(ScreenshotPreviewDrop.Center, drop(140f, dx = 55f, dy = -90f))
        assertEquals(ScreenshotPreviewDrop.Center, drop(259f, dx = 174f, dy = -90f))
        assertEquals(ScreenshotPreviewDrop.Right, drop(260f, dx = 175f, dy = -90f))
    }

    @Test fun tappingEditsAndDownwardSwipesDismiss() {
        assertEquals(ScreenshotPreviewDrop.Edit, drop(87f, dx = 2f, dy = 4f))
        assertEquals(ScreenshotPreviewDrop.Dismiss, drop(200f, dx = 115f, dy = 130f))
    }

    @Test fun shortDragWithinTheStartingZoneDoesNotSend() {
        assertEquals(ScreenshotPreviewDrop.Cancel, drop(110f, dx = 25f, dy = 0f))
    }
}
