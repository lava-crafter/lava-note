package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

data class InkHistoryRenderState(
    val drawingData: DrawingData?,
    val hiddenStrokeIds: Set<Int>,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size? = null,
    val pageSize: Size?,
    val documentHeightPx: Float?,
    val pageGapPx: Float,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float? = null,
    val viewportRect: RectF?,
    val contentRevision: Long,
    val pageBackgroundRenderer: PageBackgroundRenderer = CanvasPageBackgroundRenderer
)

interface InkHistoryRenderer {
    fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)? = null
    )

    fun prefetch(state: InkHistoryRenderState) {
    }
}

@OptIn(ExperimentalInkCustomBrushApi::class)
class AndroidxInkHistoryRenderer : InkHistoryRenderer {
    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val identityMatrix = Matrix()

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ) {
        val drawingData = state.drawingData ?: return
        val pageSize = state.pageSize
        val visibleRect = state.viewportRect
        var renderedStrokeCount = 0
        var skippedHiddenStrokeCount = 0
        var skippedViewportStrokeCount = 0
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()

        canvas.save()
        try {
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "render: documentToScreenMatrix=$documentToScreenMatrix"
            )
            
            if (pageSize != null) {
                val pageLayout = PageLayout(pageSize.width.toFloat(), pageSize.height.toFloat(), state.pageGapPx)
                val effectiveDocumentHeight = (state.documentHeightPx ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
                val pageSpecs = pageLayout.pageSpecs(effectiveDocumentHeight)

                state.pageBackgroundRenderer.render(canvas, pageLayout, state)

                // Apply the global transform at canvas level - all coordinates should be in document space.
                canvas.concat(documentToScreenMatrix)

                synchronized(drawingData.lock) {
                    pageSpecs.forEach pageLoop@{ pageSpec ->
                        val paperRectDocument = RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx)

                        // viewportRect is already in document space.
                        if (visibleRect != null) {
                            if (!intersects(paperRectDocument, visibleRect)) {
                                android.util.Log.d(
                                    "AndroidxInkHistoryRenderer",
                                    "skip page pageSpec.index=${pageSpec.index} paperRectDocument=$paperRectDocument visibleRect=$visibleRect"
                                )
                                return@pageLoop
                            }
                        }

                        val pageSaveCount = canvas.save()
                        try {
                            canvas.clipRect(paperRectDocument)

                            val pageStrokes = drawingData.strokesInPage(pageSpec.index)
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            }
                        } finally {
                            canvas.restoreToCount(pageSaveCount)
                        }
                    }
                }
            } else {
                val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions
                if (dimensions != null) {
                    val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())

                    state.pageBackgroundRenderer.render(canvas, null, state)

                    // Apply the global transform at canvas level - all coordinates should be in document space.
                    canvas.concat(documentToScreenMatrix)

                    val pageSaveCount = canvas.save()
                    try {
                        canvas.clipRect(paperRect)

                        synchronized(drawingData.lock) {
                            val pageStrokes = drawingData.strokesInPage(0)
                            if (pageStrokes.isNotEmpty()) {
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null) {
                                        if (!intersects(bounds, visibleRect)) {
                                            skippedViewportStrokeCount += 1
                                            return@strokeLoop
                                        }
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            }
                        }
                    } finally {
                        canvas.restoreToCount(pageSaveCount)
                    }
                }
            }
        } finally {
            canvas.restore()
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "render complete revision=${state.contentRevision} strokes=${drawingData.strokes.size} rendered=$renderedStrokeCount skippedHidden=$skippedHiddenStrokeCount skippedViewport=$skippedViewportStrokeCount canvasHw=${canvas.isHardwareAccelerated}"
            )
        }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        if (shouldUsePreviewRenderer(stroke)) {
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "drawStroke: strokeId=${stroke.id} using preview fallback due to incomplete geometry"
            )
            StrokePreviewRenderer.drawStroke(canvas, stroke)
            return
        }

        try {
            val bounds = stroke.bounds
            val inkStroke = stroke.inkStroke
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "drawStroke: strokeId=${stroke.id} bounds=$bounds inkStroke=$inkStroke"
            )
            // Canvas is already transformed to document space, so use identity matrix
            // textureAnimationProgress=0f means no animation
            strokeRenderer.draw(canvas, stroke.inkStroke, identityMatrix, 0f)
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; falling back to preview drawing",
                e
            )
            try {
                StrokePreviewRenderer.drawStroke(canvas, stroke)
            } catch (fallbackError: Throwable) {
                android.util.Log.w(
                    "AndroidxInkHistoryRenderer",
                    "Preview fallback failed for strokeId=${stroke.id}; skipping stroke",
                    fallbackError
                )
            }
        }
    }

    private fun shouldUsePreviewRenderer(stroke: Stroke): Boolean {
        if (stroke.bounds == null) {
            return true
        }
        return stroke.geomData.isNullOrEmpty()
    }
}