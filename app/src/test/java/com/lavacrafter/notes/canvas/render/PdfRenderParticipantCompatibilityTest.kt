// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfRenderParticipantCompatibilityTest {
    @Test
    fun inactiveTransitionRunsPdfCleanupCallback() {
        var inactiveCallbacks = 0
        val participant = PdfRenderParticipant(onInactiveCallback = { inactiveCallbacks += 1 })

        participant.onRenderingActiveChanged(true)
        participant.onRenderingActiveChanged(false)

        assertEquals(1, inactiveCallbacks)
    }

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
