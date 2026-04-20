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
                        
                        // Check visibility in document space before transform
                        if (visibleRect != null) {
                            // Transform visible rect to document space
                            val visibleRectDoc = RectF(visibleRect)
                            val screenToDocMatrix = state.viewportTransform.screenToDocumentMatrix()
                            screenToDocMatrix.mapRect(visibleRectDoc)
                            
                            if (!intersects(paperRectDocument, visibleRectDoc)) {
                                android.util.Log.d(
                                    "AndroidxInkHistoryRenderer",
                                    "skip page pageSpec.index=${pageSpec.index} paperRectDocument=$paperRectDocument visibleRectDoc=$visibleRectDoc"
                                )
                                return@pageLoop
                            }
                        }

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
                                    // Transform bounds to screen space for visibility check
                                    val boundsScreen = RectF(bounds)
                                    documentToScreenMatrix.mapRect(boundsScreen)
                                    if (!intersects(boundsScreen, visibleRect)) {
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
                }
            } else {
                val dimensions = state.canvasConfig.dimensions
                if (dimensions != null) {
                    val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                    drawPaper(canvas, paperRect)
                }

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
                                val boundsScreen = RectF(bounds)
                                documentToScreenMatrix.mapRect(boundsScreen)
                                if (!intersects(boundsScreen, visibleRect)) {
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