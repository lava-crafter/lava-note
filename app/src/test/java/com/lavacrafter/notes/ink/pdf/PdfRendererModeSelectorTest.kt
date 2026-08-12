package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfRendererModeSelectorTest {
    @After
    fun resetDebugMode() {
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)
    }

    @Test
    fun debugDefaultsToSimpleAndCanExplicitlySelectEitherPath() {
        assertEquals(PdfRendererMode.SIMPLE, PdfRendererModeSelector.current())
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)

        assertEquals(PdfRendererMode.SIMPLE, PdfRendererModeSelector.current())

        PdfRendererModeSelector.setDebugMode(PdfRendererMode.LEGACY)
        assertEquals(if (BuildConfig.DEBUG) PdfRendererMode.LEGACY else PdfRendererMode.SIMPLE, PdfRendererModeSelector.current())
    }
}
