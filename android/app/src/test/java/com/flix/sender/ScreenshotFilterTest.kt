package com.flix.sender

import org.junit.Assert.*
import org.junit.Test

class ScreenshotFilterTest {
    @Test fun acceptsFreshScreenshotsAndRejectsOldScreenshotsAndCameraPhotos() {
        assertTrue(ScreenshotFilter.matches(ScreenshotRow(2, "Screenshot_20261116.png", "Pictures/", 100), 100))
        assertTrue(ScreenshotFilter.matches(ScreenshotRow(3, "20261116.png", "Pictures/Screenshots/", 101), 100))
        assertFalse(ScreenshotFilter.matches(ScreenshotRow(1, "Screenshot_old.png", "Pictures/Screenshots/", 99), 100))
        assertFalse(ScreenshotFilter.matches(ScreenshotRow(4, "IMG_20261116.jpg", "DCIM/Camera/", 101), 100))
    }
}
