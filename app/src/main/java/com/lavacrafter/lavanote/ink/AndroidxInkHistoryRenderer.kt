package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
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
    val pageSize: Size?,
    val documentHeightPx: Float?,
    val pageGapPx: Float,
    val viewportTransform: CanvasViewportTransform,
    val viewportRect: RectF?,
    val contentRevision: Long,
    val pageBackgroundRenderer: PageBackgroundRenderer = PaperPageBackgroundRenderer
)

interface InkHistoryRenderer {
    fun render(canvas: Canvas, state: InkHistoryRenderState)
}

class AndroidxInkHistoryRenderer : InkHistoryRenderer {
    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val strokeMatrix = Matrix()
    private val fallbackStrokeIds = HashSet<Int>()

    override fun render(canvas: Canvas, state: InkHistoryRenderState) {
        val pageSize = state.pageSize
        val pageLayout = pageSize?.let { size ->
            PageLayout(size.width.toFloat(), size.height.toFloat(), state.pageGapPx)
        }

        state.pageBackgroundRenderer.render(canvas, pageLayout, state)

        val drawingData = state.drawingData ?: return
        val visibleRect = state.viewportRect

        strokeMatrix.set(state.viewportTransform.documentToScreenMatrix())

        canvas.save()
        try {
            if (pageLayout != null) {
                val effectiveDocumentHeight = (state.documentHeightPx ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
                val pageSpecs = pageLayout.pageSpecs(effectiveDocumentHeight)

                synchronized(drawingData.lock) {
                    pageSpecs.forEach pageLoop@{ pageSpec ->
                        val paperRect = RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx)
                        if (visibleRect != null && !intersects(paperRect, visibleRect)) {
                            return@pageLoop
                        }

                        val pageStrokes = drawingData.strokesInPage(pageSpec.index, visibleRect)
                        if (pageStrokes.isNotEmpty()) {
                            canvas.save()
                            canvas.clipRect(mapToScreenRect(paperRect))
                            pageStrokes.forEach strokeLoop@{ stroke ->
                                if (stroke.id in state.hiddenStrokeIds) {
                                    return@strokeLoop
                                }
                                val bounds = resolveStrokeBounds(stroke)
                                if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                                    return@strokeLoop
                                }
                                drawStrokeSafely(canvas, stroke)
                            }
                            canvas.restore()
                        }
                    }
                }
            } else {
                synchronized(drawingData.lock) {
                    val pageStrokes = drawingData.strokesInPage(0, visibleRect)
                    if (pageStrokes.isNotEmpty()) {
                        val dimensions = state.canvasConfig.dimensions
                        if (dimensions != null) {
                            val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                            canvas.save()
                            canvas.clipRect(mapToScreenRect(paperRect))
                            pageStrokes.forEach strokeLoop@{ stroke ->
                                if (stroke.id in state.hiddenStrokeIds) {
                                    return@strokeLoop
                                }
                                val bounds = resolveStrokeBounds(stroke)
                                if (visibleRect != null && bounds != null && !intersects(bounds, visibleRect)) {
                                    return@strokeLoop
                                }
                                drawStrokeSafely(canvas, stroke)
                            }
                            canvas.restore()
                        }
                    }
                }
            }
        } finally {
            canvas.restore()
        }
    }

    private fun mapToScreenRect(documentRect: RectF): RectF {
        return RectF(documentRect).apply {
            strokeMatrix.mapRect(this)
        }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    private fun resolveStrokeBounds(stroke: Stroke): RectF? {
        stroke.bounds?.let { return it }
        val box = stroke.inkStroke.shape.computeBoundingBox() ?: return null
        return RectF(box.xMin, box.yMin, box.xMax, box.yMax)
    }

    private fun drawStrokeSafely(canvas: Canvas, stroke: Stroke) {
        if (fallbackStrokeIds.contains(stroke.id)) {
            drawFallbackStroke(canvas, stroke)
            return
        }

        try {
            strokeRenderer.draw(canvas, stroke.inkStroke, strokeMatrix)
        } catch (e: RuntimeException) {
            fallbackStrokeIds.add(stroke.id)
            android.util.Log.w(
                "AndroidxInkHistoryRenderer",
                "CanvasStrokeRenderer failed for strokeId=${stroke.id}; use fallback renderer",
                e
            )
            drawFallbackStroke(canvas, stroke)
        }
    }

    private fun drawFallbackStroke(canvas: Canvas, stroke: Stroke) {
        canvas.save()
        try {
            canvas.concat(strokeMatrix)
            StrokePreviewRenderer.drawStroke(canvas, stroke)
        } finally {
            canvas.restore()
        }
    }
}