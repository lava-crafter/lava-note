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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.abs

internal fun MathWidget.functionLabelSearchDocumentRect(visibleDocumentRect: RectF): RectF? {
    val widgetBounds = if (rotationDegrees == 0f) bounds else documentBounds()
    val left = maxOf(widgetBounds.left, visibleDocumentRect.left)
    val top = maxOf(widgetBounds.top, visibleDocumentRect.top)
    val right = minOf(widgetBounds.right, visibleDocumentRect.right)
    val bottom = minOf(widgetBounds.bottom, visibleDocumentRect.bottom)
    return if (right > left && bottom > top) {
        RectF().apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
    } else {
        null
    }
}
internal fun GeoObject.LineSegment.labelLength(): Double {
    return kotlin.math.hypot(endX - startX, endY - startY)
}

internal fun GeoObject.Circle.labelRadius(): Double = radius

internal fun visibleLineLabelAnchor(line: GeoObject.LineSegment, visibleContentRect: RectF): Offset? {
    val startX = line.startX
    val startY = line.startY
    val deltaX = line.endX - startX
    val deltaY = line.endY - startY
    if (!startX.isFinite() || !startY.isFinite() || !deltaX.isFinite() || !deltaY.isFinite()) {
        return null
    }
    if (kotlin.math.abs(deltaX) <= 1e-9 && kotlin.math.abs(deltaY) <= 1e-9) {
        return Offset(startX.toFloat(), startY.toFloat()).takeIf { visibleContentRect.containsInclusive(it) }
    }

    var minimumT = when (line.representation) {
        LineRepresentation.SEGMENT, LineRepresentation.RAY -> 0.0
        LineRepresentation.LINE -> Double.NEGATIVE_INFINITY
    }
    var maximumT = when (line.representation) {
        LineRepresentation.SEGMENT -> 1.0
        LineRepresentation.RAY, LineRepresentation.LINE -> Double.POSITIVE_INFINITY
    }

    fun clipAxis(origin: Double, direction: Double, minimum: Float, maximum: Float): Boolean {
        if (kotlin.math.abs(direction) <= 1e-9) {
            return origin >= minimum && origin <= maximum
        }
        val firstT = (minimum - origin) / direction
        val secondT = (maximum - origin) / direction
        minimumT = maxOf(minimumT, minOf(firstT, secondT))
        maximumT = minOf(maximumT, maxOf(firstT, secondT))
        return minimumT <= maximumT
    }

    if (!clipAxis(startX, deltaX, visibleContentRect.left, visibleContentRect.right) ||
        !clipAxis(startY, deltaY, visibleContentRect.top, visibleContentRect.bottom) ||
        !minimumT.isFinite() || !maximumT.isFinite()
    ) {
        return null
    }
    val anchorT = (minimumT + maximumT) * 0.5
    return Offset(
        (startX + deltaX * anchorT).toFloat(),
        (startY + deltaY * anchorT).toFloat(),
    )
}

internal fun visibleCircleLabelAnchor(circle: GeoObject.Circle, visibleContentRect: RectF): Offset? {
    val radius = kotlin.math.abs(circle.radius)
    if (!circle.centerX.isFinite() || !circle.centerY.isFinite() || !radius.isFinite()) {
        return null
    }
    val closestX = circle.centerX.coerceIn(visibleContentRect.left.toDouble(), visibleContentRect.right.toDouble())
    val closestY = circle.centerY.coerceIn(visibleContentRect.top.toDouble(), visibleContentRect.bottom.toDouble())
    if (kotlin.math.hypot(closestX - circle.centerX, closestY - circle.centerY) > radius) {
        return null
    }
    if (circle.centerX in visibleContentRect.left.toDouble()..visibleContentRect.right.toDouble() &&
        circle.centerY in visibleContentRect.top.toDouble()..visibleContentRect.bottom.toDouble()
    ) {
        return Offset(
            (circle.centerX + radius).coerceAtMost(visibleContentRect.right.toDouble()).toFloat(),
            circle.centerY.toFloat(),
        )
    }
    return Offset(closestX.toFloat(), closestY.toFloat())
}

private fun RectF.containsInclusive(point: Offset): Boolean {
    return point.x >= left && point.x <= right && point.y >= top && point.y <= bottom
}

class MathOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val transformMatrix = Matrix()
    private val renderer = MathWidgetRenderer()
    var computedMathContent: Map<Long, MathComputedContent> = emptyMap()
        set(value) {
            field = value.toMap()
            renderer.computedContent = field
            postInvalidate()
        }
    var renderConfig: MathRenderConfig = MathRenderConfig.Default
        set(value) {
            if (field == value) return
            field = value
            renderer.renderConfig = value
            postInvalidate()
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
            if (field == value) return
            field = value.toList()
            postInvalidate()
        }

    var previewWidgets: List<MathWidget> = emptyList()
        set(value) {
            if (field == value) return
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
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, isSelected || isPreview, showAnchors || isSelected || isPreview, showWidgetChrome, false)
                widget.measurementDisplayWidgets().forEach { displayWidget ->
                    collectScreenLabels(displayWidget, visibleRect, isSelected || isPreview, screenPointLabels)
                }
            }
            preview.forEach { widget ->
                drawWidget(canvas, widget, visibleRect, viewportTransform.safeScale, true, false, showWidgetChrome, false)
                widget.measurementDisplayWidgets().forEach { displayWidget ->
                    collectScreenLabels(displayWidget, visibleRect, true, screenPointLabels)
                }
            }
        } finally {
            canvas.restore()
        }

        drawScreenPointCoordinateLabels(canvas, screenPointLabels)
    }

    private fun collectScreenLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        selected: Boolean,
        outLabels: MutableList<ScreenPointCoordinateLabel>,
    ) {
        val allowTransientLabels = selected && !widget.isEmbedWidget()
        if (widget.measurementDisplayMode.shouldShowPointCoordinates(allowTransientLabels)) {
            collectScreenPointCoordinateLabels(widget, visibleDocumentRect, outLabels)
        }
        if (widget.measurementDisplayMode.shouldShowMeasurements(allowTransientLabels)) {
            collectScreenLineLengthLabels(widget, visibleDocumentRect, outLabels)
            collectScreenCircleRadiusLabels(widget, visibleDocumentRect, outLabels)
            collectScreenFunctionEquationLabels(widget, visibleDocumentRect, outLabels)
        }
    }

    private fun collectScreenPointCoordinateLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        val contentViewport = widget.contentViewportOrDefault()

        widget.geoObjects.forEach { geoObject ->
            val point = geoObject as? GeoObject.Point ?: return@forEach
            val contentPoint = MathPoint(point.x, point.y).toOffset()
            if (!contentViewport.containsInclusive(contentPoint)) {
                return@forEach
            }
            val documentPoint = widget.contentToDocument(contentPoint)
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
        val visibleContentRect = widget.visibleLabelContentRect(visibleDocumentRect) ?: return

        widget.geoObjects.forEach { geoObject ->
            val line = geoObject as? GeoObject.LineSegment ?: return@forEach
            val contentAnchor = visibleLineLabelAnchor(line, visibleContentRect) ?: return@forEach
            val documentAnchor = widget.contentToDocument(contentAnchor)
            if (!documentAnchor.x.isFinite() || !documentAnchor.y.isFinite() ||
                !visibleDocumentRect.contains(documentAnchor.x, documentAnchor.y)
            ) {
                return@forEach
            }

            val screenPoint = viewportTransform.documentToScreen(documentAnchor)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }

            val label = line.label?.takeIf { it.isNotBlank() }
                ?: widget.label?.takeIf { it.isNotBlank() }
                ?: "Line"
            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = "($label, ${formatCoordinate(line.labelLength())})"
            )
        }
    }

    private fun collectScreenCircleRadiusLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        val visibleContentRect = widget.visibleLabelContentRect(visibleDocumentRect) ?: return

        widget.geoObjects.forEach { geoObject ->
            val circle = geoObject as? GeoObject.Circle ?: return@forEach
            val contentAnchor = visibleCircleLabelAnchor(circle, visibleContentRect) ?: return@forEach
            val documentAnchor = widget.contentToDocument(contentAnchor)
            if (!documentAnchor.x.isFinite() || !documentAnchor.y.isFinite() ||
                !visibleDocumentRect.contains(documentAnchor.x, documentAnchor.y)
            ) {
                return@forEach
            }

            val screenPoint = viewportTransform.documentToScreen(documentAnchor)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }

            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = "(r=${formatCoordinate(circle.labelRadius())})"
            )
        }
    }

    private fun collectScreenFunctionEquationLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        val labelDocumentRect = if (widget.rendersFunctionOutsideBounds()) {
            visibleDocumentRect
        } else {
            widget.functionLabelSearchDocumentRect(visibleDocumentRect) ?: return
        }
        val visibleContentRect = widget.visibleLabelContentRect(visibleDocumentRect) ?: return
        widget.geoObjects.forEach { geoObject ->
            val graph = geoObject as? GeoObject.FunctionGraph ?: return@forEach
            val documentPoint = widget.functionLabelDocumentPoint(graph, visibleContentRect) ?: return@forEach
            if (!labelDocumentRect.contains(documentPoint.x, documentPoint.y)) {
                return@forEach
            }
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
        return MathNumberFormatter.format(value.toDouble(), renderConfig.decimalPlaces)
    }

    private fun formatCoordinate(value: Double): String {
        return MathNumberFormatter.format(value, renderConfig.decimalPlaces)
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
        if (!widget.rendersFunctionOutsideBounds() && !RectF.intersects(widget.documentBounds(), viewport)) {
            return
        }

        if (renderWidgetBody && (renderEmbedBody || !widget.isEmbedWidget())) {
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

    private fun MathWidget.visibleLabelContentRect(visibleDocumentRect: RectF): RectF? {
        val renderOutsideBounds = rendersFunctionOutsideBounds()
        val labelDocumentRect = if (renderOutsideBounds) {
            visibleDocumentRect
        } else {
            functionLabelSearchDocumentRect(visibleDocumentRect) ?: return null
        }
        val mappedPoints = listOf(
            Offset(labelDocumentRect.left, labelDocumentRect.top),
            Offset(labelDocumentRect.right, labelDocumentRect.top),
            Offset(labelDocumentRect.left, labelDocumentRect.bottom),
            Offset(labelDocumentRect.right, labelDocumentRect.bottom)
        ).mapNotNull { point -> documentToContent(point) }
        if (mappedPoints.isEmpty()) {
            return null
        }
        val mappedRect = RectF().apply {
            left = mappedPoints.minOf { it.x }
            top = mappedPoints.minOf { it.y }
            right = mappedPoints.maxOf { it.x }
            bottom = mappedPoints.maxOf { it.y }
        }
        if (renderOutsideBounds) {
            return mappedRect
        }
        val contentViewport = contentViewportOrDefault()
        val left = maxOf(mappedRect.left, contentViewport.left)
        val top = maxOf(mappedRect.top, contentViewport.top)
        val right = minOf(mappedRect.right, contentViewport.right)
        val bottom = minOf(mappedRect.bottom, contentViewport.bottom)
        if (right <= left || bottom <= top) {
            return null
        }
        return RectF().apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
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
        val ignoreDomain = rendersFunctionOutsideBounds()
        val contentPoint = when (graph.orientation) {
            GraphOrientation.Y_OF_X -> resolveVisibleGraphAxisRange(
                graph = graph,
                visibleStart = visibleContentRect.left,
                visibleEnd = visibleContentRect.right,
                ignoreDomain = ignoreDomain,
            )?.let { axisRange ->
                findVisibleFunctionPoint(
                    start = axisRange.start,
                    end = axisRange.end,
                    dependentMin = visibleContentRect.top,
                    dependentMax = visibleContentRect.bottom,
                ) { axisValue ->
                    evaluateExpression(expression, graph.variableName, axisValue.toDouble())?.toFloat()
                }
            }?.let { (x, y) -> Offset(x, y) }
            GraphOrientation.X_OF_Y -> resolveVisibleGraphAxisRange(
                graph = graph,
                visibleStart = visibleContentRect.top,
                visibleEnd = visibleContentRect.bottom,
                ignoreDomain = ignoreDomain,
            )?.let { axisRange ->
                findVisibleFunctionPoint(
                    start = axisRange.start,
                    end = axisRange.end,
                    dependentMin = visibleContentRect.left,
                    dependentMax = visibleContentRect.right,
                ) { axisValue ->
                    evaluateExpression(expression, graph.variableName, axisValue.toDouble())?.toFloat()
                }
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

}
