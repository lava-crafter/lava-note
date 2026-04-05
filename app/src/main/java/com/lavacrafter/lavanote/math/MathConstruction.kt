package com.lavacrafter.lavanote.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

enum class MathEditorOperation {
    NEW_PAGE,
    POINT,
    LINE,
    CIRCLE,
    FUNCTION,
    INTERSECTION,
    ZERO,
    EXTREMUM_MIN,
    EXTREMUM_MAX,
    MIDPOINT,
    N_DIVISION,
    PARALLEL,
    PERPENDICULAR,
    PERPENDICULAR_BISECTOR,
    EXTEND_LINE,
    TANGENT,
    ANGLE_BISECTOR,
    ROTATE,
    MIRROR_CENTER,
    MIRROR_AXIS
}

data class MathEditorRequest(
    val operation: MathEditorOperation,
    val center: Offset,
    val expression: String = "sin(x)",
    val variableName: String = "x",
    val label: String? = null,
    val frameWidthPx: Float = 640f,
    val frameHeightPx: Float = 420f,
    val guess: Offset? = null,
    val n: Int = 2,
    val angle: Float = 0f,
    val useRadians: Boolean = false,
    val axisStart: Offset? = null,
    val axisEnd: Offset? = null,
    val selectedWidgetIndex: Int? = null,
    val gridVisible: Boolean = true,
    val axisVisible: Boolean = true
)

