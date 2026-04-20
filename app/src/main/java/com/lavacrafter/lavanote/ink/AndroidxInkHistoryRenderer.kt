package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

data class InkHistoryRenderState(
    val drawingData: DrawingData?,
    val hiddenStrokeIds: Set<Int>,
    val canvasConfig: CanvasConfig,
    val pageSize: Size?,
    val documentHeightPx: Float?,
    val pageGapPx: Float,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float? = null,
    val viewportRect: RectF?,
    val contentRevision: Long,
    val pageBackgroundRenderer: PageBackgroundRenderer = PaperPageBackgroundRenderer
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
    private val paperBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(10f, 5f, 5f, Color.argb(80, 0, 0, 0))
    }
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
            // Apply the global transform at canvas level - all coordinates should be in document space
            canvas.concat(documentToScreenMatrix)
            
            android.util.Log.d(
                "AndroidxInkHistoryRenderer",
                "render: canvas.concat documentToScreenMatrix=$documentToScreenMatrix"
            )
            
            if (pageSize != null) {
                val pageLayout = PageLayout(pageSize.width.toFloat(), pageSize.height.toFloat(), state.pageGapPx)
                val effectiveDocumentHeight = (state.documentHeightPx ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
                val pageSpecs = pageLayout.pageSpecs(effectiveDocumentHeight)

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
                            drawPaper(canvas, paperRectDocument)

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
                val dimensions = state.canvasConfig.dimensions
                if (dimensions != null) {
                    val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                    val pageSaveCount = canvas.save()
                    try {
                        canvas.clipRect(paperRect)
                        drawPaper(canvas, paperRect)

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

    private fun drawPaper(canvas: Canvas, paperRect: RectF) {
        canvas.drawRect(paperRect, paperBackgroundPaint)
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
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
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; skipping stroke",
                e
            )
        }
    }
}