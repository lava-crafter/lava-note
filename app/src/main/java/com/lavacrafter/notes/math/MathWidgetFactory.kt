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


import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import java.util.concurrent.atomic.AtomicLong

private val mathWidgetIdGenerator = AtomicLong(1L)
private const val FUNCTION_PLANE_SIZE_PX = 2048f

fun nextMathWidgetId(): Long {
    return mathWidgetIdGenerator.getAndIncrement()
}

fun ensureNextMathWidgetIdAtLeast(nextId: Long) {
    if (nextId <= 1L) {
        return
    }
    while (true) {
        val current = mathWidgetIdGenerator.get()
        if (current >= nextId) {
            return
        }
        if (mathWidgetIdGenerator.compareAndSet(current, nextId)) {
            return
        }
    }
}

fun createMathPageWidget(
    center: Offset,
    frameWidthPx: Float = 640f,
    frameHeightPx: Float = 420f,
    pageIndex: Int = 0,
    label: String? = null,
    gridVisible: Boolean = true,
    axisVisible: Boolean = true,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val bounds = RectF(
        center.x - frameWidthPx * 0.5f,
        center.y - frameHeightPx * 0.5f,
        center.x + frameWidthPx * 0.5f,
        center.y + frameHeightPx * 0.5f
    )
    val viewport = RectF(
        -frameWidthPx * 0.5f,
        -frameHeightPx * 0.5f,
        frameWidthPx * 0.5f,
        frameHeightPx * 0.5f
    )
    return MathWidget(
        id = nextMathWidgetId(),
        geoObjects = emptyList(),
        bounds = bounds,
        contentViewport = viewport,
        gridVisible = gridVisible,
        axisVisible = axisVisible,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency,
        pageIndex = pageIndex
    )
}

fun createMathPointWidget(
    center: Offset,
    label: String? = null,
    radius: Float = 12f,
    pageIndex: Int = 0,
    constraintLineWidgetId: Long? = null,
    constraintLineIndex: Int? = null,
    constraintLineStart: Offset? = null,
    constraintLineEnd: Offset? = null,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val widget = createMathPageWidget(
        center = center,
        frameWidthPx = 240f,
        frameHeightPx = 180f,
        pageIndex = pageIndex,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency
    )
    val point = GeoObject.Point(
        x = 0.0,
        y = 0.0,
        radius = radius,
        label = label,
        constraintLineWidgetId = constraintLineWidgetId,
        constraintLineIndex = constraintLineIndex,
        constraintLineStartX = constraintLineStart?.x?.toDouble(),
        constraintLineStartY = constraintLineStart?.y?.toDouble(),
        constraintLineEndX = constraintLineEnd?.x?.toDouble(),
        constraintLineEndY = constraintLineEnd?.y?.toDouble()
    )
    return widget.appendObject(point).fitViewportToContent()
}

fun createMathPointWidgetAt(
    point: MathPoint,
    label: String? = null,
    radius: Float = 12f,
    pageIndex: Int = 0,
    constraintLineWidgetId: Long? = null,
    constraintLineIndex: Int? = null,
    constraintLineStart: MathPoint? = null,
    constraintLineEnd: MathPoint? = null,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null,
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = listOf(
            GeoObject.Point(
                x = point.x,
                y = point.y,
                radius = radius,
                label = label,
                constraintLineWidgetId = constraintLineWidgetId,
                constraintLineIndex = constraintLineIndex,
                constraintLineStartX = constraintLineStart?.x,
                constraintLineStartY = constraintLineStart?.y,
                constraintLineEndX = constraintLineEnd?.x,
                constraintLineEndY = constraintLineEnd?.y,
            )
        ),
        label = label,
        pageIndex = pageIndex,
        interactionMode = interactionMode,
        dependency = dependency
    )
}

fun createMathLineWidget(
    center: Offset,
    label: String? = null,
    halfLength: Float = 120f,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val widget = createMathPageWidget(
        center = center,
        frameWidthPx = 420f,
        frameHeightPx = 180f,
        pageIndex = pageIndex,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency
    )
    val line = GeoObject.LineSegment(
        startX = -halfLength.toDouble(),
        startY = 0.0,
        endX = halfLength.toDouble(),
        endY = 0.0,
        strokeWidth = 4f,
        representation = LineRepresentation.SEGMENT,
        label = label
    )
    return widget.appendObject(line).fitViewportToContent()
}

fun createMathLineWidgetBetween(
    start: MathPoint,
    end: MathPoint,
    label: String? = null,
    strokeWidth: Float = 4f,
    representation: LineRepresentation = LineRepresentation.SEGMENT,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null,
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = listOf(
            GeoObject.LineSegment(
                startX = start.x,
                startY = start.y,
                endX = end.x,
                endY = end.y,
                strokeWidth = strokeWidth,
                representation = representation,
                label = label,
            )
        ),
        label = label,
        pageIndex = pageIndex,
        interactionMode = interactionMode,
        dependency = dependency
    )
}

