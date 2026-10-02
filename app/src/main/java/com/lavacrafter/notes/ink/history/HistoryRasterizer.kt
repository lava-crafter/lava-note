package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.performance.RenderAllocationProbe

internal fun interface HistoryRasterizer {
    fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult
}

/** Worker-owned software-bitmap rasterizer for both BASE pages and padded HIGH tiles. */
@OptIn(ExperimentalInkCustomBrushApi::class)
internal class AndroidHistoryRasterizer(
    private val strokeDrawer: ((Canvas, InkStroke, Matrix) -> Unit)? = null,
) : HistoryRasterizer {
    private val strokeRenderer by lazy(LazyThreadSafetyMode.NONE) { CanvasStrokeRenderer.create() }

    override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
        if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
        val renderable = request.page.strokeSequence().filter { snapshot ->
            snapshot.documentBounds?.intersects(request.renderDocumentRect) != false
        }.toList()
        if (renderable.isEmpty()) return HistoryRasterResult.Success(null, emptySet())

        val bitmap = try {
            Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return HistoryRasterResult.Failure
        }
        RenderAllocationProbe.allocated("ink", bitmap)
        var transfersBitmapOwnership = false
        try {
            val canvas = Canvas(bitmap)
            val transform = CanvasViewportTransform(
                scale = request.renderScale,
                offsetX = 0f,
                offsetY = if (request.invertYAxis) request.renderDocumentRect.height * request.renderScale else 0f,
                invertYAxis = request.invertYAxis,
            )
            val renderedIds = linkedSetOf<Int>()
            val pageRect = request.page.identity.documentRect.toRectF()
            val originX = request.renderDocumentRect.left.toDouble()
            val originY = request.renderDocumentRect.top.toDouble()
            val pageLocalLeft = pageRect.left - request.renderDocumentRect.left
            val pageLocalTop = pageRect.top - request.renderDocumentRect.top
            val pageLocalRight = pageRect.right - request.renderDocumentRect.left
            val pageLocalBottom = pageRect.bottom - request.renderDocumentRect.top

            val rootSave = canvas.save()
            try {
                canvas.concat(transform.documentToScreenMatrix())
                canvas.clipRect(pageLocalLeft, pageLocalTop, pageLocalRight, pageLocalBottom)
                for (snapshot in renderable) {
                    if (isCanceled()) return HistoryRasterResult.StaleOrCanceled
                    val stroke = snapshot.stroke
                    val strokeToScreen = StrokeSpaceHelper.strokeToScreenMatrix(
                        stroke = stroke,
                        pageRect = pageRect,
                        viewportTransform = transform,
                        localDocumentOriginX = originX,
                        localDocumentOriginY = originY,
                    ) ?: continue
                    val save = canvas.save()
                    try {
                        when (stroke.coordinateSpace) {
                            StrokeCoordinateSpace.PageLocal -> canvas.translate(
                                (pageRect.left.toDouble() - originX).toFloat(),
                                (pageRect.top.toDouble() - originY).toFloat(),
                            )
                            StrokeCoordinateSpace.DocumentGlobal -> canvas.translate(
                                -originX.toFloat(),
                                -originY.toFloat(),
                            )
                        }
                        // CanvasStrokeRenderer expects the Canvas matrix and stroke-to-screen
                        // matrix to describe the same transform. On API < 28 it pre-transforms
                        // the path, then compensates through the Canvas matrix while drawing.
                        // Keeping both matrices aligned avoids either a missing or double transform.
                        strokeDrawer?.invoke(canvas, stroke.inkStroke, strokeToScreen)
                            ?: strokeRenderer.draw(canvas, stroke.inkStroke, strokeToScreen)
                        renderedIds += stroke.id
                    } catch (_: RuntimeException) {
                        // One malformed stroke must not poison the page/tile or the worker.
                    } finally {
                        canvas.restoreToCount(save)
                    }
                }
            } finally {
                canvas.restoreToCount(rootSave)
            }
            return if (renderedIds.isEmpty()) {
                HistoryRasterResult.Success(null, emptySet())
            } else {
                transfersBitmapOwnership = true
                HistoryRasterResult.Success(bitmap, renderedIds)
            }
        } finally {
            if (!transfersBitmapOwnership) {
                try {
                    if (!bitmap.isRecycled) bitmap.recycle()
                } finally {
                    if (bitmap.isRecycled) RenderAllocationProbe.released(bitmap)
                }
            }
        }
    }
}
