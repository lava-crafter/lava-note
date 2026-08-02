package com.lavacrafter.notes.canvas.render

import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfRenderParticipantCompatibilityTest {
    @Test
    fun pdfMotionMappingMatchesLegacyStateTable() {
        assertEquals(PdfViewportMotionState.SETTLED, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.Settled))
        assertEquals(PdfViewportMotionState.SMALL_MOVE, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.SmallMove))
        assertEquals(PdfViewportMotionState.MEDIUM_MOVE, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.MediumMove))
        assertEquals(PdfViewportMotionState.FAR_OR_FAST_MOVE, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.FarOrFastMove))
        assertEquals(PdfViewportMotionState.ZOOM_UNSETTLED, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.ZoomUnsettled))
        assertEquals(PdfViewportMotionState.REALTIME_INK, PdfRenderParticipant.mapMotionState(CanvasViewportMotionState.RealtimeInk))
    }
}