fun buildMathWidgetsFromRequest(request: MathEditorRequest, widgets: List<MathWidget>): List<MathWidget> {
    val guess = request.guess ?: request.center
    val selectedWidget = request.selectedWidgetIndex?.let { widgets.getOrNull(it) }
    val selectedLine = selectedWidget?.firstLineSegmentOrNull()
    val selectedCircle = selectedWidget?.firstCircleOrNull()
    val selectedGraphWidgets = widgets.mapNotNull { widget ->
        widget.firstFunctionGraphOrNull()?.let { graph -> widget to graph }
    }
    val allObjects = widgets.flatMap { it.geoObjects }

    return when (request.operation) {
        MathEditorOperation.NEW_PAGE -> {
            listOf(
                createMathPageWidget(
                    center = request.center,
                    frameWidthPx = request.frameWidthPx,
                    frameHeightPx = request.frameHeightPx,
                    label = request.label,
                    gridVisible = request.gridVisible,
                    axisVisible = request.axisVisible
                )
            )
        }

        MathEditorOperation.POINT -> {
            listOf(createMathPointWidget(request.center, label = request.label))
        }

        MathEditorOperation.LINE -> {
            listOf(createMathLineWidget(request.center, label = request.label))
        }

        MathEditorOperation.CIRCLE -> {
            listOf(createMathCircleWidget(request.center, label = request.label))
        }

        MathEditorOperation.FUNCTION -> {
            listOf(
                createMathFunctionWidget(
                    center = request.center,
                    input = request.expression,
                    variableName = request.variableName,
                    label = request.label,
                    frameWidthPx = request.frameWidthPx,
                    frameHeightPx = request.frameHeightPx
                ).copy(
                    gridVisible = request.gridVisible,
                    axisVisible = request.axisVisible
                )
            )
        }

        MathEditorOperation.INTERSECTION -> {
            val intersection = nearestIntersection(allObjects, guess, combinedViewport(widgets)) ?: return emptyList()
            listOf(createMathPointWidget(intersection, label = request.label ?: "交点"))
        }

        MathEditorOperation.ZERO -> {
            val zeroCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                nearestZeroPoint(graph, guess, viewport = widget.contentViewportOrDefault())
            }
            val zeroPoint = zeroCandidates.minByOrNull { distance(it, guess) } ?: return emptyList()
            listOf(createMathPointWidget(zeroPoint, label = request.label ?: "零点"))
        }

        MathEditorOperation.EXTREMUM_MIN -> {
            val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                nearestExtremumPoint(graph, guess, viewport = widget.contentViewportOrDefault(), findMax = false)
            }
            val extremumPoint = extremumCandidates.minByOrNull { distance(it, guess) } ?: return emptyList()
            listOf(createMathPointWidget(extremumPoint, label = request.label ?: "极小值"))
        }

        MathEditorOperation.EXTREMUM_MAX -> {
            val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                nearestExtremumPoint(graph, guess, viewport = widget.contentViewportOrDefault(), findMax = true)
            }
            val extremumPoint = extremumCandidates.minByOrNull { distance(it, guess) } ?: return emptyList()
            listOf(createMathPointWidget(extremumPoint, label = request.label ?: "极大值"))
        }

        MathEditorOperation.MIDPOINT -> {
            val pair = selectedLine?.let { Offset(it.startX, it.startY) to Offset(it.endX, it.endY) }
                ?: nearestPointPair(allObjects, guess)
                ?: return emptyList()
            listOf(createMathPointWidget(midpoint(pair.first, pair.second), label = request.label ?: "中点"))
        }

        MathEditorOperation.N_DIVISION -> {
            val pair = selectedLine?.let { Offset(it.startX, it.startY) to Offset(it.endX, it.endY) }
                ?: nearestPointPair(allObjects, guess)
                ?: return emptyList()
            val splitPoints = nDivisionPoints(pair.first, pair.second, request.n.coerceAtLeast(2))
            if (splitPoints.isEmpty()) {
                emptyList()
            } else {
                splitPoints.mapIndexed { index, point ->
                    createMathPointWidget(point, label = request.label?.let { "$it${index + 1}" })
                }
            }
        }

        MathEditorOperation.PARALLEL -> {
            val line = selectedLine ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val parallel = parallelLineThrough(line, through)
            listOf(widgetFromDocumentObject(parallel, request.label ?: "平行线", selectedWidget))
        }

        MathEditorOperation.PERPENDICULAR -> {
            val line = selectedLine ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val perpendicular = perpendicularLineThrough(line, through)
            listOf(widgetFromDocumentObject(perpendicular, request.label ?: "垂线", selectedWidget))
        }

        MathEditorOperation.PERPENDICULAR_BISECTOR -> {
            val line = selectedLine ?: return emptyList()
            val bisector = perpendicularBisector(line)
            listOf(widgetFromDocumentObject(bisector, request.label ?: "中垂线", selectedWidget))
        }

        MathEditorOperation.EXTEND_LINE -> {
            val line = selectedLine ?: return emptyList()
            val extended = extendedLine(line)
            listOf(widgetFromDocumentObject(extended, request.label ?: "延长线", selectedWidget))
        }

        MathEditorOperation.TANGENT -> {
            val circle = selectedCircle ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val tangent = tangentLine(circle, through)
            listOf(widgetFromDocumentObject(tangent, request.label ?: "切线", selectedWidget))
        }

        MathEditorOperation.ANGLE_BISECTOR -> {
            val anchors = collectAnchorPoints(allObjects)
            if (anchors.size < 3) {
                return emptyList()
            }
            val triple = nearestAnchorTriple(anchors, guess)
            val bisector = angleBisector(triple.first, triple.second, triple.third)
            listOf(widgetFromDocumentObject(bisector, request.label ?: "角平分线", selectedWidget))
        }

        MathEditorOperation.ROTATE -> {
            val sourceWidget = selectedWidget ?: return emptyList()
            val localPivot = request.guess?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val degrees = if (request.useRadians) Math.toDegrees(request.angle.toDouble()).toFloat() else request.angle
            val rotatedObjects = sourceWidget.geoObjects.map { rotateObject(it, localPivot, degrees) }
            listOf(widgetFromLocalObjects(rotatedObjects, request.label ?: sourceWidget.label ?: "旋转", sourceWidget))
        }

        MathEditorOperation.MIRROR_CENTER -> {
            val sourceWidget = selectedWidget ?: return emptyList()
            val localCenter = request.guess?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossPoint(it, localCenter) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: "中心对称", sourceWidget))
        }

        MathEditorOperation.MIRROR_AXIS -> {
            val sourceWidget = selectedWidget ?: return emptyList()
            val axisStart = request.axisStart?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().topLeft()
            val axisEnd = request.axisEnd?.let { sourceWidget.documentToContent(it) } ?: Offset(sourceWidget.contentViewportOrDefault().right, sourceWidget.contentViewportOrDefault().top)
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossLine(it, axisStart, axisEnd) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: "轴对称", sourceWidget))
        }
    }
}