fun createMathCircleWidget(
    center: Offset,
    label: String? = null,
    radius: Float = 90f,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val widget = createMathPageWidget(
        center = center,
        frameWidthPx = 320f,
        frameHeightPx = 320f,
        pageIndex = pageIndex,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency
    )
    val circle = GeoObject.Circle(
        centerX = 0.0,
        centerY = 0.0,
        radius = radius.toDouble(),
        strokeWidth = 4f,
        label = label
    )
    return widget.appendObject(circle).fitViewportToContent()
}

fun createMathCircleWidgetAt(
    center: MathPoint,
    radius: Double,
    label: String? = null,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.DIRECT,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = listOf(
            GeoObject.Circle(
                centerX = center.x,
                centerY = center.y,
                radius = radius,
                strokeWidth = 4f,
                label = label
            )
        ),
        label = label,
        pageIndex = pageIndex,
        interactionMode = interactionMode,
        dependency = dependency
    )
}

fun createMathFunctionWidget(
    center: Offset = Offset.Zero,
    input: String,
    variableName: String = "x",
    label: String? = null,
    frameWidthPx: Float = FUNCTION_PLANE_SIZE_PX,
    frameHeightPx: Float = FUNCTION_PLANE_SIZE_PX,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.FUNCTION,
    dependency: MathWidgetDependencySpec? = null,
    // The math plugin's interpretation of [input]; the host has no expression parser of its own.
    preparedInput: ParsedGraphInput,
): MathWidget {
    val parsed = preparedInput
    val widget = createMathPageWidget(
        center = center,
        frameWidthPx = frameWidthPx,
        frameHeightPx = frameHeightPx,
        pageIndex = pageIndex,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency
    )
    val graph = GeoObject.FunctionGraph(
        expression = parsed.expression,
        variableName = parsed.variableName,
        orientation = parsed.orientation,
        rawInput = input,
        label = label
    )
    return widget.appendObject(graph, expandViewport = false)
}

/** P7-B4: a curve the math plugin recognized ([kind]) from [input]; drawn on the page like a function. */
fun createMathCurveWidget(
    input: String,
    kind: MathCurveKind,
    parameterStart: MathScalarInput = DefaultCurveStart,
    parameterEnd: MathScalarInput = DefaultCurveEnd,
    label: String? = null,
    pageIndex: Int = 0,
    dependency: MathWidgetDependencySpec? = null,
): MathWidget {
    val widget = createMathPageWidget(
        center = Offset.Zero,
        frameWidthPx = FUNCTION_PLANE_SIZE_PX,
        frameHeightPx = FUNCTION_PLANE_SIZE_PX,
        pageIndex = pageIndex,
        label = label,
        interactionMode = MathWidgetInteractionMode.FUNCTION,
        dependency = dependency
    )
    return widget.appendObject(GeoObject.Curve(input, kind, parameterStart, parameterEnd, label = label), expandViewport = false)
}

fun addObjectToWidget(widget: MathWidget, geoObject: GeoObject, autoExpandViewport: Boolean = true): MathWidget {
    return widget.appendObject(geoObject, expandViewport = autoExpandViewport)
}

fun createWidgetFromPoints(
    center: Offset,
    points: List<Offset>,
    label: String? = null,
    pageIndex: Int = 0,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.LOCKED,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val frameWidth = 480f
    val frameHeight = 320f
    val widget = createMathPageWidget(
        center = center,
        frameWidthPx = frameWidth,
        frameHeightPx = frameHeight,
        pageIndex = pageIndex,
        label = label,
        interactionMode = interactionMode,
        dependency = dependency
    )
    val geoObjects = points.map { point ->
        GeoObject.Point(point.x.toDouble(), point.y.toDouble())
    }
    return widget.copy(geoObjects = geoObjects, contentViewport = calculateMathWidgetBounds(geoObjects)?.expanded(48f) ?: widget.contentViewport)
}

fun createMathWidgetFromGeoObjects(
    geoObjects: List<GeoObject>,
    label: String? = null,
    pageIndex: Int = 0,
    gridVisible: Boolean = true,
    axisVisible: Boolean = true,
    backgroundColor: Int = android.graphics.Color.WHITE,
    measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
    interactionMode: MathWidgetInteractionMode = MathWidgetInteractionMode.LOCKED,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    val bounds = calculateMathWidgetBounds(geoObjects)?.expanded(48f) ?: RectF(-120f, -120f, 120f, 120f)
    return MathWidget(
        id = nextMathWidgetId(),
        geoObjects = geoObjects,
        bounds = RectF(bounds),
        contentViewport = RectF(bounds),
        gridVisible = gridVisible,
        axisVisible = axisVisible,
        backgroundColor = backgroundColor,
        label = label,
        measurementDisplayMode = measurementDisplayMode,
        interactionMode = interactionMode,
        dependency = dependency,
        pageIndex = pageIndex
    )
}
