package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.RectF

/** Draws paper/PDF backgrounds without allocating the tiled ink history cache. */
internal class BackgroundOnlyHistoryRenderer : InkHistoryRenderer {
    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        if (!state.renderPageBackgrounds) return
        val visibleDocumentRect = state.viewportRect ?: return
        val pageLayout = state.pageLayout
        if (pageLayout != null) {
            val priorityByPage = state.pdfHighQualityAllowedPages.withIndex().associate { it.value to it.index }
            pageLayout.visiblePageSpecs(visibleDocumentRect)
                .sortedBy { priorityByPage[it.index] ?: Int.MAX_VALUE }
                .forEach { pageSpec ->
                    renderPageLocal(canvas, state, pageLayout.pageRect(pageSpec), visibleDocumentRect) { pageRect, visibleRect ->
                        state.pageBackgroundRenderer.renderPage(canvas, pageSpec.index, pageRect, visibleRect, state)
                    }
                }
            return
        }
        val documentBounds = state.resolveHistoryDocumentBounds() ?: return
        renderPageLocal(canvas, state, documentBounds, visibleDocumentRect) { pageRect, visibleRect ->
            state.pageBackgroundRenderer.renderPage(canvas, 0, pageRect, visibleRect, state)
        }
    }

    private inline fun renderPageLocal(
        canvas: Canvas,
        state: InkHistoryRenderState,
        pageRectDocument: RectF,
        visibleDocumentRect: RectF,
        block: (RectF, RectF) -> Unit,
    ) {
        val visible = RectF(pageRectDocument)
        if (!visible.intersect(visibleDocumentRect)) return
        val pageLocal = RectF(0f, 0f, pageRectDocument.width(), pageRectDocument.height())
        val visibleLocal = RectF(
            visible.left - pageRectDocument.left,
            visible.top - pageRectDocument.top,
            visible.right - pageRectDocument.left,
            visible.bottom - pageRectDocument.top,
        )
        val saveCount = canvas.save()
        try {
            canvas.concat(
                state.viewportTransform.documentToScreenMatrix(
                    documentOriginX = pageRectDocument.left.toDouble(),
                    documentOriginY = pageRectDocument.top.toDouble(),
                )
            )
            block(pageLocal, visibleLocal)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }
}
