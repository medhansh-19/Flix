package com.flix.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewFlickTest {
    @Test fun directionalPreviewSendsUseMacCoordinates() {
        assertEquals(0.0, PreviewFlick.landing(-95f, 0f, 72f))
        assertEquals(1.0, PreviewFlick.landing(95f, 0f, 72f))
        assertEquals(0.0, PreviewFlick.landing(-85f, -92f, 72f))
        assertEquals(1.0, PreviewFlick.landing(85f, -92f, 72f))
        assertEquals(0.5, PreviewFlick.landing(15f, -105f, 72f))
        assertNull(PreviewFlick.landing(0f, 100f, 72f))
        assertNull(PreviewFlick.landing(95f, 50f, 72f))
        assertNull(PreviewFlick.landing(20f, -30f, 72f))
    }
}
