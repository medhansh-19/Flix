package com.flix.sender

import kotlin.math.abs

internal enum class ScreenshotPreviewDrop(val landing: Double? = null, val label: String = "") {
    Left(0.0, "Mac left"),
    Center(0.5, "Mac center"),
    Right(1.0, "Mac right"),
    Dismiss,
    Edit,
    Cancel,
}

internal fun screenshotPreviewDrop(
    startCenter: Float,
    endCenter: Float,
    screenLeft: Float,
    screenWidth: Float,
    dx: Float,
    dy: Float,
    swipeDistance: Float,
    tapSlop: Float,
): ScreenshotPreviewDrop {
    if (dy >= swipeDistance && dy > abs(dx)) return ScreenshotPreviewDrop.Dismiss
    if (abs(dx) < tapSlop && abs(dy) < tapSlop) return ScreenshotPreviewDrop.Edit
    if (screenWidth <= 0f) return ScreenshotPreviewDrop.Cancel

    fun slot(cardCenter: Float): ScreenshotPreviewDrop {
        val relativeX = (cardCenter - screenLeft) / screenWidth
        return when {
            relativeX < 1f / 3 -> ScreenshotPreviewDrop.Left
            relativeX < 2f / 3 -> ScreenshotPreviewDrop.Center
            else -> ScreenshotPreviewDrop.Right
        }
    }

    val destination = slot(endCenter)
    val crossedSide = abs(dx) >= tapSlop && slot(startCenter) != destination
    return if (-dy >= swipeDistance || crossedSide) destination else ScreenshotPreviewDrop.Cancel
}
