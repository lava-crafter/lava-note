package com.lavacrafter.notes.math
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

class MathWidgetRenderer(
    var renderConfig: MathRenderConfig = MathRenderConfig.Default,
    var computedContent: Map<Long, MathComputedContent> = emptyMap(),
    var preparedFunctions: MathPreparedFunctions? = null,
) {
    private companion object {
        const val RENDER_OVERSCAN_SCREEN_PX = 48f
    }

    private val exactRenderer = MathExactRenderer()
    private val graphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measurementFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measurementTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointCoordinateFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointCoordinateTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val embedPlaceholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val graphPathCache = object : LinkedHashMap<FunctionGraphSampleKey, Path>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FunctionGraphSampleKey, Path>): Boolean =
            size > 64
    }

    fun draw(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean = false,
        showAnchors: Boolean = false,
        showWidgetChrome: Boolean = true,
        showPointCoordinates: Boolean = false
    ) {
        if (!widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.documentBounds(), viewport)) {
            CanvasPerformanceMetrics.recordMathOffscreenSkip()
            return
        }

        val saveCount = canvas.save()
        try {
            drawBody(canvas, widget, zoom)
            drawChrome(
                canvas = canvas,
                widget = widget,
                viewport = viewport,
                zoom = zoom,
                selected = selected,
                showAnchors = showAnchors,
                showWidgetChrome = showWidgetChrome,
                showPointCoordinates = showPointCoordinates
            )
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    internal fun drawBody(
        canvas: Canvas,
        widget: MathWidget,
        zoom: Float,
        visibleDocumentRect: RectF? = null
    ) {
        CanvasPerformanceMetrics.recordMathRendererEntry()
        val bodySaveCount = canvas.save()
        try {
            val renderZoom = (zoom * widget.contentToDocumentScale()).coerceAtLeast(0.001f)
            val renderOutsideBounds = widget.rendersFunctionOutsideBounds()
            if (renderOutsideBounds && visibleDocumentRect != null) {
                canvas.clipRect(visibleDocumentRect)
            } else if (widget.rotationDegrees == 0f) {
                canvas.clipRect(widget.bounds)
            } else {
                val clipPath = Path().apply { addRect(widget.bounds, Path.Direction.CW) }
                clipPath.transform(Matrix().apply {
                    postRotate(widget.rotationDegrees, widget.bounds.centerX(), widget.bounds.centerY())
                })
                canvas.clipPath(clipPath)
            }
            val contentToDocument = widget.contentToDocumentMatrix()
            val documentToContent = Matrix().takeIf { contentToDocument.invert(it) }
            canvas.concat(contentToDocument)
            val renderViewport = resolveRenderViewport(
                widget = widget,
                visibleDocumentRect = visibleDocumentRect,
                zoom = zoom,
                allowOutsideContentViewport = renderOutsideBounds
            )
            canvas.clipRect(renderViewport)
            drawBackground(canvas, widget)
            if (widget.gridVisible) {
                drawGrid(canvas, widget, renderZoom, renderViewport)
            }
            if (widget.axisVisible) {
                drawAxes(canvas, widget, renderZoom, renderViewport)
            }
            if (widget.embedSourceMissing) {
                drawEmbedSourceMissingPlaceholder(canvas, widget, renderZoom, renderViewport)
                return
            }
            val pointCenter = FloatArray(2)
            val computed = computedContent[widget.id]
            if (computed != null) {
                configurePaint(graphPaint, computed.color, if (computed.stale) 0.45f else 1f,
                    Paint.Style.STROKE, computed.strokeWidthPx / renderZoom)
                computed.geometry?.draw(canvas, graphPaint)
                if (computed.stale || computed.geometry == null) {
                    embedPlaceholderPaint.color = android.graphics.Color.DKGRAY
                    embedPlaceholderPaint.textSize = 12f / renderZoom
                    canvas.drawText(if (computed.geometry == null) "计算待就绪" else "结果已过期",
                        renderViewport.centerX(), renderViewport.top + 18f / renderZoom, embedPlaceholderPaint)
                }
            }
            widget.geoObjects.forEach { geoObject ->
                if (computed != null && geoObject is GeoObject.FunctionGraph) return@forEach
                when (geoObject) {
                    is GeoObject.Point -> drawPoint(
                        canvas, geoObject, zoom, renderZoom, contentToDocument, documentToContent, pointCenter,
                    )
                    is GeoObject.LineSegment -> drawLine(canvas, geoObject, renderZoom, renderViewport)
                    is GeoObject.Circle -> drawCircle(canvas, geoObject, renderZoom)
                    is GeoObject.FunctionGraph -> drawFunctionGraph(
                        canvas = canvas,
                        graph = geoObject,
                        zoom = renderZoom,
                        viewport = renderViewport,
                        ignoreDomain = renderOutsideBounds,
                        widget = widget,
                    )
                }
            }
            if (computed?.calculation != null && documentToContent != null) {
                canvas.concat(documentToContent)
                exactRenderer.draw(canvas, computed.calculation, computed.calculationStale, widget.bounds, zoom, widget.rotationDegrees)
            }
        } finally {
            canvas.restoreToCount(bodySaveCount)
        }
    }

    private fun resolveRenderViewport(
        widget: MathWidget,
        visibleDocumentRect: RectF?,
        zoom: Float,
        allowOutsideContentViewport: Boolean
    ): RectF {
        val contentViewport = widget.contentViewportOrDefault()
        if (visibleDocumentRect == null || visibleDocumentRect.width() <= 0f || visibleDocumentRect.height() <= 0f) {
            return contentViewport
        }

        val mappedVisibleRect = mapDocumentRectToContent(widget, visibleDocumentRect) ?: return contentViewport
        val overscan = (RENDER_OVERSCAN_SCREEN_PX / zoom.coerceAtLeast(0.001f)).coerceIn(0.05f, 48f)
        mappedVisibleRect.inset(-overscan, -overscan)

        if (allowOutsideContentViewport) {
            return mappedVisibleRect
        }

        val left = max(contentViewport.left, mappedVisibleRect.left)
        val top = max(contentViewport.top, mappedVisibleRect.top)
        val right = min(contentViewport.right, mappedVisibleRect.right)
        val bottom = min(contentViewport.bottom, mappedVisibleRect.bottom)
        if (right <= left || bottom <= top) {
            return contentViewport
        }
        return RectF(left, top, right, bottom)
    }

    private fun mapDocumentRectToContent(widget: MathWidget, documentRect: RectF): RectF? {
        val mappedPoints = listOf(
            Offset(documentRect.left, documentRect.top),
            Offset(documentRect.right, documentRect.top),
            Offset(documentRect.left, documentRect.bottom),
            Offset(documentRect.right, documentRect.bottom)
        ).mapNotNull { point ->
            widget.documentToContent(point)
        }
        if (mappedPoints.isEmpty()) {
            return null
        }
        return RectF(
            mappedPoints.minOf { point -> point.x },
            mappedPoints.minOf { point -> point.y },
            mappedPoints.maxOf { point -> point.x },
            mappedPoints.maxOf { point -> point.y }
        )
    }

    internal fun drawChrome(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean = false,
        showAnchors: Boolean = false,
        showWidgetChrome: Boolean = true,
        showPointCoordinates: Boolean = false
    ) {
        drawFrame(canvas, widget, zoom, selected, showWidgetChrome)
        if (showAnchors || selected) {
            drawAnchors(canvas, widget, zoom)
        }
        widget.measurementDisplayWidgets().forEach { displayWidget ->
            val allowTransientMeasurements = selected && !displayWidget.isEmbedWidget()
            val measurementBounds = if (
                displayWidget.measurementDisplayMode.shouldShowMeasurements(allowTransientMeasurements)
            ) {
                drawMeasurements(
                    canvas,
                    displayWidget,
                    zoom,
                    showPointCoordinates,
                    allowTransientMeasurements,
                )
            } else {
                null
            }
            if (showPointCoordinates) {
                val pointCoordinateLabels = collectPointCoordinateLabels(displayWidget, viewport, measurementBounds)
                if (pointCoordinateLabels.isNotEmpty()) {
                    drawPointCoordinateLabels(canvas, pointCoordinateLabels)
                }
            }
        }
    }

    private fun drawEmbedSourceMissingPlaceholder(canvas: Canvas, widget: MathWidget, zoom: Float, viewport: RectF) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        val textSize = min(viewport.width(), viewport.height()).coerceAtLeast(1f) * 0.08f
        embedPlaceholderPaint.style = Paint.Style.STROKE
        embedPlaceholderPaint.strokeWidth = 2f * strokeScale
        embedPlaceholderPaint.color = widget.frameColor
        embedPlaceholderPaint.alpha = 180
        canvas.drawLine(viewport.left, viewport.top, viewport.right, viewport.bottom, embedPlaceholderPaint)
        canvas.drawLine(viewport.right, viewport.top, viewport.left, viewport.bottom, embedPlaceholderPaint)

        embedPlaceholderPaint.style = Paint.Style.FILL
        embedPlaceholderPaint.textSize = textSize.coerceIn(12f * strokeScale, 48f * strokeScale)
        embedPlaceholderPaint.color = widget.axisColor
        embedPlaceholderPaint.alpha = 220
        canvas.drawText("数学源缺失", viewport.centerX(), viewport.centerY(), embedPlaceholderPaint)
        embedPlaceholderPaint.alpha = 255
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

        val saveCount = canvas.save()
        canvas.rotate(widget.rotationDegrees, bounds.centerX(), bounds.centerY())
        framePaint.style = Paint.Style.STROKE
        framePaint.strokeWidth = if (selected) 2.5f * strokeScale else 1.5f * strokeScale
        framePaint.color = if (selected) widget.axisColor else widget.frameColor
        canvas.drawRect(bounds, framePaint)

        if (selected && widget.supportsFrameEditing()) {
            val positions = widget.frameHandlePositions(rotationHandleOffset = 32f * strokeScale)
            val handleRadius = 7f * strokeScale
            val frameHandles = buildList {
                add(positions.topLeft)
                add(positions.topRight)
                add(positions.bottomRight)
                add(positions.bottomLeft)
                if (!widget.isEmbedWidget()) {
                    add(positions.topCenter)
                    add(positions.rightCenter)
                    add(positions.bottomCenter)
                    add(positions.leftCenter)
                }
            }
            frameHandles.forEach { position ->
                drawHandle(canvas, position, handleRadius, strokeScale)
            }
            if (widget.supportsFrameRotation()) {
                canvas.drawLine(positions.topCenter.x, positions.topCenter.y, positions.rotation.x, positions.rotation.y, framePaint)
                drawHandle(canvas, positions.rotation, handleRadius * 0.95f, strokeScale)
            }
        }
        canvas.restoreToCount(saveCount)
    }

    private fun drawGrid(canvas: Canvas, widget: MathWidget, zoom: Float, viewport: RectF) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        val majorSpacing = chooseAdaptiveGridSpacing(widget.gridSpacingPx, zoom)
        val subdivisionCount = widget.gridSubdivisions.coerceAtLeast(1)
        val minorBaseSpacing = (widget.gridSpacingPx / subdivisionCount.toFloat()).coerceAtLeast(1f)
        val minorSpacing = chooseAdaptiveGridSpacing(minorBaseSpacing, zoom, minScreenSpacing = 18f, maxScreenSpacing = 36f).coerceAtMost(majorSpacing)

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

    private fun drawAxes(canvas: Canvas, widget: MathWidget, zoom: Float, viewport: RectF) {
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

    private fun drawPoint(
        canvas: Canvas,
        point: GeoObject.Point,
        zoom: Float,
        fallbackZoom: Float,
        contentToDocument: Matrix,
        documentToContent: Matrix?,
        center: FloatArray,
    ) {
        if (documentToContent == null) {
            val strokeScale = 1f / fallbackZoom.coerceAtLeast(0.001f)
            configurePaint(pointPaint, point.color, point.alpha, Paint.Style.FILL, point.radius * strokeScale)
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), point.radius.coerceAtLeast(1f) * strokeScale, pointPaint)
            return
        }
        // The content viewport can be stretched differently in X and Y (especially when an
        // embed's minimum height is clamped). Draw the point in document space so its radius
        // stays circular and fixed in screen pixels instead of becoming a full-height blob.
        center[0] = point.x.toFloat()
        center[1] = point.y.toFloat()
        contentToDocument.mapPoints(center)
        val saved = canvas.save()
        try {
            canvas.concat(documentToContent)
            val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
            configurePaint(pointPaint, point.color, point.alpha, Paint.Style.FILL, point.radius * strokeScale)
            canvas.drawCircle(center[0], center[1], point.radius.coerceAtLeast(1f) * strokeScale, pointPaint)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun drawLine(canvas: Canvas, line: GeoObject.LineSegment, zoom: Float, viewport: RectF) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        configurePaint(linePaint, line.color, line.alpha, Paint.Style.STROKE, line.strokeWidth * strokeScale)
        linePaint.strokeCap = Paint.Cap.ROUND
        linePaint.strokeJoin = Paint.Join.ROUND
        val endpoints = representedLineDrawEndpoints(line, viewport)
        canvas.drawLine(endpoints.first.x, endpoints.first.y, endpoints.second.x, endpoints.second.y, linePaint)
    }

    private fun drawCircle(canvas: Canvas, circle: GeoObject.Circle, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        if (circle.fillColor != null && circle.fillAlpha > 0f) {
            configurePaint(fillPaint, circle.fillColor, circle.fillAlpha, Paint.Style.FILL, circle.strokeWidth * strokeScale)
            canvas.drawCircle(circle.centerX.toFloat(), circle.centerY.toFloat(), circle.radius.toFloat(), fillPaint)
        }
        configurePaint(linePaint, circle.color, circle.alpha, Paint.Style.STROKE, circle.strokeWidth * strokeScale)
        canvas.drawCircle(circle.centerX.toFloat(), circle.centerY.toFloat(), circle.radius.toFloat(), linePaint)
    }

    private fun representedLineDrawEndpoints(line: GeoObject.LineSegment, viewport: RectF): Pair<Offset, Offset> {
        val start = MathPoint(line.startX, line.startY).toOffset()
        val end = MathPoint(line.endX, line.endY).toOffset()
        if (line.representation == LineRepresentation.SEGMENT) {
            return start to end
        }

        val dx = end.x - start.x
        val dy = end.y - start.y
        val length = hypot(dx, dy)
        if (length <= 1e-4f) {
            return start to end
        }

        val direction = Offset(dx / length, dy / length)
        val viewportCenter = Offset(viewport.centerX(), viewport.centerY())
        val viewportDiagonal = hypot(viewport.width(), viewport.height()).coerceAtLeast(1f)
        val extension = (
            max(distance(start, viewportCenter), distance(end, viewportCenter)) +
                viewportDiagonal * 1.5f
            ).coerceAtLeast(1024f)

        return when (line.representation) {
            LineRepresentation.SEGMENT -> start to end
            LineRepresentation.RAY -> start to Offset(
                x = start.x + direction.x * extension,
                y = start.y + direction.y * extension
            )
            LineRepresentation.LINE -> Offset(
                x = start.x - direction.x * extension,
                y = start.y - direction.y * extension
            ) to Offset(
                x = start.x + direction.x * extension,
                y = start.y + direction.y * extension
            )
        }
    }

    private fun drawFunctionGraph(
        canvas: Canvas,
        graph: GeoObject.FunctionGraph,
        zoom: Float,
        viewport: RectF,
        ignoreDomain: Boolean = false,
        widget: MathWidget,
    ) {
        preparedFunctions?.let { prepared ->
            val geometry = requireNotNull(prepared.geometryFor(widget, graph)) { "Current function geometry is required for rendering" }
            val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
            configurePaint(graphPaint, graph.color, graph.alpha, Paint.Style.STROKE, graph.strokeWidth * strokeScale)
            graphPaint.strokeCap = Paint.Cap.ROUND
            graphPaint.strokeJoin = Paint.Join.ROUND
            geometry.draw(canvas, graphPaint)
            return
        }
        val polyline = sampleFunctionGraphPolyline(graph, viewport, zoom, ignoreDomain)
        if (polyline.points.isEmpty()) return
        val path = graphPathCache[polyline.key] ?: Path().also { created ->
            var startsSegment = true
            polyline.points.forEach { point ->
                if (!point.x.isFinite() || !point.y.isFinite()) {
                    startsSegment = true
                } else if (startsSegment) {
                    created.moveTo(point.x, point.y)
                    startsSegment = false
                } else {
                    created.lineTo(point.x, point.y)
                }
            }
            graphPathCache[polyline.key] = created
        }
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        configurePaint(graphPaint, graph.color, graph.alpha, Paint.Style.STROKE, graph.strokeWidth * strokeScale)
        graphPaint.strokeCap = Paint.Cap.ROUND
        graphPaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, graphPaint)
    }

    private fun drawAnchors(canvas: Canvas, widget: MathWidget, zoom: Float) {
        val strokeScale = 1f / zoom.coerceAtLeast(0.001f)
        val radius = (8f * strokeScale).coerceAtLeast(3f * strokeScale)
        if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
            return
        }
        widget.geoObjects.forEach { geoObject ->
            geoObject.anchors().forEach { anchor ->
                drawHandle(canvas, anchor.toOffset(), radius, strokeScale)
            }
        }
    }

    private fun drawMeasurements(
        canvas: Canvas,
        widget: MathWidget,
        zoom: Float,
        showPointCoordinates: Boolean,
        selected: Boolean
    ): RectF? {
        val shouldHidePointCoordinateMeasurements =
            widget.geoObjects.any { it is GeoObject.Point } &&
                widget.measurementDisplayMode.shouldShowPointCoordinates(selected)
        val hasScreenOverlayMeasurement = widget.geoObjects.any {
            it is GeoObject.LineSegment || it is GeoObject.Circle
        }
        if (hasScreenOverlayMeasurement) {
            return null
        }
        val measurements = widget.measurements().let { items ->
            if (showPointCoordinates || shouldHidePointCoordinateMeasurements) {
                items.filterNot { measurement ->
                    measurement.label.endsWith(".x") || measurement.label.endsWith(".y")
                }
            } else {
                items
            }
        }
        if (measurements.isEmpty()) {
            return null
        }

        val viewport = widget.contentViewportOrDefault()
        val contentZoom = (zoom * widget.contentToDocumentScale()).coerceAtLeast(0.001f)
        val textSize = 12f / contentZoom
        measurementTextPaint.textSize = textSize
        measurementTextPaint.color = android.graphics.Color.BLACK
        measurementTextPaint.alpha = 220
        measurementTextPaint.style = Paint.Style.FILL

        val padding = 8f / contentZoom
        val lineHeight = textSize * 1.35f
        val maxVisible = measurements.take(4)
        val widthEstimate = maxVisible.maxOf { measurement ->
            measurementTextPaint.measureText("${measurement.label}: ${measurement.formattedValue(renderConfig.decimalPlaces)}")
        }.coerceAtLeast(120f / contentZoom)
        val heightEstimate = lineHeight * maxVisible.size + padding * 2f
        val background = RectF(
            viewport.left + 6f / contentZoom,
            viewport.top + 6f / contentZoom,
            viewport.left + 6f / contentZoom + widthEstimate + padding * 2f,
            viewport.top + 6f / contentZoom + heightEstimate
        )

        measurementFillPaint.color = android.graphics.Color.argb(210, 255, 255, 255)
        measurementFillPaint.style = Paint.Style.FILL
        val contentToDocument = widget.contentToDocumentMatrix()
        val saveCount = canvas.save()
        try {
            canvas.concat(contentToDocument)
            val cornerRadius = 8f / contentZoom
            canvas.drawRoundRect(background, cornerRadius, cornerRadius, measurementFillPaint)

            var textY = background.top + padding + lineHeight * 0.8f
            maxVisible.forEach { measurement ->
                canvas.drawText(
                    "${measurement.label}: ${measurement.formattedValue(renderConfig.decimalPlaces)}",
                    background.left + padding,
                    textY,
                    measurementTextPaint,
                )
                textY += lineHeight
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
        return transformRect(contentToDocument, background)
    }

    private fun collectPointCoordinateLabels(
        widget: MathWidget,
        viewport: RectF,
        measurementBounds: RectF?
    ): List<PointCoordinateLabel> {
        val pointObjects = widget.geoObjects.withIndex().mapNotNull { indexedObject ->
            (indexedObject.value as? GeoObject.Point)?.let { indexedObject.index to it }
        }
        if (pointObjects.isEmpty()) {
            return emptyList()
        }

        val textSize = 12f
        pointCoordinateTextPaint.textSize = textSize
        pointCoordinateTextPaint.typeface = Typeface.create("Noto Sans", Typeface.NORMAL)
        pointCoordinateTextPaint.color = android.graphics.Color.BLACK
        pointCoordinateTextPaint.alpha = 230
        pointCoordinateTextPaint.style = Paint.Style.FILL

        pointCoordinateFillPaint.color = android.graphics.Color.argb(170, 255, 255, 255)
        pointCoordinateFillPaint.style = Paint.Style.FILL

        val fontMetrics = pointCoordinateTextPaint.fontMetrics
        val padding = 4f
        val cornerRadius = 5f
        val labelPadding = 4f
        val matrix = widget.contentToDocumentMatrix()
        val occupiedRects = mutableListOf<RectF>()
        val allowedBounds = intersectRect(viewport, widget.documentBounds()) ?: RectF(viewport)

        measurementBounds?.let { occupiedRects += it.expanded(labelPadding) }

        return pointObjects.mapNotNull { (objectIndex, point) ->
            val pointDocument = widget.contentToDocument(MathPoint(point.x, point.y).toOffset())
            val pointRadiusDocument = max(point.radius, 8f)
            val text = "(${formatCoordinate(point.x)}, ${formatCoordinate(point.y)})"
            val textWidth = pointCoordinateTextPaint.measureText(text)
            val textHeight = fontMetrics.descent - fontMetrics.ascent
            val candidateRects = pointCoordinateCandidateRects(
                point = pointDocument,
                pointRadius = pointRadiusDocument,
                textWidth = textWidth,
                textHeight = textHeight,
                padding = padding
            )
            val obstacleRects = widget.geoObjects.withIndex().mapNotNull { (otherIndex, geoObject) ->
                if (otherIndex == objectIndex) {
                    null
                } else {
                    geoObject.boundsOrNull()?.let { bounds -> transformRect(matrix, bounds).expanded(labelPadding) }
                }
            } + occupiedRects
            val placement = chooseBestPointCoordinatePlacement(candidateRects, obstacleRects, viewport = allowedBounds, point = pointDocument)
            occupiedRects += placement.expanded(labelPadding)
            PointCoordinateLabel(bounds = placement, text = text, cornerRadius = cornerRadius, padding = padding)
        }
    }

    private fun drawPointCoordinateLabels(canvas: Canvas, labels: List<PointCoordinateLabel>) {
        if (labels.isNotEmpty()) {
            pointCoordinateTextPaint.textSize = 12f
            pointCoordinateTextPaint.typeface = Typeface.create("Noto Sans", Typeface.NORMAL)
            pointCoordinateTextPaint.color = android.graphics.Color.BLACK
            pointCoordinateTextPaint.alpha = 230
            pointCoordinateTextPaint.style = Paint.Style.FILL

            pointCoordinateFillPaint.color = android.graphics.Color.argb(170, 255, 255, 255)
            pointCoordinateFillPaint.style = Paint.Style.FILL
            val fontMetrics = pointCoordinateTextPaint.fontMetrics
            labels.forEach { label ->
                canvas.drawRoundRect(label.bounds, label.cornerRadius, label.cornerRadius, pointCoordinateFillPaint)
                canvas.drawText(
                    label.text,
                    label.bounds.left + label.padding,
                    label.bounds.top + label.padding - fontMetrics.ascent,
                    pointCoordinateTextPaint
                )
            }
        }
    }

    private fun pointCoordinateCandidateRects(
        point: Offset,
        pointRadius: Float,
        textWidth: Float,
        textHeight: Float,
        padding: Float
    ): List<RectF> {
        val gap = pointRadius + padding
        val horizontalCenter = point.x - textWidth * 0.5f
        val verticalCenter = point.y - textHeight * 0.5f
        return listOf(
            RectF(point.x + gap, point.y - gap - textHeight, point.x + gap + textWidth, point.y - gap),
            RectF(point.x - gap - textWidth, point.y - gap - textHeight, point.x - gap, point.y - gap),
            RectF(point.x + gap, point.y + gap, point.x + gap + textWidth, point.y + gap + textHeight),
            RectF(point.x - gap - textWidth, point.y + gap, point.x - gap, point.y + gap + textHeight),
            RectF(horizontalCenter, point.y - gap - textHeight, horizontalCenter + textWidth, point.y - gap),
            RectF(horizontalCenter, point.y + gap, horizontalCenter + textWidth, point.y + gap + textHeight),
            RectF(point.x - gap - textWidth, verticalCenter, point.x - gap, verticalCenter + textHeight),
            RectF(point.x + gap, verticalCenter, point.x + gap + textWidth, verticalCenter + textHeight)
        )
    }

    private fun chooseBestPointCoordinatePlacement(
        candidates: List<RectF>,
        obstacles: List<RectF>,
        viewport: RectF,
        point: Offset
    ): RectF {
        var bestCandidate = candidates.first()
        var bestScore = Float.POSITIVE_INFINITY
        candidates.forEach { candidate ->
            var score = distance(point, Offset(candidate.centerX(), candidate.centerY()))
            if (!containsRect(viewport, candidate)) {
                score += 10_000f
            }
            obstacles.forEach { obstacle ->
                if (RectF.intersects(candidate, obstacle)) {
                    score += 25_000f + intersectionPenalty(candidate, obstacle)
                }
            }
            if (score < bestScore) {
                bestScore = score
                bestCandidate = candidate
            }
        }
        return bestCandidate
    }

    private fun intersectionPenalty(first: RectF, second: RectF): Float {
        val left = max(first.left, second.left)
        val top = max(first.top, second.top)
        val right = minOf(first.right, second.right)
        val bottom = minOf(first.bottom, second.bottom)
        if (right <= left || bottom <= top) {
            return 0f
        }
        return (right - left) * (bottom - top)
    }

    private fun containsRect(bounds: RectF, candidate: RectF): Boolean {
        return candidate.left >= bounds.left && candidate.top >= bounds.top && candidate.right <= bounds.right && candidate.bottom <= bounds.bottom
    }

    private fun intersectRect(first: RectF, second: RectF): RectF? {
        val left = maxOf(first.left, second.left)
        val top = maxOf(first.top, second.top)
        val right = minOf(first.right, second.right)
        val bottom = minOf(first.bottom, second.bottom)
        return if (right > left && bottom > top) {
            RectF(left, top, right, bottom)
        } else {
            null
        }
    }

    private fun transformRect(matrix: Matrix, rect: RectF): RectF {
        val topLeft = mapPoint(matrix, rect.left, rect.top)
        val topRight = mapPoint(matrix, rect.right, rect.top)
        val bottomRight = mapPoint(matrix, rect.right, rect.bottom)
        val bottomLeft = mapPoint(matrix, rect.left, rect.bottom)
        val left = minOf(topLeft.x, topRight.x, bottomRight.x, bottomLeft.x)
        val top = minOf(topLeft.y, topRight.y, bottomRight.y, bottomLeft.y)
        val right = maxOf(topLeft.x, topRight.x, bottomRight.x, bottomLeft.x)
        val bottom = maxOf(topLeft.y, topRight.y, bottomRight.y, bottomLeft.y)
        return RectF(left, top, right, bottom)
    }

    private fun formatCoordinate(value: Float): String {
        return MathNumberFormatter.format(value.toDouble(), renderConfig.decimalPlaces)
    }

    private fun formatCoordinate(value: Double): String {
        return MathNumberFormatter.format(value, renderConfig.decimalPlaces)
    }

    private data class PointCoordinateLabel(
        val bounds: RectF,
        val text: String,
        val cornerRadius: Float,
        val padding: Float
    )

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
        paint.strokeWidth = strokeWidth.coerceAtLeast(0.001f)
        paint.isAntiAlias = true
    }
}

/** Preserve the scene-culling name while sharing the renderer/overlay policy from MathModels. */
internal fun MathWidget.rendersContentOutsideBounds(): Boolean = rendersFunctionOutsideBounds()

fun Canvas.drawMathWidget(
    widget: MathWidget,
    viewport: RectF,
    zoom: Float,
    renderer: MathWidgetRenderer,
    selected: Boolean = false,
    showAnchors: Boolean = false,
    showWidgetChrome: Boolean = true,
    showPointCoordinates: Boolean = false
) {
    renderer.draw(
        canvas = this,
        widget = widget,
        viewport = viewport,
        zoom = zoom,
        selected = selected,
        showAnchors = showAnchors,
        showWidgetChrome = showWidgetChrome,
        showPointCoordinates = showPointCoordinates
    )
}
