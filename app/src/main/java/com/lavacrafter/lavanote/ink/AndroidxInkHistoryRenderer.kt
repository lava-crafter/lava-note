package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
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

class AndroidxInkHistoryRenderer : InkHistoryRenderer {
    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val identityMatrix = Matrix()
    private val paperBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(10f, 5f, 5f, Color.argb(80, 0, 0, 0))
    }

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

        canvas.save()
        try {
            if (pageSize != null) {
                val pageLayout = PageLayout(pageSize.width.toFloat(), pageSize.height.toFloat(), state.pageGapPx)
                val effectiveDocumentHeight = (state.documentHeightPx ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
                val pageSpecs = pageLayout.pageSpecs(effectiveDocumentHeight)

                synchronized(drawingData.lock) {
                    pageSpecs.forEach pageLoop@{ pageSpec ->
                        val paperRect = RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx)
                        if (visibleRect != null && !intersects(paperRect, visibleRect)) {
                            return@pageLoop
                        }

                        drawPaper(canvas, paperRect)
                        val pageStrokes = drawingData.strokesInPage(pageSpec.index)
                        if (pageStrokes.isNotEmpty()) {
                            canvas.save()
                            try {
                                canvas.clipRect(paperRect)
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                                        skippedViewportStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            } finally {
                                canvas.restore()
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
                        val dimensions = state.canvasConfig.dimensions
                        if (dimensions != null) {
                            val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                            canvas.save()
                            try {
                                canvas.clipRect(paperRect)
                                pageStrokes.forEach strokeLoop@{ stroke ->
                                    if (stroke.id in state.hiddenStrokeIds) {
                                        skippedHiddenStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    val bounds = stroke.bounds
                                    if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                                        skippedViewportStrokeCount += 1
                                        return@strokeLoop
                                    }
                                    if (strokeDrawer != null) {
                                        strokeDrawer.invoke(stroke.inkStroke)
                                    } else {
                                        drawStroke(canvas, stroke)
                                    }
                                    renderedStrokeCount += 1
                                }
                            } finally {
                                canvas.restore()
                            }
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
            strokeRenderer.draw(canvas, stroke.inkStroke, identityMatrix)
        } catch (e: RuntimeException) {
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; skipping stroke",
                e
            )
        }
    }
}