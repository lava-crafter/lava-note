package com.lavacrafter.lavanote.math

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import androidx.compose.ui.geometry.Offset
import net.objecthunter.exp4j.Expression
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class MathWidgetRenderer {
    private val reusablePath = Path()
    private val graphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measurementFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measurementTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val expressionCache = object : LinkedHashMap<String, Expression>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Expression>): Boolean {
            return size > 64
        }
    }

    fun draw(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean = false,
        showAnchors: Boolean = false,
        showWidgetChrome: Boolean = true
    ) {
        if (!RectF.intersects(widget.bounds, viewport)) {
            return
        }

        val saveCount = canvas.save()
        try {
            drawFrame(canvas, widget, zoom, selected, showWidgetChrome)
            canvas.clipRect(widget.bounds)
            canvas.concat(widget.contentToDocumentMatrix())
            drawBackground(canvas, widget)
            if (widget.gridVisible) {
                drawGrid(canvas, widget, zoom)
            }
            if (widget.axisVisible) {
                drawAxes(canvas, widget, zoom)
            }
            widget.geoObjects.forEach { geoObject ->
                when (geoObject) {
                    is GeoObject.Point -> drawPoint(canvas, geoObject, zoom)
                    is GeoObject.LineSegment -> drawLine(canvas, geoObject, zoom)
                    is GeoObject.Circle -> drawCircle(canvas, geoObject, zoom)
                    is GeoObject.FunctionGraph -> drawFunctionGraph(canvas, widget, geoObject, zoom)
                }
            }
            if (showAnchors || selected) {
                drawAnchors(canvas, widget, zoom)
            }
            if (widget.measurementDisplayMode.shouldShowMeasurements(selected)) {
                drawMeasurements(canvas, widget, zoom)
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawBackground(canvas: Canvas, widget: MathWidget) {
        if (widget.backgroundColor != android.graphics.Color.TRANSPARENT) {
            fillPaint.color = widget.backgroundColor
            fillPaint.style = Paint.Style.FILL
            canvas.drawRect(widget.contentViewportOrDefault(), fillPaint)
        }
    }

    private fun drawFrame(canvas: Canvas, widget: MathWidget, zoom: Float, selected: Boolean, showWidgetChrome: Boolean) {
        if (!showWidgetChrome || widget.interactionMode == MathWidgetInteractionMode.FUNCTION) {
            return
        }
        val bounds = widget.bounds
        if (bounds.width() <= 0f || bounds.height() <= 0f) {
            return
        }
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)

        framePaint.style = Paint.Style.STROKE
        framePaint.strokeWidth = if (selected) 2.5f * strokeScale else 1.5f * strokeScale
        framePaint.color = if (selected) widget.axisColor else widget.frameColor
        canvas.drawRect(bounds, framePaint)

        if (selected && widget.interactionMode == MathWidgetInteractionMode.DIRECT) {
            val positions = widget.frameHandlePositions(rotationHandleOffset = 32f * strokeScale)
            val handleRadius = 7f * strokeScale
            canvas.drawLine(positions.topCenter.x, positions.topCenter.y, positions.rotation.x, positions.rotation.y, framePaint)
            drawHandle(canvas, positions.rotation, handleRadius * 0.95f, strokeScale)
        }
    }

    private fun drawGrid(canvas: Canvas, widget: MathWidget, zoom: Float) {
        val viewport = widget.contentViewportOrDefault()
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        val majorSpacing = chooseAdaptiveGridSpacing(widget.gridSpacingPx, zoom)
        val subdivisionCount = widget.gridSubdivisions.coerceAtLeast(1)
        val minorSpacing = majorSpacing / subdivisionCount.toFloat()

        gridPaint.style = Paint.Style.STROKE
        gridPaint.strokeWidth = 0.8f * strokeScale
        gridPaint.color = widget.gridColor
        gridPaint.alpha = 90

        val startX = floor(viewport.left / minorSpacing) * minorSpacing
        var x = startX
        while (x <= viewport.right + minorSpacing) {
            gridPaint.alpha = if (isMajorGridLine(x, majorSpacing)) 150 else 60
            canvas.drawLine(x, viewport.top, x, viewport.bottom, gridPaint)
            x += minorSpacing
        }

        val startY = floor(viewport.top / minorSpacing) * minorSpacing
        var y = startY
        while (y <= viewport.bottom + minorSpacing) {
            gridPaint.alpha = if (isMajorGridLine(y, majorSpacing)) 150 else 60
            canvas.drawLine(viewport.left, y, viewport.right, y, gridPaint)
            y += minorSpacing
        }
    }

    private fun drawAxes(canvas: Canvas, widget: MathWidget, zoom: Float) {
        val viewport = widget.contentViewportOrDefault()
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        axisPaint.style = Paint.Style.STROKE
        axisPaint.strokeWidth = 1.5f * strokeScale
        axisPaint.color = widget.axisColor
        axisPaint.alpha = 200

        if (0f in viewport.left..viewport.right) {
            canvas.drawLine(0f, viewport.top, 0f, viewport.bottom, axisPaint)
        }
        if (0f in viewport.top..viewport.bottom) {
            canvas.drawLine(viewport.left, 0f, viewport.right, 0f, axisPaint)
        }
    }

    private fun drawPoint(canvas: Canvas, point: GeoObject.Point, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        configurePaint(pointPaint, point.color, point.alpha, Paint.Style.FILL, point.radius * strokeScale)
        canvas.drawCircle(point.x, point.y, point.radius.coerceAtLeast(1f) * strokeScale, pointPaint)
    }

    private fun drawLine(canvas: Canvas, line: GeoObject.LineSegment, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        configurePaint(linePaint, line.color, line.alpha, Paint.Style.STROKE, line.strokeWidth * strokeScale)
        linePaint.strokeCap = Paint.Cap.ROUND
        linePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawLine(line.startX, line.startY, line.endX, line.endY, linePaint)
    }

    private fun drawCircle(canvas: Canvas, circle: GeoObject.Circle, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        if (circle.fillColor != null && circle.fillAlpha > 0f) {
            configurePaint(fillPaint, circle.fillColor, circle.fillAlpha, Paint.Style.FILL, circle.strokeWidth * strokeScale)
            canvas.drawCircle(circle.centerX, circle.centerY, circle.radius, fillPaint)
        }
        configurePaint(linePaint, circle.color, circle.alpha, Paint.Style.STROKE, circle.strokeWidth * strokeScale)
        canvas.drawCircle(circle.centerX, circle.centerY, circle.radius, linePaint)
    }

    private fun drawFunctionGraph(canvas: Canvas, widget: MathWidget, graph: GeoObject.FunctionGraph, zoom: Float) {
        val normalized = normalizeMathExpression(graph.expression, graph.variableName)
        val expression = compileExpression(normalized, graph.variableName) ?: return
        val viewport = widget.contentViewportOrDefault()
        val spacing = (graph.sampleSpacingPx / zoom.coerceAtLeast(0.001f)).coerceIn(1f, 24f)
        val verticalMargin = viewport.height() * 0.5f
        val jumpThreshold = viewport.height() * 0.75f

        reusablePath.rewind()
        var hasPreviousPoint = false
        var previousAxisValue = 0f
        when (graph.orientation) {
            GraphOrientation.Y_OF_X -> {
                val start = graph.domainStart ?: viewport.left
                val end = graph.domainEnd ?: viewport.right
                var x = start
                while (x <= end + 0.001f) {
                    val y = evaluateExpression(expression, graph.variableName, x)
                    if (y != null && y.isFinite() && y >= viewport.top - verticalMargin && y <= viewport.bottom + verticalMargin) {
                        if (!hasPreviousPoint || abs(y - previousAxisValue) > jumpThreshold) {
                            reusablePath.moveTo(x, y)
                        } else {
                            reusablePath.lineTo(x, y)
                        }
                        hasPreviousPoint = true
                        previousAxisValue = y
                    } else {
                        hasPreviousPoint = false
                    }
                    x += spacing
                }
            }
            GraphOrientation.X_OF_Y -> {
                val start = graph.domainStart ?: viewport.top
                val end = graph.domainEnd ?: viewport.bottom
                var y = start
                while (y <= end + 0.001f) {
                    val x = evaluateExpression(expression, graph.variableName, y)
                    if (x != null && x.isFinite() && x >= viewport.left - verticalMargin && x <= viewport.right + verticalMargin) {
                        if (!hasPreviousPoint || abs(x - previousAxisValue) > jumpThreshold) {
                            reusablePath.moveTo(x, y)
                        } else {
                            reusablePath.lineTo(x, y)
                        }
                        hasPreviousPoint = true
                        previousAxisValue = x
                    } else {
                        hasPreviousPoint = false
                    }
                    y += spacing
                }
            }
        }

        if (reusablePath.isEmpty) {
            return
        }

        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        configurePaint(graphPaint, graph.color, graph.alpha, Paint.Style.STROKE, graph.strokeWidth * strokeScale)
        graphPaint.strokeCap = Paint.Cap.ROUND
        graphPaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(reusablePath, graphPaint)
    }

    private fun compileExpression(expression: String, variableName: String): Expression? {
        val cacheKey = "$variableName::$expression"
        expressionCache[cacheKey]?.let { return it }
        return try {
            val compiled = buildExpression(expression, variableName) ?: return null
            expressionCache[cacheKey] = compiled
            compiled
        } catch (throwable: Throwable) {
            Log.w("MathWidgetRenderer", "Invalid expression: $expression", throwable)
            null
        }
    }

    private fun drawAnchors(canvas: Canvas, widget: MathWidget, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        val radius = (8f * strokeScale).coerceAtLeast(3f * strokeScale)
        if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
            return
        }
        widget.geoObjects.forEach { geoObject ->
            geoObject.anchors().forEach { anchor ->
                drawHandle(canvas, Offset(anchor.x, anchor.y), radius, strokeScale)
            }
        }
    }

    private fun drawMeasurements(canvas: Canvas, widget: MathWidget, zoom: Float) {
        val measurements = widget.measurements()
        if (measurements.isEmpty()) {
            return
        }

        val viewport = widget.contentViewportOrDefault()
        val textSize = (12f / zoom.coerceAtLeast(0.001f)).coerceAtLeast(8f)
        measurementTextPaint.textSize = textSize
        measurementTextPaint.color = android.graphics.Color.BLACK
        measurementTextPaint.alpha = 220
        measurementTextPaint.style = Paint.Style.FILL

        val padding = 8f / zoom.coerceAtLeast(0.001f)
        val lineHeight = textSize * 1.35f
        val maxVisible = measurements.take(4)
        val widthEstimate = maxVisible.maxOf { measurement ->
            measurementTextPaint.measureText("${measurement.label}: ${measurement.formattedValue()}")
        }.coerceAtLeast(120f / zoom.coerceAtLeast(0.001f))
        val heightEstimate = lineHeight * maxVisible.size + padding * 2f
        val background = RectF(
            viewport.left + 6f,
            viewport.top + 6f,
            viewport.left + 6f + widthEstimate + padding * 2f,
            viewport.top + 6f + heightEstimate
        )

        measurementFillPaint.color = android.graphics.Color.argb(210, 255, 255, 255)
        measurementFillPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(background, 8f, 8f, measurementFillPaint)

        var textY = background.top + padding + lineHeight * 0.8f
        maxVisible.forEach { measurement ->
            canvas.drawText("${measurement.label}: ${measurement.formattedValue()}", background.left + padding, textY, measurementTextPaint)
            textY += lineHeight
        }
    }

    private fun drawHandle(canvas: Canvas, point: Offset, radius: Float, strokeScale: Float) {
        fillPaint.color = android.graphics.Color.WHITE
        fillPaint.style = Paint.Style.FILL
        canvas.drawCircle(point.x, point.y, radius, fillPaint)
        framePaint.color = android.graphics.Color.BLACK
        framePaint.style = Paint.Style.STROKE
        framePaint.strokeWidth = 1f * strokeScale
        canvas.drawCircle(point.x, point.y, radius, framePaint)
    }

    private fun isMajorGridLine(value: Float, majorSpacing: Float): Boolean {
        val normalized = abs(value / majorSpacing)
        return abs(normalized - normalized.roundToInt()) <= 0.01f
    }

    private fun configurePaint(
        paint: Paint,
        color: Int,
        alpha: Float,
        style: Paint.Style,
        strokeWidth: Float
    ) {
        paint.color = color
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        paint.style = style
        paint.strokeWidth = strokeWidth.coerceAtLeast(0.01f)
        paint.isAntiAlias = true
    }
}

fun Canvas.drawMathWidget(
    widget: MathWidget,
    viewport: RectF,
    zoom: Float,
    renderer: MathWidgetRenderer,
    selected: Boolean = false,
    showAnchors: Boolean = false,
    showWidgetChrome: Boolean = true
) {
    renderer.draw(
        canvas = this,
        widget = widget,
        viewport = viewport,
        zoom = zoom,
        selected = selected,
        showAnchors = showAnchors,
        showWidgetChrome = showWidgetChrome
    )
}
