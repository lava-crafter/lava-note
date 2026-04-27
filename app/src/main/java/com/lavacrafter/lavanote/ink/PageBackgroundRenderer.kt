package com.lavacrafter.notes.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout

interface PageBackgroundRenderer {
    val cacheRevision: Long
        get() = 0L

    fun render(canvas: Canvas, pageLayout: PageLayout?, state: InkHistoryRenderState)
    
    fun close() {}
}

object BlankPageBackgroundRenderer : PageBackgroundRenderer {
    override fun render(canvas: Canvas, pageLayout: PageLayout?, state: InkHistoryRenderState) {
        // Intentionally empty.
    }
}

object CanvasPageBackgroundRenderer : PageBackgroundRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 252, 252)
        style = Paint.Style.FILL
    }
    private val transformMatrix = Matrix()
    private val screenRect = RectF()

    override fun render(canvas: Canvas, pageLayout: PageLayout?, state: InkHistoryRenderState) {
        transformMatrix.set(state.viewportTransform.documentToScreenMatrix())
        val documentHeightPx = state.documentHeightPx

        if (pageLayout != null && documentHeightPx != null) {
            pageLayout.pageSpecs(documentHeightPx).forEach { pageSpec ->
                drawCanvas(canvas, RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx))
            }
            return
        }

        val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions ?: return
        drawCanvas(canvas, RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()))
    }

    private fun drawCanvas(canvas: Canvas, documentRect: RectF) {
        screenRect.set(documentRect)
        transformMatrix.mapRect(screenRect)
        canvas.drawRect(screenRect, paint)
    }
}

object PaperPageBackgroundRenderer : PageBackgroundRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(10f, 5f, 5f, Color.argb(80, 0, 0, 0))
    }
    private val transformMatrix = Matrix()
    private val screenRect = RectF()

    override fun render(canvas: Canvas, pageLayout: PageLayout?, state: InkHistoryRenderState) {
        transformMatrix.set(state.viewportTransform.documentToScreenMatrix())
        val documentHeightPx = state.documentHeightPx

        if (pageLayout != null && documentHeightPx != null) {
            pageLayout.pageSpecs(documentHeightPx).forEach { pageSpec ->
                drawPaper(canvas, RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx))
            }
            return
        }

        val dimensions = state.canvasConfig.dimensions ?: return
        drawPaper(canvas, RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()))
    }

    private fun drawPaper(canvas: Canvas, documentRect: RectF) {
        screenRect.set(documentRect)
        transformMatrix.mapRect(screenRect)
        canvas.drawRect(screenRect, paint)
    }
}