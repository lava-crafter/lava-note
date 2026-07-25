package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF

/** Draws transient exact vectors only inside settled visible regions without writing tile cache. */
internal class HistoryExactBridgeRenderer(
    private val delegate: InkHistoryRenderer,
) {
    fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        documentRegions: Collection<RectF>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)? = null,
    ) {
        if (documentRegions.isEmpty() || state.drawingData == null) return

        val documentToScreen = state.viewportTransform.documentToScreenMatrix()
        val screenClip = Path().apply {
            documentRegions.forEach { documentRegion ->
                val screenRegion = RectF(documentRegion)
                documentToScreen.mapRect(screenRegion)
                if (screenRegion.width() > 0f && screenRegion.height() > 0f) {
                    addRect(screenRegion, Path.Direction.CW)
                }
            }
        }
        if (screenClip.isEmpty) return

        val saveCount = canvas.save()
        try {
            canvas.clipPath(screenClip)
            delegate.render(
                canvas = canvas,
                state = state.copy(
                    renderPageBackgrounds = false,
                    onCacheMissDeferred = null,
                    onRenderedStrokeIds = null,
                    onHistoryTileFrameDiagnostics = null,
                    historyTileAppendMutation = null,
                ),
                strokeDrawer = strokeDrawer,
            )
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }
}
