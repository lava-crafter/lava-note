// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Canvas
import android.graphics.Matrix
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.nativeloader.InkInternalOnlyApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.performance.RenderAllocationProbe

internal fun interface HistoryRasterizer {
    fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult
    fun close() = Unit
}

/** Worker-owned software-bitmap rasterizer for both BASE pages and padded HIGH tiles. */
@OptIn(ExperimentalInkCustomBrushApi::class, InkInternalOnlyApi::class)
internal class AndroidHistoryRasterizer(
    private val strokeDrawer: ((Canvas, InkStroke, Matrix) -> Unit)? = null,
) : HistoryRasterizer {
    private val lifecycleLock = Any()
    @Volatile private var closed = false
    private var activeRasterCalls = 0
    private var strokeRendererCache: CanvasStrokeRenderer? = null
    private var constructionDiagnostic: com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink? = null
    private var constructionTicket: Long? = null

    private fun releaseConstructionDiagnostic() {
        constructionTicket?.let { constructionDiagnostic?.rendererClosed(it) }
        constructionTicket = null
        constructionDiagnostic = null
    }

    override fun close() {
        synchronized(lifecycleLock) {
            closed = true
            if (activeRasterCalls == 0) {
                strokeRendererCache = null
                releaseConstructionDiagnostic()
            }
        }
    }

    private fun strokeRenderer(): CanvasStrokeRenderer? = synchronized(lifecycleLock) {
        if (closed) null
        // Ink 1.1.0-alpha06 through alpha10: default software fallback first allocates a native
        // MeshFormat on every draw, before rejecting Canvas(Bitmap)'s mesh support.
        // This worker owns only ordinary software canvases; select the SAME SDK Path
        // renderer directly. Do not use this factory for screen/hardware canvases.
        else strokeRendererCache ?: CanvasStrokeRenderer.create(forcePathRendering = true)
            .also {
                strokeRendererCache = it
                constructionDiagnostic = com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer
                constructionTicket = constructionDiagnostic?.rendererCreated("worker-path")
            }
    }

    override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
        if (isCanceled() || closed) return HistoryRasterResult.StaleOrCanceled
        synchronized(lifecycleLock) {
            if (closed) return HistoryRasterResult.StaleOrCanceled
            activeRasterCalls++
        }
        try {
            return rasterizeActive(request, isCanceled)
        } finally {
            synchronized(lifecycleLock) {
                activeRasterCalls--
                // The local draw finishes before releasing its SDK native/Path cache references.
                if (closed && activeRasterCalls == 0) {
                    strokeRendererCache = null
                    releaseConstructionDiagnostic()
                }
            }
        }
    }

    private fun rasterizeActive(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
        val renderable = request.page.chunkedStrokes().queryRegions(listOf(request.renderDocumentRect))
        if (renderable.isEmpty()) return HistoryRasterResult.Success(null, emptySet())

        val bitmap = try {
            com.lavacrafter.notes.ink.RenderBitmapAllocation.create(request.widthPx, request.heightPx)
        } catch (_: OutOfMemoryError) {
            return HistoryRasterResult.Failure
        }
        RenderAllocationProbe.allocated("ink", bitmap)
        var transfersBitmapOwnership = false
        try {
            return com.lavacrafter.notes.ink.withBitmapCanvas(bitmap) { canvas ->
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
                        if (isCanceled() || closed) return HistoryRasterResult.StaleOrCanceled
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
                                ?: (strokeRenderer()?.draw(canvas, stroke.inkStroke, strokeToScreen)
                                    ?: return HistoryRasterResult.StaleOrCanceled)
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
                if (renderedIds.isEmpty()) {
                    HistoryRasterResult.Success(null, emptySet())
                } else {
                    transfersBitmapOwnership = true
                    HistoryRasterResult.Success(bitmap, renderedIds)
                }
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
