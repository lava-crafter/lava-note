package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.compute.coordinateText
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
import com.lavacrafter.notes.math.input.draw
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

/** A line's label value: its length, or for a tangent to a function (P7-C2) its slope "k=…". */
internal fun GeoObject.LineSegment.lineLabelValue(decimalPlaces: Int): String {
    val slope = if (isFunctionTangent) functionTangentSlope() else null
    return if (slope != null) "k=${fieldLabelText(FUNCTION_TANGENT_SLOPE_KEY, slope, decimalPlaces)}"
        else fieldLabelText("length", labelLength(), decimalPlaces)
}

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

/** The content-space part of [visibleDocumentRect] where this widget's labels may be anchored. */
internal fun MathWidget.visibleLabelContentRect(visibleDocumentRect: RectF): RectF? {
    // P8-4: an embed's labels belong inside the embed, even when its curves may be drawn beyond it.
    val renderOutsideBounds = rendersFunctionOutsideBounds() && !isEmbedWidget()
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

private fun RectF.containsInclusive(point: Offset): Boolean {
    return point.x >= left && point.x <= right && point.y >= top && point.y <= bottom
}

class MathOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val transformMatrix = Matrix()
    private val renderer = MathWidgetRenderer().apply {
        text = MathRenderText.of(context)
        conditionScreenTextPx = 12f * context.resources.displayMetrics.density
        holeScreenRadiusPx = 5f * context.resources.displayMetrics.density
    }
    // Set on every recomposition: like the other properties, redraw only for a change (review).
    var preparedFunctions: MathPreparedFunctions? = null
        set(value) { if (field === value) return; field = value; renderer.preparedFunctions = value; postInvalidate() }
    var functionsStale: Boolean = false
        set(value) { if (field == value) return; field = value; renderer.functionsStale = value; postInvalidate() }
    var functionStatusText: String? = null
        set(value) { if (field == value) return; field = value; renderer.functionStatusText = value; postInvalidate() }
    var computedMathContent: Map<Long, MathComputedContent> = emptyMap()
        set(value) {
            if (field == value) return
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
        val text: String,
        /** P7-D3: an equation, drawn typeset when the formula model can show it. */
        val equation: Boolean = false,
        /** P8-4: the screen area the label stays in (an embed's frame); null: the whole view. */
        val area: RectF? = null,
    )

    private val formulaMetrics by lazy { com.lavacrafter.notes.math.input.PaintMathMetrics() }
    private val formulaPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Laid-out equation labels by text (null: shown as text); drawing runs every frame. */
    private val formulaLabels = HashMap<String, com.lavacrafter.notes.math.input.MathFormulaLayout?>()
    /** The equation labels of the last frame and whether each was typeset (device tests read it). */
    @Volatile internal var drawnEquationLabels: List<Pair<String, Boolean>> = emptyList()
        private set
    /** Every label of the last frame with its drawn box in view coordinates (device tests read it). */
    @Volatile internal var drawnLabelBoxes: List<Pair<String, RectF>> = emptyList()
        private set
    private val frameLabelBoxes = ArrayList<Pair<String, RectF>>()

    private fun formulaLabel(text: String, size: Float): com.lavacrafter.notes.math.input.MathFormulaLayout? {
        if (formulaLabels.size > 64) formulaLabels.clear()
        return formulaLabels.getOrPut(text) {
            com.lavacrafter.notes.math.input.MathFormulaParser.parse(text)?.let {
                com.lavacrafter.notes.math.input.MathFormulaLayout.of(it, size, formulaMetrics, context.getString(com.lavacrafter.notes.R.string.math_cases_otherwise))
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

    /** P6-3: a removable hole under a hovering pen: its document position and exact coordinates. */
    var hoveredHole: Pair<Offset, String>? = null
        set(value) { if (field != value) { field = value; postInvalidate() } }

    /** The removable hole nearest to [screenPoint] within [radiusPx], from the current function analyses. */
    fun holeNear(screenPoint: Offset, radiusPx: Float): Pair<Offset, String>? {
        val functions = preparedFunctions ?: return null
        var best: Pair<Offset, String>? = null
        var bestDistance = radiusPx
        mathWidgets.forEach { widget ->
            if (widget.id in hiddenWidgetIds) return@forEach
            widget.geoObjects.forEach { geoObject ->
                val graph = geoObject as? GeoObject.FunctionGraph ?: return@forEach
                val analysis = functions.analysisFor(widget, graph) ?: return@forEach
                val low = listOfNotNull(graph.domainStart, graph.domainEnd).minOrNull()
                val high = listOfNotNull(graph.domainStart, graph.domainEnd).maxOrNull()
                analysis.holes.forEach { hole ->
                    if ((low != null && hole.axisApproximate < low) || (high != null && hole.axisApproximate > high)) return@forEach
                    val (x, y) = hole.contentPoint(graph.orientation)
                    val document = widget.contentToDocument(Offset(x, y))
                    val screen = viewportTransform.documentToScreen(document)
                    val distance = kotlin.math.hypot(screen.x - screenPoint.x, screen.y - screenPoint.y)
                    if (distance <= bestDistance) {
                        bestDistance = distance
                        best = document to hole.coordinateText(graph.orientation == GraphOrientation.X_OF_Y)
                    }
                }
            }
        }
        return best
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
                if (widget.id in hiddenWidgetIds || !widget.isDefined) {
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

        hoveredHole?.let { (document, text) ->
            screenPointLabels += ScreenPointCoordinateLabel(screenPoint = viewportTransform.documentToScreen(document), text = text)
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
        val first = outLabels.size
        if (widget.measurementDisplayMode.shouldShowPointCoordinates(allowTransientLabels)) {
            collectScreenPointCoordinateLabels(widget, visibleDocumentRect, outLabels)
        }
        if (widget.measurementDisplayMode.shouldShowMeasurements(allowTransientLabels)) {
            collectScreenLineLengthLabels(widget, visibleDocumentRect, outLabels)
            collectScreenCircleRadiusLabels(widget, visibleDocumentRect, outLabels)
            collectScreenFunctionEquationLabels(widget, visibleDocumentRect, outLabels)
        }
        // P8-4: an embed's labels stay inside its frame on screen (they were kept only inside the view and
        // spilled over the note around the embed).
        if (widget.isEmbedWidget() && outLabels.size > first) {
            val area = embedScreenArea(widget)
            for (i in first until outLabels.size) outLabels[i] = outLabels[i].copy(area = area)
        }
    }

    /** The embed's frame on screen (the bounding box of its rotated frame). */
    private fun embedScreenArea(widget: MathWidget): RectF {
        val b = widget.bounds
        val corners = floatArrayOf(b.left, b.top, b.right, b.top, b.left, b.bottom, b.right, b.bottom)
        if (widget.rotationDegrees != 0f) Matrix().apply { setRotate(widget.rotationDegrees, b.centerX(), b.centerY()) }.mapPoints(corners)
        val screen = (0 until 4).map { viewportTransform.documentToScreen(Offset(corners[it * 2], corners[it * 2 + 1])) }
        return RectF(screen.minOf { it.x }, screen.minOf { it.y }, screen.maxOf { it.x }, screen.maxOf { it.y })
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
                text = "(${point.fieldLabelText("x", point.x, renderConfig.decimalPlaces)}, ${point.fieldLabelText("y", point.y, renderConfig.decimalPlaces)})"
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
                text = "($label, ${line.lineLabelValue(renderConfig.decimalPlaces)})"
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
                text = "(r=${circle.fieldLabelText("radius", circle.labelRadius(), renderConfig.decimalPlaces)})"
            )
        }
    }

    private fun collectScreenFunctionEquationLabels(
        widget: MathWidget,
        visibleDocumentRect: RectF,
        outLabels: MutableList<ScreenPointCoordinateLabel>
    ) {
        val labelDocumentRect = if (widget.rendersFunctionOutsideBounds() && !widget.isEmbedWidget()) {
            visibleDocumentRect
        } else {
            widget.functionLabelSearchDocumentRect(visibleDocumentRect) ?: return
        }
        val visibleContentRect = widget.visibleLabelContentRect(visibleDocumentRect) ?: return
        widget.geoObjects.forEach { geoObject ->
            if (!geoObject.isPlotted()) return@forEach
            val documentPoint = widget.functionLabelDocumentPoint(geoObject, visibleContentRect) ?: return@forEach
            if (!labelDocumentRect.contains(documentPoint.x, documentPoint.y)) {
                return@forEach
            }
            val screenPoint = viewportTransform.documentToScreen(documentPoint)
            if (!screenPoint.x.isFinite() || !screenPoint.y.isFinite()) {
                return@forEach
            }
            outLabels += ScreenPointCoordinateLabel(
                screenPoint = screenPoint,
                text = (geoObject as? GeoObject.FunctionGraph)?.let { widget.equationLabel(it) } ?: (geoObject as GeoObject.Curve).rawInput,
                equation = true,
            )
        }
    }

    private fun drawScreenPointCoordinateLabels(canvas: Canvas, labels: List<ScreenPointCoordinateLabel>) {
        if (labels.none { it.equation }) drawnEquationLabels = emptyList()
        frameLabelBoxes.clear()
        if (labels.isEmpty()) {
            drawnLabelBoxes = emptyList()
            return
        }

        val density = resources.displayMetrics.density
        val textSize = 12f * density
        val offsetX = 10f * density
        val offsetY = 10f * density
        val minMargin = 6f * density
        pointCoordinateTextPaint.textSize = textSize
        val drawnEquations = ArrayList<Pair<String, Boolean>>()

        val view = RectF(0f, 0f, width.toFloat(), height.toFloat())
        labels.forEach { label ->
            // The area the label stays in: the view, or an embed's frame (within the view).
            val area = label.area?.let { a -> RectF(a).takeIf { it.intersect(view) } ?: return@forEach } ?: view
            val margin = if (label.area == null) minMargin else minOf(minMargin, 2f * density)
            val saved = canvas.save()
            canvas.clipRect(area)
            try {
                if (label.equation && drawFormulaLabel(canvas, label, area, density, offsetX, offsetY, margin)) {
                    drawnEquations += label.text to true
                    return@forEach
                }
                if (label.equation) drawnEquations += label.text to false
                // Too low for a line of text: not drawn.
                if (area.height() < textSize + pointCoordinateTextPaint.descent() + 2 * margin) return@forEach
                // A long equation (a complicated function) is cut to the area's width; wider than the area it
                // made the clamp range empty, which threw while drawing.
                val text = fitLabel(label.text, pointCoordinateTextPaint, area.width() - 2 * margin)
                val textWidth = pointCoordinateTextPaint.measureText(text)
                val x = (label.screenPoint.x + offsetX).clampWithin(area.left + margin, area.right - textWidth - margin)
                val y = (label.screenPoint.y - offsetY).clampWithin(area.top + textSize + margin, area.bottom - pointCoordinateTextPaint.descent() - margin)
                canvas.drawText(text, x, y, pointCoordinateTextPaint)
                frameLabelBoxes += label.text to RectF(x, y - textSize, x + textWidth, y + pointCoordinateTextPaint.descent())
            } finally {
                canvas.restoreToCount(saved)
            }
        }
        drawnEquationLabels = drawnEquations
        drawnLabelBoxes = frameLabelBoxes.toList()
    }

    /**
     * P7-D3: an equation label typeset with the math field's layout, scaled down (to 60%) to fit the
     * view; false when it cannot be shown that way and is drawn as text instead.
     */
    private fun drawFormulaLabel(canvas: Canvas, label: ScreenPointCoordinateLabel, area: RectF, density: Float, offsetX: Float, offsetY: Float, minMargin: Float): Boolean {
        val layout = formulaLabel(label.text, 15f * density) ?: return false
        // A translucent box, as the renderer gives point labels, keeps the formula clear of grid numbers.
        val pad = 3f * density
        val room = area.width() - 2 * (minMargin + pad)
        val roomHeight = area.height() - 2 * (minMargin + pad)
        val scale = minOf(1f, room / layout.width, roomHeight / layout.height)
        if (scale < .6f) return false
        val w = layout.width * scale
        val x = (label.screenPoint.x + offsetX).clampWithin(area.left + minMargin + pad, area.right - w - minMargin - pad)
        val baseline = (label.screenPoint.y - offsetY - layout.descent * scale)
            .clampWithin(area.top + layout.ascent * scale + minMargin + pad, area.bottom - layout.descent * scale - minMargin - pad)
        formulaPaint.style = Paint.Style.FILL
        formulaPaint.color = Color.argb(220, 255, 255, 255)
        canvas.drawRoundRect(x - pad, baseline - layout.ascent * scale - pad, x + w + pad, baseline + layout.descent * scale + pad, 4f * density, 4f * density, formulaPaint)
        frameLabelBoxes += label.text to RectF(x - pad, baseline - layout.ascent * scale - pad, x + w + pad, baseline + layout.descent * scale + pad)
        val saved = canvas.save()
        canvas.translate(x, baseline)
        canvas.scale(scale, scale)
        val ink = pointCoordinateTextPaint.color
        layout.draw(canvas, 0f, 0f, formulaMetrics, ink, Color.argb(Color.alpha(ink), 110, 110, 110), formulaPaint)
        canvas.restoreToCount(saved)
        return true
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

    private fun MathWidget.functionLabelDocumentPoint(
        graph: GeoObject,
        visibleContentRect: RectF
    ): Offset? {
        if (visibleContentRect.width() <= 0f || visibleContentRect.height() <= 0f) {
            return null
        }
        val point = preparedFunctions?.labelPoint(this, graph, visibleContentRect) ?: return null
        return contentToDocument(point)
    }

}
