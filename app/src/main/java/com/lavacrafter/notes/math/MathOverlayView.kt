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


import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class MathOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private companion object {
        const val BODY_BITMAP_CACHE_MAX_KB = 16 * 1024
        const val BODY_BITMAP_MAX_SIDE_PX = 1536
    }

    private val transformMatrix = Matrix()
    private val renderer = MathWidgetRenderer()
    private val bodyBitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val pointCoordinateTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("Noto Sans", Typeface.NORMAL)
    }
    private var presentedViewportTransformBase: CanvasViewportTransform? = null

    private data class ScreenPointCoordinateLabel(
        val screenPoint: Offset,
        val text: String
    )
    private val bodyBitmapCache = object : LruCache<String, Bitmap>(BODY_BITMAP_CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount / 1024
        }

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) {
                oldValue.recycle()
            }
        }
    }

    var viewportRect: RectF? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value?.let { RectF(it) }
            postInvalidate()
        }

    fun setViewportTransformPresentation(presentedViewportTransform: CanvasViewportTransform?) {
        if (presentedViewportTransform == null) {
            presentedViewportTransformBase = null
            pivotX = 0f
            pivotY = 0f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            return
        }

        val baseTransform = presentedViewportTransformBase ?: viewportTransform.also {
            presentedViewportTransformBase = it
        }
        val scaleRatio = presentedViewportTransform.safeScale / baseTransform.safeScale
        pivotX = 0f
        pivotY = 0f
        scaleX = scaleRatio
        scaleY = scaleRatio
        translationX = (
            (baseTransform.screenOriginDocumentX - presentedViewportTransform.screenOriginDocumentX) *
                presentedViewportTransform.safeScale.toDouble()
            ).toFloat()
        translationY = if (presentedViewportTransform.invertYAxis) {
            (
                (presentedViewportTransform.screenOriginDocumentY - baseTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        } else {
            (
                (baseTransform.screenOriginDocumentY - presentedViewportTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        }
    }

    var showWidgetChrome: Boolean = true
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var renderWidgetBody: Boolean = true
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var renderEmbedBody: Boolean = true
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var selectedWidgetIndex: Int? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var previewWidgetIndex: Int? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var showAnchors: Boolean = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var mathWidgets: List<MathWidget> = emptyList()
        set(value) {
            field = value.toList()
            postInvalidate()
        }

    var previewWidgets: List<MathWidget> = emptyList()
        set(value) {
            field = value.toList()
            postInvalidate()
        }

    var hiddenWidgetIds: Set<Long> = emptySet()
        set(value) {
            val normalized = value.toSet()
            if (field == normalized) {
                return
            }
            field = normalized
            postInvalidate()
        }

    var sceneGeneration: Long = 0L

    var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
        set(value) {
            if (field == value) {
                return
            }
            field = value
            transformMatrix.set(value.documentToScreenMatrix())
            postInvalidate()
        }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(false)
    }

    fun refresh() {
        postInvalidate()
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val visibleRect = viewportRect ?: return
        val widgets = mathWidgets
        val preview = previewWidgets
        if (widgets.isEmpty() && preview.isEmpty()) {
            return
        }

        val screenPointLabels = mutableListOf<ScreenPointCoordinateLabel>()

        canvas.save()
        canvas.concat(transformMatrix)
        try {
            widgets.forEachIndexed { index, widget ->
                if (widget.id in hiddenWidgetIds) {
                    return@forEachIndexed
                }
                val isSelected = index == selectedWidgetIndex
                val isPreview = index == previewWidgetIndex
                val showMeasurements = widget.measurementDisplayMode.shouldShowMeasurements(isSelected || isPreview)
                val showPointCoordinates = widget.measurementDisplayMode.shouldShowPointCoordinates(isSelected || isPreview)
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, isSelected || isPreview, showAnchors || isSelected || isPreview, showWidgetChrome, false)
                if (showPointCoordinates) {
                    collectScreenPointCoordinateLabels(widget, visibleRect, screenPointLabels)
                }
                if (showMeasurements) {
                    collectScreenLineLengthLabels(widget, visibleRect, screenPointLabels)
                    collectScreenCircleRadiusLabels(widget, visibleRect, screenPointLabels)
                    collectScreenFunctionEquationLabels(widget, visibleRect, screenPointLabels)
                }
            }
            preview.forEach { widget ->
                val showMeasurements = widget.measurementDisplayMode.shouldShowMeasurements(true)
                val showPointCoordinates = widget.measurementDisplayMode.shouldShowPointCoordinates(true)
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, true, false, showWidgetChrome, false)
                if (showPointCoordinates) {
                    collectScreenPointCoordinateLabels(widget, visibleRect, screenPointLabels)
                }
                if (showMeasurements) {
                    collectScreenLineLengthLabels(widget, visibleRect, screenPointLabels)
                    collectScreenCircleRadiusLabels(widget, visibleRect, screenPointLabels)
                    collectScreenFunctionEquationLabels(widget, visibleRect, screenPointLabels)
                }
            }
        } finally {
            canvas.restore()
        }

        drawScreenPointCoordinateLabels(canvas, screenPointLabels)
    }

    private fun collectScreenPointCoordinateLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        if (!RectF.intersects(widget.bounds, visibleDocumentRect)) {
            return
        }

        widget.geoObjects.forEach { geoObject ->
            val point = geoObject as? GeoObject.Point ?: return@forEach
            val documentPoint = widget.contentToDocument(Offset(point.x, point.y))
            if (!documentPoint.x.isFinite() || !documentPoint.y.isFinite()) {
                return@forEach
            }
            if (!visibleDocumentRect.contains(documentPoint.x, documentPoint.y)) {
                return@forEach
            }

            val screenPoint = viewportTransform.documentToScreen(documentPoint)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }

            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = "(${formatCoordinate(point.x)}, ${formatCoordinate(point.y)})"
            )
        }
    }

    private fun collectScreenLineLengthLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        if (!RectF.intersects(widget.bounds, visibleDocumentRect)) {
            return
        }

        widget.geoObjects.forEach { geoObject ->
            val line = geoObject as? GeoObject.LineSegment ?: return@forEach
            val lineStart = widget.contentToDocument(Offset(line.startX, line.startY))
            val lineEnd = widget.contentToDocument(Offset(line.endX, line.endY))
            if (!lineStart.x.isFinite() || !lineStart.y.isFinite() || !lineEnd.x.isFinite() || !lineEnd.y.isFinite()) {
                return@forEach
            }

            val midpoint = Offset((lineStart.x + lineEnd.x) * 0.5f, (lineStart.y + lineEnd.y) * 0.5f)
            val screenPoint = viewportTransform.documentToScreen(midpoint)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }

            val label = line.label?.takeIf { it.isNotBlank() }
                ?: widget.label?.takeIf { it.isNotBlank() }
                ?: "Line"
            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = "($label, ${formatCoordinate(distance(lineStart, lineEnd))})"
            )
        }
    }

    private fun collectScreenCircleRadiusLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        if (!RectF.intersects(widget.bounds, visibleDocumentRect)) {
            return
        }

        widget.geoObjects.forEach { geoObject ->
            val circle = geoObject as? GeoObject.Circle ?: return@forEach
            val center = widget.contentToDocument(Offset(circle.centerX, circle.centerY))
            val radiusPoint = widget.contentToDocument(Offset(circle.centerX + circle.radius, circle.centerY))
            if (!center.x.isFinite() || !center.y.isFinite() || !radiusPoint.x.isFinite() || !radiusPoint.y.isFinite()) {
                return@forEach
            }

            val screenPoint = viewportTransform.documentToScreen(radiusPoint)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }

            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = "(r=${formatCoordinate(distance(center, radiusPoint))})"
            )
        }
    }

    private fun collectScreenFunctionEquationLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        val visibleContentRect = widget.visibleContentRect(visibleDocumentRect) ?: return
        widget.geoObjects.forEach { geoObject ->
            val graph = geoObject as? GeoObject.FunctionGraph ?: return@forEach
            val documentPoint = widget.functionLabelDocumentPoint(graph, visibleContentRect) ?: return@forEach
            val screenPoint = viewportTransform.documentToScreen(documentPoint)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }
            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = widget.equationLabel(graph)
            )
        }
    }

    private fun drawScreenPointCoordinateLabels(canvas: Canvas, labels: List<ScreenPointCoordinateLabel>) {
        if (labels.isEmpty()) {
            return
        }

        val density = resources.displayMetrics.density
        val textSize = 12f * density
        val offsetX = 10f * density
        val offsetY = 10f * density
        val minMargin = 6f * density
        pointCoordinateTextPaint.textSize = textSize

        labels.forEach { label ->
            val textWidth = pointCoordinateTextPaint.measureText(label.text)
            val x = (label.screenPoint.x + offsetX).coerceIn(minMargin, width.toFloat() - textWidth - minMargin)
            val y = (label.screenPoint.y - offsetY).coerceIn(textSize + minMargin, height.toFloat() - minMargin)
            canvas.drawText(label.text, x, y, pointCoordinateTextPaint)
        }
    }

    private fun formatCoordinate(value: Float): String {
        val normalized = if (abs(value) < 0.0005f) 0f else value
        return "%1$.2f".format(normalized).trimEnd('0').trimEnd('.')
    }

    private fun drawWidget(
        canvas: Canvas,
        widget: MathWidget,
        viewport: RectF,
        zoom: Float,
        selected: Boolean,
        showAnchors: Boolean,
        showWidgetChrome: Boolean,
        showPointCoordinates: Boolean
    ) {
        if (!widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.bounds, viewport)) {
            return
        }

        if (renderWidgetBody && (renderEmbedBody || !widget.isEmbedWidget())) {
            // Always render the body with the vector pipeline so geometry stays perfectly aligned
            // with the document grid. The bitmap cache is kept in place for future use, but bypassed
            // here because the cached path can introduce coordinate drift for math objects.
            renderer.drawBody(canvas, widget, zoom, visibleDocumentRect = viewport)
        }

        if (showWidgetChrome) {
            renderer.drawChrome(
                canvas = canvas,
                widget = widget,
                viewport = viewport,
                zoom = zoom,
                selected = selected,
                showAnchors = showAnchors,
                showWidgetChrome = true,
                showPointCoordinates = showPointCoordinates
            )
        }
    }

    private fun MathWidget.equationLabel(graph: GeoObject.FunctionGraph): String {
        val expressionText = dependency
            ?.takeIf { it.operation == MathEditorOperation.FUNCTION }
            ?.expression
            ?.takeIf { it.isNotBlank() }
            ?: graph.expression
        if ('=' in expressionText) {
            return expressionText
        }
        val left = when (graph.orientation) {
            GraphOrientation.Y_OF_X -> "y"
            GraphOrientation.X_OF_Y -> "x"
        }
        return "$left=$expressionText"
    }

    private fun MathWidget.visibleContentRect(visibleDocumentRect: RectF): RectF? {
        val mappedPoints = listOf(
            Offset(visibleDocumentRect.left, visibleDocumentRect.top),
            Offset(visibleDocumentRect.right, visibleDocumentRect.top),
            Offset(visibleDocumentRect.left, visibleDocumentRect.bottom),
            Offset(visibleDocumentRect.right, visibleDocumentRect.bottom)
        ).mapNotNull { point -> documentToContent(point) }
        if (mappedPoints.isEmpty()) {
            return null
        }
        return RectF(
            mappedPoints.minOf { it.x },
            mappedPoints.minOf { it.y },
            mappedPoints.maxOf { it.x },
            mappedPoints.maxOf { it.y }
        )
    }

    private fun MathWidget.functionLabelDocumentPoint(
        graph: GeoObject.FunctionGraph,
        visibleContentRect: RectF
    ): Offset? {
        if (visibleContentRect.width() <= 0f || visibleContentRect.height() <= 0f) {
            return null
        }
        val normalized = normalizeMathExpression(graph.expression, graph.variableName)
        val expression = buildExpression(normalized, graph.variableName) ?: return null
        val contentPoint = when (graph.orientation) {
            GraphOrientation.Y_OF_X -> findVisibleFunctionPoint(
                start = visibleContentRect.left,
                end = visibleContentRect.right,
                dependentMin = visibleContentRect.top,
                dependentMax = visibleContentRect.bottom
            ) { axisValue ->
                evaluateExpression(expression, graph.variableName, axisValue)
            }?.let { (x, y) -> Offset(x, y) }
            GraphOrientation.X_OF_Y -> findVisibleFunctionPoint(
                start = visibleContentRect.top,
                end = visibleContentRect.bottom,
                dependentMin = visibleContentRect.left,
                dependentMax = visibleContentRect.right
            ) { axisValue ->
                evaluateExpression(expression, graph.variableName, axisValue)
            }?.let { (y, x) -> Offset(x, y) }
        } ?: return null
        return contentToDocument(contentPoint)
    }

    private fun findVisibleFunctionPoint(
        start: Float,
        end: Float,
        dependentMin: Float,
        dependentMax: Float,
        evaluate: (Float) -> Float?
    ): Pair<Float, Float>? {
        if (!start.isFinite() || !end.isFinite() || end <= start) {
            return null
        }
        val sampleCount = 81
        val midpoint = (start + end) * 0.5f
        var bestPoint: Pair<Float, Float>? = null
        var bestScore = Float.POSITIVE_INFINITY
        for (index in 0 until sampleCount) {
            val ratio = index.toFloat() / (sampleCount - 1).toFloat()
            val axisValue = start + (end - start) * ratio
            val dependentValue = evaluate(axisValue) ?: continue
            if (!dependentValue.isFinite() || dependentValue !in dependentMin..dependentMax) {
                continue
            }
            val score = abs(axisValue - midpoint)
            if (score < bestScore) {
                bestScore = score
                bestPoint = axisValue to dependentValue
            }
        }
        return bestPoint
    }

    private fun resolveBodyRenderScale(widget: MathWidget, zoom: Float): Float {
        val width = widget.bounds.width().coerceAtLeast(1f)
        val height = widget.bounds.height().coerceAtLeast(1f)
        val safeZoom = max(1f, zoom)
        val bucketStep = if (safeZoom < 2f) 0.25f else 0.5f
        val bucketedZoom = (ceil(safeZoom / bucketStep).toInt().coerceAtLeast(1) * bucketStep)
        val maxScaleForSize = min(BODY_BITMAP_MAX_SIDE_PX / width, BODY_BITMAP_MAX_SIDE_PX / height)
        return min(bucketedZoom, maxScaleForSize)
    }

    private fun shouldUseBodyBitmapCache(widget: MathWidget, zoom: Float): Boolean {
        if (widget.geoObjects.any { it is GeoObject.FunctionGraph }) {
            return false
        }
        val projectedMaxSide = max(widget.bounds.width(), widget.bounds.height()) * zoom.coerceAtLeast(0.001f)
        return projectedMaxSide <= BODY_BITMAP_MAX_SIDE_PX
    }
}

private fun MathWidget.rendersFunctionOutsideBounds(): Boolean {
    val rendersBeyondStoredBounds = geoObjects.any { geoObject ->
        geoObject is GeoObject.FunctionGraph ||
            (geoObject is GeoObject.LineSegment && geoObject.representation != LineRepresentation.SEGMENT)
    }
    return rendersBeyondStoredBounds &&
        backgroundColor == Color.TRANSPARENT &&
        !gridVisible &&
        !axisVisible
}
