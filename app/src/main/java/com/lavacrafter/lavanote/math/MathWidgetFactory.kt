package com.lavacrafter.lavanote.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import java.util.concurrent.atomic.AtomicLong

private val mathWidgetIdGenerator = AtomicLong(1L)

fun nextMathWidgetId(): Long {
    return mathWidgetIdGenerator.getAndIncrement()
}

fun createMathPageWidget(
    center: Offset,
    frameWidthPx: Float = 640f,
    frameHeightPx: Float = 420f,
    label: String? = null,
    gridVisible: Boolean = true,
    axisVisible: Boolean = true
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
        label = label
    )
}

fun createMathPointWidget(
    center: Offset,
    label: String? = null,
    radius: Float = 12f
): MathWidget {
    val widget = createMathPageWidget(center = center, frameWidthPx = 240f, frameHeightPx = 180f, label = label)
    val point = GeoObject.Point(x = 0f, y = 0f, radius = radius, label = label)
    return widget.appendObject(point).fitViewportToContent()
}

fun createMathLineWidget(
    center: Offset,
    label: String? = null,
    halfLength: Float = 120f
): MathWidget {
    val widget = createMathPageWidget(center = center, frameWidthPx = 420f, frameHeightPx = 180f, label = label)
    val line = GeoObject.LineSegment(
        startX = -halfLength,
        startY = 0f,
        endX = halfLength,
        endY = 0f,
        strokeWidth = 4f,
        representation = LineRepresentation.SEGMENT,
        label = label
    )
    return widget.appendObject(line).fitViewportToContent()
}

fun createMathCircleWidget(
    center: Offset,
    label: String? = null,
    radius: Float = 90f
): MathWidget {
    val widget = createMathPageWidget(center = center, frameWidthPx = 320f, frameHeightPx = 320f, label = label)
    val circle = GeoObject.Circle(
        centerX = 0f,
        centerY = 0f,
        radius = radius,
        strokeWidth = 4f,
        label = label
    )
    return widget.appendObject(circle).fitViewportToContent()
}

fun createMathFunctionWidget(
    center: Offset,
    input: String,
    variableName: String = "x",
    label: String? = null,
    frameWidthPx: Float = 640f,
    frameHeightPx: Float = 420f
): MathWidget {
    val parsed = parseGraphInput(input, variableName)
    val widget = createMathPageWidget(center = center, frameWidthPx = frameWidthPx, frameHeightPx = frameHeightPx, label = label)
    val graph = GeoObject.FunctionGraph(
        expression = parsed.expression,
        variableName = parsed.variableName,
        orientation = parsed.orientation,
        domainStart = when (parsed.orientation) {
            GraphOrientation.Y_OF_X -> -frameWidthPx * 0.5f
            GraphOrientation.X_OF_Y -> -frameHeightPx * 0.5f
        },
        domainEnd = when (parsed.orientation) {
            GraphOrientation.Y_OF_X -> frameWidthPx * 0.5f
            GraphOrientation.X_OF_Y -> frameHeightPx * 0.5f
        },
        label = label
    )
    return widget.appendObject(graph, expandViewport = false)
}

fun createFunctionPageWidget(
    center: Offset,
    expression: String,
    variableName: String = "x",
    label: String? = null
): MathWidget {
    return createMathFunctionWidget(center = center, input = expression, variableName = variableName, label = label)
}

fun addObjectToWidget(widget: MathWidget, geoObject: GeoObject, autoExpandViewport: Boolean = true): MathWidget {
    return widget.appendObject(geoObject, expandViewport = autoExpandViewport)
}

fun createWidgetFromPoints(
    center: Offset,
    points: List<Offset>,
    label: String? = null
): MathWidget {
    val frameWidth = 480f
    val frameHeight = 320f
    val widget = createMathPageWidget(center = center, frameWidthPx = frameWidth, frameHeightPx = frameHeight, label = label)
    val geoObjects = points.map { point ->
        GeoObject.Point(point.x, point.y)
    }
    return widget.copy(geoObjects = geoObjects, contentViewport = calculateMathWidgetBounds(geoObjects)?.expanded(48f) ?: widget.contentViewport)
}

fun createMathWidgetFromGeoObjects(
    geoObjects: List<GeoObject>,
    label: String? = null,
    gridVisible: Boolean = true,
    axisVisible: Boolean = true,
    backgroundColor: Int = android.graphics.Color.WHITE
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
        label = label
    )
}
