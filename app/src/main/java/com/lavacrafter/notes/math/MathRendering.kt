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
import com.lavacrafter.notes.math.compute.functionRenderViewport

class MathWidgetRenderer(
    var renderConfig: MathRenderConfig = MathRenderConfig.Default,
    var computedContent: Map<Long, MathComputedContent> = emptyMap(),
    var preparedFunctions: MathPreparedFunctions? = null,
    var strictFunctions: Boolean = false,
) {
    private val exactRenderer = MathExactRenderer()
    private val graphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coordinateLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A6472.toInt() }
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
    var functionsStale: Boolean = false
    /** Words drawn on math content; owners set it from their context ([MathRenderText.of]). */
    var text: MathRenderText = MathRenderText.Fallback
    var functionStatusText: String? = null
    /**
     * P6-3: size of each function's conditions text ("x ≠ 1", drawn below its label point): screen px
     * when set (the math page), else 12 document px like the other document labels (canvas, PDF).
     */
    var conditionScreenTextPx: Float? = null
    /** P6-3: open-circle radius in screen px when set (the math page), else 5 document px. */
    var holeScreenRadiusPx: Float? = null
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val conditionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL) }
    private val conditionLabels = mutableListOf<Triple<Float, Float, Pair<String, Int>>>()

    fun draw(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean = false,
        showAnchors: Boolean = false,
        showWidgetChrome: Boolean = true,
        showPointCoordinates: Boolean = false,
        showDocumentLabels: Boolean = false,
    ) {
        if (!widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.documentBounds(), viewport)) {
            CanvasPerformanceMetrics.recordMathOffscreenSkip()
            return
        }

        val saveCount = canvas.save()
        try {
            drawBody(canvas, widget, zoom, visibleDocumentRect = viewport)
            drawChrome(
                canvas = canvas,
                widget = widget,
                viewport = viewport,
                zoom = zoom,
                selected = selected,
                showAnchors = showAnchors,
                showWidgetChrome = showWidgetChrome,
                showPointCoordinates = showPointCoordinates,
                showDocumentLabels = showDocumentLabels,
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
        // P7-C1: an undefined construction is not drawn anywhere (page, canvas, preview, PDF).
        if (!widget.isDefined) return
        CanvasPerformanceMetrics.recordMathRendererEntry()
        // A timed-out rebuild shows the last result faded.
        val bodySaveCount = if (widget.outdated) canvas.saveLayerAlpha(null, 115) else canvas.save()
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
            val renderViewport = widget.functionRenderViewport(visibleDocumentRect, zoom)
            canvas.clipRect(renderViewport)
            drawBackground(canvas, widget)
            if (widget.isEmbedWidget() && widget.gridVisible) {
                // P7-B2: an embed draws its source page's coordinate system, with number labels.
                drawEmbedCoordinates(canvas, widget, zoom, renderViewport, contentToDocument, documentToContent)
            } else {
                if (widget.gridVisible) {
                    drawGrid(canvas, widget, renderZoom, renderViewport)
                }
                if (widget.axisVisible) {
                    drawAxes(canvas, widget, renderZoom, renderViewport)
                }
            }
            if (widget.embedSourceMissing) {
                drawEmbedSourceMissingPlaceholder(canvas, widget, renderZoom, renderViewport)
                return
            }
            val pointCenter = FloatArray(2)
            conditionLabels.clear()
            val computed = computedContent[widget.id]
            if (computed != null) {
                configurePaint(graphPaint, computed.color, if (computed.stale) 0.45f else 1f,
                    Paint.Style.STROKE, computed.strokeWidthPx / renderZoom)
                computed.geometry?.draw(canvas, graphPaint)
                if (computed.stale || computed.geometry == null) {
                    embedPlaceholderPaint.color = android.graphics.Color.DKGRAY
                    embedPlaceholderPaint.textSize = 12f / renderZoom
                    canvas.drawText(if (computed.geometry == null) text.pending else text.stale,
                        renderViewport.centerX(), renderViewport.top + 18f / renderZoom, embedPlaceholderPaint)
                }
            }
            widget.geoObjects.forEach { geoObject ->
                if (computed != null && geoObject.isPlotted()) return@forEach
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
                        widget = widget,
                        // Where the overlay puts the function's label: the visible part of the widget.
                        labelViewport = visibleDocumentRect?.let { widget.visibleLabelContentRect(it) } ?: renderViewport,
                        documentZoom = zoom,
                    )
                    is GeoObject.Curve -> drawCurve(canvas, geoObject, renderZoom, renderViewport, widget)
                }
            }
            if (conditionLabels.isNotEmpty() && documentToContent != null) {
                // Text in document space: drawn in the y-up math plane it would be mirrored.
                val saved = canvas.save()
                canvas.concat(documentToContent)
                val screenPx = conditionScreenTextPx
                val point = FloatArray(2)
                // On a zoomed screen (the math page) a tiny text size under a large scale renders squashed;
                // there the text is drawn in view pixels at the mapped point instead.
                @Suppress("DEPRECATION") val toView = if (screenPx != null) android.graphics.Matrix().also(canvas::getMatrix) else null
                conditionLabels.forEach { (x, y, label) ->
                    point[0] = x; point[1] = y
                    contentToDocument.mapPoints(point)
                    conditionPaint.color = label.second
                    if (toView != null && screenPx != null) {
                        toView.mapPoints(point)
                        val inner = canvas.save()
                        canvas.setMatrix(android.graphics.Matrix())
                        conditionPaint.textSize = screenPx
                        canvas.drawText(label.first, point[0] + screenPx * .5f, point[1] + screenPx * 1.4f, conditionPaint)
                        canvas.restoreToCount(inner)
                    } else {
                        conditionPaint.textSize = 12f
                        canvas.drawText(label.first, point[0] + 6f, point[1] + 16.8f, conditionPaint)
                    }
                }
                canvas.restoreToCount(saved)
            }
            if (computed?.calculation != null && documentToContent != null) {
                canvas.concat(documentToContent)
                exactRenderer.draw(canvas, computed.calculation, computed.calculationStale, widget.bounds, zoom, widget.rotationDegrees, text)
            }
        } finally {
            canvas.restoreToCount(bodySaveCount)
        }
    }

    internal fun drawChrome(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean = false,
        showAnchors: Boolean = false,
        showWidgetChrome: Boolean = true,
        showPointCoordinates: Boolean = false,
        /**
         * Output without a screen overlay (PDF, cold preview): draws the coordinate, length and
         * radius labels the overlay shows on screen for widgets whose labels are always on.
         */
        showDocumentLabels: Boolean = false,
    ) {
        if (!widget.isDefined) return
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
            val alwaysOnLabels = showDocumentLabels && displayWidget.measurementDisplayMode.shouldShowMeasurements(false)
            if (showPointCoordinates || alwaysOnLabels) {
                val labels = collectDocumentLabels(displayWidget, viewport, measurementBounds, includeMeasurements = alwaysOnLabels)
                if (labels.isNotEmpty()) {
                    drawPointCoordinateLabels(canvas, labels)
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
        embedPlaceholderPaint.textAlign = Paint.Align.CENTER
        // Content space has y up: unmirror the text so it reads upright (it was drawn upside down).
        val values = FloatArray(9).also { @Suppress("DEPRECATION") canvas.matrix.getValues(it) }
        val mirrored = values[Matrix.MSCALE_X] * values[Matrix.MSCALE_Y] - values[Matrix.MSKEW_X] * values[Matrix.MSKEW_Y] < 0
        val saved = canvas.save()
        if (mirrored) canvas.scale(1f, -1f, viewport.centerX(), viewport.centerY())
        canvas.drawText(text.sourceMissing, viewport.centerX(), viewport.centerY(), embedPlaceholderPaint)
        canvas.restoreToCount(saved)
        embedPlaceholderPaint.textAlign = Paint.Align.LEFT
        embedPlaceholderPaint.alpha = 255
    }

    /** Text centred at ([x], [y]) that reads upright under a y-up (mirrored) content matrix. */
    private fun drawUnmirroredText(canvas: Canvas, value: String, x: Float, y: Float, paint: Paint) {
        val values = FloatArray(9).also { @Suppress("DEPRECATION") canvas.matrix.getValues(it) }
        val mirrored = values[Matrix.MSCALE_X] * values[Matrix.MSCALE_Y] - values[Matrix.MSKEW_X] * values[Matrix.MSKEW_Y] < 0
        val saved = canvas.save()
        val align = paint.textAlign
        paint.textAlign = Paint.Align.CENTER
        // The line sits below the top edge in both orientations.
        if (mirrored) canvas.scale(1f, -1f, x, y - paint.textSize * .35f)
        canvas.drawText(value, x, y, paint)
        paint.textAlign = align
        canvas.restoreToCount(saved)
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

    private fun drawEmbedCoordinates(canvas: Canvas, widget: MathWidget, zoom: Float, viewport: RectF,
        contentToDocument: Matrix, documentToContent: Matrix?) {
        val grid = MathCoordinateGrid(minorColor = (widget.gridColor and 0x00FFFFFF) or (60 shl 24),
            majorColor = (widget.gridColor and 0x00FFFFFF) or (150 shl 24), axisColor = widget.axisColor)
        // Labels are document pixels on the canvas and in exports (screen pixels / zoom on the math page).
        coordinateLabelPaint.textSize = (conditionScreenTextPx?.let { it / zoom.coerceAtLeast(.001f) } ?: 10f) * .9f
        val labels = grid.draw(canvas, widget.embedCoordinates, viewport, { coordinateLabelPaint.measureText(it) * zoom })
        if (documentToContent == null) return
        val area = RectF(viewport).also(contentToDocument::mapRect)
        val point = FloatArray(2)
        val saved = canvas.save()
        try {
            canvas.concat(documentToContent)
            drawMathCoordinateLabels(canvas, labels, { x, y ->
                point[0] = x.toFloat(); point[1] = y.toFloat(); contentToDocument.mapPoints(point)
                android.graphics.PointF(point[0], point[1])
            }, area, coordinateLabelPaint)
        } finally {
            canvas.restoreToCount(saved)
        }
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

    private fun drawFunctionGraph(canvas: Canvas, graph: GeoObject.FunctionGraph, zoom: Float, viewport: RectF, widget: MathWidget,
        labelViewport: RectF = viewport, documentZoom: Float = zoom) {
        val geometry = preparedFunctions?.geometryFor(widget, graph)
        val unsupported = preparedFunctions?.functionUnsupported(widget, graph) == true
        if (strictFunctions && !unsupported) requireNotNull(geometry) { "Current function geometry is required for rendering" }
        if (geometry != null) {
            val strokeScale = 1f / zoom.coerceAtLeast(.001f)
            configurePaint(graphPaint, graph.color, graph.alpha * if (functionsStale) .45f else 1f,
                Paint.Style.STROKE, graph.strokeWidth * strokeScale)
            graphPaint.strokeCap = Paint.Cap.ROUND
            graphPaint.strokeJoin = Paint.Join.ROUND
            geometry.draw(canvas, graphPaint)
            preparedFunctions?.analysisFor(widget, graph)?.let {
                // Radius in content units: screen px through the document zoom, or document px.
                val radius = (holeScreenRadiusPx?.div(documentZoom.coerceAtLeast(.001f)) ?: 5f) * (documentZoom / zoom.coerceAtLeast(.001f))
                drawFunctionAnalysis(canvas, graph, it, strokeScale, radius, labelViewport, widget)
            }
        }
        if (geometry == null || functionsStale) {
            embedPlaceholderPaint.color = android.graphics.Color.DKGRAY
            embedPlaceholderPaint.textSize = 12f / zoom.coerceAtLeast(.001f)
            val status = if (unsupported) text.status(com.lavacrafter.notes.data.math.MathCalculationStatus.UNSUPPORTED) else functionStatusText ?: text.pending
            // Upright in a mirrored (y-up) coordinate system, as a curve's status.
            drawUnmirroredText(canvas, status, viewport.centerX(), viewport.top + 18f / zoom.coerceAtLeast(.001f), embedPlaceholderPaint)
        }
    }

    /** P7-B4: a curve from the geometry the plugin prepared for this view; nothing when the plugin has no curves. */
    private fun drawCurve(canvas: Canvas, curve: GeoObject.Curve, zoom: Float, viewport: RectF, widget: MathWidget) {
        val functions = preparedFunctions
        val geometry = functions?.geometryFor(widget, curve)
        val unsupported = functions?.curveUnsupported(widget, curve) == true
        if (strictFunctions && !unsupported) requireNotNull(geometry) { "Current curve geometry is required for rendering" }
        val strokeScale = 1f / zoom.coerceAtLeast(.001f)
        if (geometry != null) {
            configurePaint(graphPaint, curve.color, curve.alpha * if (functionsStale) .45f else 1f,
                Paint.Style.STROKE, curve.strokeWidth * strokeScale)
            graphPaint.strokeCap = Paint.Cap.ROUND
            graphPaint.strokeJoin = Paint.Join.ROUND
            geometry.draw(canvas, graphPaint)
        }
        if (geometry == null || functionsStale) {
            embedPlaceholderPaint.color = android.graphics.Color.DKGRAY
            embedPlaceholderPaint.textSize = 12f * strokeScale
            val status = if (unsupported) text.curveUnsupported else functionStatusText ?: text.pending
            drawUnmirroredText(canvas, status, viewport.centerX(), viewport.top + 18f * strokeScale, embedPlaceholderPaint)
        }
    }

    /** Removable holes as open circles on the curve; the conditions as text beside the function. */
    private fun drawFunctionAnalysis(canvas: Canvas, graph: GeoObject.FunctionGraph,
        analysis: com.lavacrafter.notes.math.compute.MathFunctionAnalysis, strokeScale: Float, radius: Float, viewport: RectF, widget: MathWidget) {
        val low = listOfNotNull(graph.domainStart, graph.domainEnd).minOrNull()
        val high = listOfNotNull(graph.domainStart, graph.domainEnd).maxOrNull()
        analysis.holes.forEach { hole ->
            if ((low != null && hole.axisApproximate < low) || (high != null && hole.axisApproximate > high)) return@forEach
            val (x, y) = hole.contentPoint(graph.orientation)
            holePaint.style = Paint.Style.FILL
            holePaint.color = widget.backgroundColor.takeIf { android.graphics.Color.alpha(it) == 255 } ?: android.graphics.Color.WHITE
            canvas.drawCircle(x, y, radius, holePaint)
            configurePaint(holePaint, graph.color, graph.alpha, Paint.Style.STROKE, max(1.5f, graph.strokeWidth * .6f) * strokeScale)
            canvas.drawCircle(x, y, radius, holePaint)
        }
        if (analysis.conditions.isEmpty()) return
        val anchor = preparedFunctions?.labelPoint(widget, graph, viewport) ?: return
        conditionLabels += Triple(anchor.x, anchor.y, analysis.conditionsText() to graph.color)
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

    /**
     * Labels in document space, placed away from the other objects: point coordinates, and with
     * [includeMeasurements] also line lengths and circle radii, with the same text as the overlay.
     */
    private fun collectDocumentLabels(
        widget: MathWidget,
        viewport: RectF,
        measurementBounds: RectF?,
        includeMeasurements: Boolean,
    ): List<PointCoordinateLabel> {
        class Anchor(val objectIndex: Int, val point: Offset, val clearance: Float, val text: String)
        val places = renderConfig.decimalPlaces
        val contentViewport = widget.contentViewportOrDefault()
        val labelContentRect = if (includeMeasurements) widget.visibleLabelContentRect(viewport) else null
        val anchors = mutableListOf<Anchor>()
        fun add(index: Int, content: Offset?, clearance: Float, text: String) {
            val document = content?.let(widget::contentToDocument) ?: return
            if (document.x.isFinite() && document.y.isFinite() && viewport.contains(document.x, document.y)) {
                anchors += Anchor(index, document, clearance, text)
            }
        }
        widget.geoObjects.forEachIndexed { index, shape ->
            when (shape) {
                is GeoObject.Point -> {
                    val content = MathPoint(shape.x, shape.y).toOffset()
                    if (content.x in contentViewport.left..contentViewport.right && content.y in contentViewport.top..contentViewport.bottom) {
                        add(index, content, max(shape.radius, 8f),
                            "(${shape.fieldLabelText("x", shape.x, places)}, ${shape.fieldLabelText("y", shape.y, places)})")
                    }
                }
                is GeoObject.LineSegment -> labelContentRect?.let { rect ->
                    val name = shape.label?.takeIf { it.isNotBlank() } ?: widget.label?.takeIf { it.isNotBlank() } ?: "Line"
                    add(index, visibleLineLabelAnchor(shape, rect), 4f, "($name, ${shape.lineLabelValue(places)})")
                }
                is GeoObject.Circle -> labelContentRect?.let { rect ->
                    add(index, visibleCircleLabelAnchor(shape, rect), 4f, "(r=${shape.fieldLabelText("radius", shape.labelRadius(), places)})")
                }
                is GeoObject.FunctionGraph, is GeoObject.Curve -> Unit
            }
        }
        if (anchors.isEmpty()) {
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

        return anchors.map { anchor ->
            val textWidth = pointCoordinateTextPaint.measureText(anchor.text)
            val textHeight = fontMetrics.descent - fontMetrics.ascent
            val candidateRects = pointCoordinateCandidateRects(
                point = anchor.point,
                pointRadius = anchor.clearance,
                textWidth = textWidth,
                textHeight = textHeight,
                padding = padding
            )
            val obstacleRects = widget.geoObjects.withIndex().mapNotNull { (otherIndex, geoObject) ->
                if (otherIndex == anchor.objectIndex) {
                    null
                } else {
                    geoObject.boundsOrNull()?.let { bounds -> transformRect(matrix, bounds).expanded(labelPadding) }
                }
            } + occupiedRects
            val placement = chooseBestPointCoordinatePlacement(candidateRects, obstacleRects, viewport = allowedBounds, point = anchor.point)
            occupiedRects += placement.expanded(labelPadding)
            PointCoordinateLabel(bounds = placement, text = anchor.text, cornerRadius = cornerRadius, padding = padding)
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
    showPointCoordinates: Boolean = false,
    showDocumentLabels: Boolean = false,
) {
    renderer.draw(
        canvas = this,
        widget = widget,
        viewport = viewport,
        zoom = zoom,
        selected = selected,
        showAnchors = showAnchors,
        showWidgetChrome = showWidgetChrome,
        showPointCoordinates = showPointCoordinates,
        showDocumentLabels = showDocumentLabels,
    )
}

/** A hole's position in the widget's content (math) plane, whatever the function's direction. */
internal fun com.lavacrafter.notes.math.compute.MathFunctionHole.contentPoint(orientation: GraphOrientation): Pair<Float, Float> =
    if (orientation == GraphOrientation.X_OF_Y) valueApproximate.toFloat() to axisApproximate.toFloat()
    else axisApproximate.toFloat() to valueApproximate.toFloat()
