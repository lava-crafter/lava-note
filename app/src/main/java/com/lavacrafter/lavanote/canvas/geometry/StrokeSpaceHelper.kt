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
import kotlin.math.min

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

    fun pageLocalToScreenMatrix(
        pageRect: RectF?,
        viewportRect: RectF,
        viewportTransform: CanvasViewportTransform,
    ): Matrix? {
        if (pageRect == null) {
            return null
        }
        val scale = viewportTransform.safeScale.toDouble().coerceAtLeast(0.001)
        val viewportLeft = viewportRect.left.toDouble()
        val viewportTop = viewportRect.top.toDouble()
        val viewportBottom = viewportRect.bottom.toDouble()
        val viewportScreenLeft = viewportLeft * scale + viewportTransform.offsetX.toDouble()
        val viewportScreenTop = if (viewportTransform.invertYAxis) {
            viewportTransform.offsetY.toDouble() - viewportBottom * scale
        } else {
            viewportTop * scale + viewportTransform.offsetY.toDouble()
        }
        val translateX = ((pageRect.left.toDouble() - viewportLeft) * scale + viewportScreenLeft).toFloat()
        val translateY = if (viewportTransform.invertYAxis) {
            ((viewportBottom - pageRect.top.toDouble()) * scale + viewportScreenTop).toFloat()
        } else {
            ((pageRect.top.toDouble() - viewportTop) * scale + viewportScreenTop).toFloat()
        }
        val scaleY = if (viewportTransform.invertYAxis) -scale.toFloat() else scale.toFloat()
        return Matrix().apply {
            setValues(
                floatArrayOf(
                    scale.toFloat(), 0f, translateX,
                    0f, scaleY, translateY,
                    0f, 0f, 1f,
                )
            )
        }
    }

    fun documentRectToScreenRect(
        documentRect: RectF,
        viewportRect: RectF,
        viewportTransform: CanvasViewportTransform,
    ): RectF {
        val scale = viewportTransform.safeScale.toDouble().coerceAtLeast(0.001)
        val viewportLeft = viewportRect.left.toDouble()
        val viewportTop = viewportRect.top.toDouble()
        val viewportBottom = viewportRect.bottom.toDouble()
        val viewportScreenLeft = viewportLeft * scale + viewportTransform.offsetX.toDouble()
        val viewportScreenTop = if (viewportTransform.invertYAxis) {
            viewportTransform.offsetY.toDouble() - viewportBottom * scale
        } else {
            viewportTop * scale + viewportTransform.offsetY.toDouble()
        }

        fun screenX(documentX: Float): Double {
            return (documentX.toDouble() - viewportLeft) * scale + viewportScreenLeft
        }

        fun screenY(documentY: Float): Double {
            return if (viewportTransform.invertYAxis) {
                (viewportBottom - documentY.toDouble()) * scale + viewportScreenTop
            } else {
                (documentY.toDouble() - viewportTop) * scale + viewportScreenTop
            }
        }

        val left = screenX(documentRect.left)
        val right = screenX(documentRect.right)
        val top = screenY(documentRect.top)
        val bottom = screenY(documentRect.bottom)
        return RectF(
            min(left, right).toFloat(),
            min(top, bottom).toFloat(),
            max(left, right).toFloat(),
            max(top, bottom).toFloat(),
        )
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