private fun widgetFromDocumentObject(
    geoObject: GeoObject,
    label: String,
    sourceWidget: MathWidget? = null
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = listOf(geoObject),
        label = label,
        gridVisible = sourceWidget?.gridVisible ?: true,
        axisVisible = sourceWidget?.axisVisible ?: true,
        backgroundColor = sourceWidget?.backgroundColor ?: android.graphics.Color.WHITE
    )
}

private fun widgetFromLocalObjects(
    geoObjects: List<GeoObject>,
    label: String,
    sourceWidget: MathWidget? = null
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = geoObjects,
        label = label,
        gridVisible = sourceWidget?.gridVisible ?: true,
        axisVisible = sourceWidget?.axisVisible ?: true,
        backgroundColor = sourceWidget?.backgroundColor ?: android.graphics.Color.WHITE
    )
}

private fun combinedViewport(widgets: List<MathWidget>): RectF? {
    var viewport: RectF? = null
    widgets.forEach { widget ->
        val candidate = widget.contentViewport ?: widget.bounds.takeIf { it.width() > 0f && it.height() > 0f }
        if (candidate != null) {
            viewport = if (viewport == null) {
                RectF(candidate)
            } else {
                viewport!!.apply { union(candidate) }
            }
        }
    }
    return viewport
}

private fun MathWidget.firstLineSegmentOrNull(): GeoObject.LineSegment? {
    return geoObjects.firstOrNull { it is GeoObject.LineSegment } as? GeoObject.LineSegment
}

private fun MathWidget.firstCircleOrNull(): GeoObject.Circle? {
    return geoObjects.firstOrNull { it is GeoObject.Circle } as? GeoObject.Circle
}

private fun MathWidget.firstFunctionGraphOrNull(): GeoObject.FunctionGraph? {
    return geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
}

private fun nearestPointPair(objects: List<GeoObject>, guess: Offset): Pair<Offset, Offset>? {
    val points = collectAnchorPoints(objects)
    if (points.size < 2) {
        return null
    }
    var bestPair: Pair<Offset, Offset>? = null
    var bestScore = Float.POSITIVE_INFINITY
    for (firstIndex in 0 until points.lastIndex) {
        for (secondIndex in firstIndex + 1 until points.size) {
            val first = points[firstIndex]
            val second = points[secondIndex]
            val score = distance(midpoint(first, second), guess)
            if (score < bestScore) {
                bestScore = score
                bestPair = first to second
            }
        }
    }
    return bestPair
}

private fun collectAnchorPoints(objects: List<GeoObject>): List<Offset> {
    val points = mutableListOf<Offset>()
    objects.forEach { objectItem ->
        when (objectItem) {
            is GeoObject.Point -> points += Offset(objectItem.x, objectItem.y)
            is GeoObject.LineSegment -> {
                points += Offset(objectItem.startX, objectItem.startY)
                points += Offset(objectItem.endX, objectItem.endY)
            }
            is GeoObject.Circle -> {
                points += Offset(objectItem.centerX, objectItem.centerY)
                points += Offset(objectItem.centerX + objectItem.radius, objectItem.centerY)
            }
            is GeoObject.FunctionGraph -> Unit
        }
    }
    return points
}

private fun nearestAnchorTriple(points: List<Offset>, guess: Offset): Triple<Offset, Offset, Offset> {
    var bestTriple = Triple(points[0], points[1], points[2])
    var bestScore = Float.POSITIVE_INFINITY
    for (firstIndex in 0 until points.size - 2) {
        for (secondIndex in firstIndex + 1 until points.size - 1) {
            for (thirdIndex in secondIndex + 1 until points.size) {
                val first = points[firstIndex]
                val second = points[secondIndex]
                val third = points[thirdIndex]
                val score = distance(first, guess) + distance(second, guess) + distance(third, guess)
                if (score < bestScore) {
                    bestScore = score
                    bestTriple = Triple(first, second, third)
                }
            }
        }
    }
    return bestTriple
}

private fun RectF.topLeft(): Offset = Offset(left, top)
