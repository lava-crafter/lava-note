// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState

/** Thin compatibility adapter. PDF request, quality, cache, and retry policy remain unchanged. */
internal class PdfRenderParticipant(
    private val onEvent: (CanvasRenderContext, CanvasRenderEvent) -> CanvasRenderUiUpdate = { _, _ -> CanvasRenderUiUpdate() },
    private val onTrimMemory: (Int) -> Unit = {},
    private val onInactiveCallback: () -> Unit = {},
    private val onDetachedCallback: () -> Unit = {},
) : CanvasRenderParticipant {
    override val resourceKind = CanvasRenderResourceKind.Pdf

    override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate =
        onEvent(context, event)

    override fun onDetached() = onDetachedCallback()

    override fun onRenderingActiveChanged(active: Boolean) {
        if (!active) onInactiveCallback()
    }

    override fun trimMemory(level: Int) = onTrimMemory(level)

    companion object {
        fun mapMotionState(state: CanvasViewportMotionState): PdfViewportMotionState = when (state) {
            CanvasViewportMotionState.Settled -> PdfViewportMotionState.SETTLED
            CanvasViewportMotionState.SmallMove -> PdfViewportMotionState.SMALL_MOVE
            CanvasViewportMotionState.MediumMove -> PdfViewportMotionState.MEDIUM_MOVE
            CanvasViewportMotionState.FarOrFastMove -> PdfViewportMotionState.FAR_OR_FAST_MOVE
            CanvasViewportMotionState.ZoomUnsettled -> PdfViewportMotionState.ZOOM_UNSETTLED
            CanvasViewportMotionState.RealtimeInk -> PdfViewportMotionState.REALTIME_INK
        }
    }
}
