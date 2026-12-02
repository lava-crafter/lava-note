// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.geometry

import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import android.util.Size
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlin.math.max

internal object StrokeSpaceHelper {
    private const val TAG = "StrokeSpaceHelper"
    private val warnedMissingPageRectStrokeIds = HashSet<Int>()

    fun resolvePageRect(
        pageIndex: Int,
        pageLayout: PageLayout?,
        canvasDimensions: Size? = null,
        canvasConfig: CanvasConfig? = null,
    ): RectF? {
        pageLayout?.pageRect(pageIndex)?.let { return it }
        if (pageIndex != 0) {
            return null
        }
        val dimensions = canvasDimensions ?: canvasConfig?.dimensions ?: return null
        return RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
    }

    fun resolvePageRect(
        stroke: Stroke,
        pageLayout: PageLayout?,
        canvasDimensions: Size? = null,
        canvasConfig: CanvasConfig? = null,
    ): RectF? {
        return resolvePageRect(
            pageIndex = stroke.pageIndex,
            pageLayout = pageLayout,
            canvasDimensions = canvasDimensions,
            canvasConfig = canvasConfig,
        )
    }

    fun strokeBoundsInOwnSpace(stroke: Stroke): RectF? {
        stroke.bounds?.let { return RectF(it) }
        return pointsBounds(stroke.points)
    }

    fun strokeBoundsInDocument(stroke: Stroke, pageRect: RectF?): RectF? {
        val bounds = strokeBoundsInOwnSpace(stroke) ?: return null
        return when (stroke.coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> bounds
            StrokeCoordinateSpace.PageLocal -> {
                if (pageRect == null) {
                    warnMissingPageRectOnce(stroke)
                    null
                } else {
                    CoordinateMapper.pageLocalRectToDocument(bounds, pageRect)
                }
            }
        }
    }

    fun documentPointToStrokeSpace(x: Float, y: Float, stroke: Stroke, pageRect: RectF?): PointF? {
        return when (stroke.coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> PointF(x, y)
            StrokeCoordinateSpace.PageLocal -> {
                if (pageRect == null) {
                    warnMissingPageRectOnce(stroke)
                    null
                } else {
                    CoordinateMapper.documentToPageLocal(PointF(x, y), pageRect)
                }
            }
        }
    }

    fun documentRectToStrokeSpace(rect: RectF, stroke: Stroke, pageRect: RectF?): RectF? {
        return when (stroke.coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> RectF(rect)
            StrokeCoordinateSpace.PageLocal -> {
                if (pageRect == null) {
                    warnMissingPageRectOnce(stroke)
                    null
                } else {
                    CoordinateMapper.documentRectToPageLocal(rect, pageRect)
                }
            }
        }
    }

    fun strokeToDocumentMatrix(stroke: Stroke, pageRect: RectF?): Matrix? {
        return when (stroke.coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> Matrix()
            StrokeCoordinateSpace.PageLocal -> {
                if (pageRect == null) {
                    warnMissingPageRectOnce(stroke)
                    null
                } else {
                    Matrix().apply { setTranslate(pageRect.left, pageRect.top) }
                }
            }
        }
    }

    fun strokeToScreenMatrix(
        stroke: Stroke,
        pageRect: RectF?,
        documentToScreenMatrix: Matrix,
    ): Matrix? {
        val strokeToDocumentMatrix = strokeToDocumentMatrix(stroke, pageRect) ?: return null
        return Matrix().apply { setConcat(documentToScreenMatrix, strokeToDocumentMatrix) }
    }

    fun strokeToScreenMatrix(
        stroke: Stroke,
        pageRect: RectF?,
        viewportTransform: CanvasViewportTransform,
        localDocumentOriginX: Double = 0.0,
        localDocumentOriginY: Double = 0.0,
    ): Matrix? {
        return when (stroke.coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> viewportTransform.documentToScreenMatrix(
                documentOriginX = -localDocumentOriginX,
                documentOriginY = -localDocumentOriginY,
            )
            StrokeCoordinateSpace.PageLocal -> {
                if (pageRect == null) {
                    warnMissingPageRectOnce(stroke)
                    null
                } else {
                    pageLocalToScreenMatrix(
                        pageRect = pageRect,
                        viewportTransform = viewportTransform,
                        localDocumentOriginX = localDocumentOriginX,
                        localDocumentOriginY = localDocumentOriginY,
                    )
                }
            }
        }
    }

    fun pageLocalToScreenMatrix(
        pageRect: RectF,
        viewportTransform: CanvasViewportTransform,
        localDocumentOriginX: Double = 0.0,
        localDocumentOriginY: Double = 0.0,
    ): Matrix {
        return viewportTransform.documentToScreenMatrix(
            documentOriginX = pageRect.left.toDouble() - localDocumentOriginX,
            documentOriginY = pageRect.top.toDouble() - localDocumentOriginY,
        )
    }

    fun strokeBoundsInScreen(
        stroke: Stroke,
        pageRect: RectF?,
        viewportTransform: CanvasViewportTransform,
        localDocumentOriginX: Double = 0.0,
        localDocumentOriginY: Double = 0.0,
    ): RectF? {
        val bounds = strokeBoundsInOwnSpace(stroke) ?: return null
        val matrix = strokeToScreenMatrix(
            stroke = stroke,
            pageRect = pageRect,
            viewportTransform = viewportTransform,
            localDocumentOriginX = localDocumentOriginX,
            localDocumentOriginY = localDocumentOriginY,
        ) ?: return null
        return RectF(bounds).apply { matrix.mapRect(this) }
    }

    fun inflatedStrokeBoundsInDocument(
        stroke: Stroke,
        pageRect: RectF?,
        brushInflationMultiplier: Float = 2f,
        minimumInflationPx: Float = 2f,
    ): RectF? {
        val bounds = strokeBoundsInDocument(stroke, pageRect) ?: return null
        val inflation = max(stroke.brush.size * brushInflationMultiplier, minimumInflationPx)
        return RectF(bounds).apply { inset(-inflation, -inflation) }
    }

    fun pageBoundsInStrokeSpace(coordinateSpace: StrokeCoordinateSpace, pageRect: RectF): RectF {
        return when (coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> RectF(pageRect)
            StrokeCoordinateSpace.PageLocal -> RectF(0f, 0f, pageRect.width(), pageRect.height())
        }
    }

    private fun pointsBounds(points: List<StrokePoint>): RectF? {
        val firstPoint = points.firstOrNull() ?: return null
        val bounds = RectF(firstPoint.x, firstPoint.y, firstPoint.x, firstPoint.y)
        for (index in 1 until points.size) {
            val point = points[index]
            if (point.x < bounds.left) bounds.left = point.x
            if (point.x > bounds.right) bounds.right = point.x
            if (point.y < bounds.top) bounds.top = point.y
            if (point.y > bounds.bottom) bounds.bottom = point.y
        }
        return bounds
    }

    private fun warnMissingPageRectOnce(stroke: Stroke) {
        val shouldLog = synchronized(warnedMissingPageRectStrokeIds) {
            warnedMissingPageRectStrokeIds.add(stroke.id)
        }
        if (shouldLog) {
            Log.w(TAG, "Missing page rect for PageLocal strokeId=${stroke.id} pageIndex=${stroke.pageIndex}; skipping transform")
        }
    }
}
