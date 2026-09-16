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


import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private val mathDependencyGroupIdGenerator = AtomicLong(1L)
private val INTERSECTION_POINT_COLOR = Color.rgb(245, 124, 0)

fun nextMathDependencyGroupId(): Long {
    return mathDependencyGroupIdGenerator.getAndIncrement()
}

fun ensureNextMathDependencyGroupIdAtLeast(nextId: Long) {
    if (nextId <= 1L) {
        return
    }
    while (true) {
        val current = mathDependencyGroupIdGenerator.get()
        if (current >= nextId) {
            return
        }
        if (mathDependencyGroupIdGenerator.compareAndSet(current, nextId)) {
            return
        }
    }
}

@Serializable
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

@Serializable
enum class MathSearchSelectionMode {
    START_BOUNDARY,
    END_BOUNDARY,
    GUESS
}

data class MathEditorRequest(
    val operation: MathEditorOperation,
    val center: Offset,
    val dependencyGroupId: Long? = null,
    val pointMode: MathPointDefinitionMode = MathPointDefinitionMode.COORDINATE,
    val lineMode: MathLineDefinitionMode = MathLineDefinitionMode.SEGMENT,
    val circleMode: MathCircleDefinitionMode = MathCircleDefinitionMode.RADIUS,
    val point: Offset? = null,
    val pointConstraintWidgetId: Long? = null,
    val pointConstraintLineIndex: Int? = null,
    val lineStart: Offset? = null,
    val lineEnd: Offset? = null,
    val lineAngleDegrees: Double? = null,
    val lineLength: Double? = null,
    val circleCenter: Offset? = null,
    val circleRadius: Double? = null,
    val circleRadiusPoint: Offset? = null,
    val circlePoint1: Offset? = null,
    val circlePoint2: Offset? = null,
    val circlePoint3: Offset? = null,
    val expression: String = "sin(x)",
    val variableName: String = "x",
    val label: String? = null,
    val frameWidthPx: Double = 640.0,
    val frameHeightPx: Double = 420.0,
    val guess: Offset? = null,
    val searchStartValue: Double? = null,
    val searchEndValue: Double? = null,
    val searchSelectionMode: MathSearchSelectionMode = MathSearchSelectionMode.START_BOUNDARY,
    val searchRadius: Double = 250.0,
    val n: Int = 2,
    val angle: Double = 0.0,
    val useRadians: Boolean = false,
    val axisStart: Offset? = null,
    val axisEnd: Offset? = null,
    val selectedWidgetIndex: Int? = null,
    val selectedWidgetIds: List<Long> = emptyList(),
    val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.OFF,
    val gridVisible: Boolean = true,
    val axisVisible: Boolean = true,
    val colorArgb: Int = Color.BLACK,
    val preciseCenter: MathPoint = MathPoint.from(center),
    val precisePoint: MathPoint? = point?.let(MathPoint::from),
    val preciseLineStart: MathPoint? = lineStart?.let(MathPoint::from),
    val preciseLineEnd: MathPoint? = lineEnd?.let(MathPoint::from),
    val preciseCircleCenter: MathPoint? = circleCenter?.let(MathPoint::from),
    val preciseCircleRadiusPoint: MathPoint? = circleRadiusPoint?.let(MathPoint::from),
    val preciseCirclePoint1: MathPoint? = circlePoint1?.let(MathPoint::from),
    val preciseCirclePoint2: MathPoint? = circlePoint2?.let(MathPoint::from),
    val preciseCirclePoint3: MathPoint? = circlePoint3?.let(MathPoint::from),
    val preciseGuess: MathPoint? = guess?.let(MathPoint::from),
    val preciseAxisStart: MathPoint? = axisStart?.let(MathPoint::from),
    val preciseAxisEnd: MathPoint? = axisEnd?.let(MathPoint::from),
)

fun MathEditorRequest.toDependencySpec(
    groupId: Long,
    sourceWidgetIds: List<Long>
): MathWidgetDependencySpec {
    return MathWidgetDependencySpec(
        groupId = groupId,
        operation = operation,
        centerX = preciseCenter.x,
        centerY = preciseCenter.y,
        pointMode = pointMode,
        lineMode = lineMode,
        circleMode = circleMode,
        pointX = precisePoint?.x,
        pointY = precisePoint?.y,
        pointConstraintWidgetId = pointConstraintWidgetId,
        pointConstraintLineIndex = pointConstraintLineIndex,
        lineStartX = preciseLineStart?.x,
        lineStartY = preciseLineStart?.y,
        lineEndX = preciseLineEnd?.x,
        lineEndY = preciseLineEnd?.y,
        lineAngleDegrees = lineAngleDegrees,
        lineLength = lineLength,
        circleCenterX = preciseCircleCenter?.x,
        circleCenterY = preciseCircleCenter?.y,
        circleRadius = circleRadius,
        circleRadiusPointX = preciseCircleRadiusPoint?.x,
        circleRadiusPointY = preciseCircleRadiusPoint?.y,
        circlePoint1X = preciseCirclePoint1?.x,
        circlePoint1Y = preciseCirclePoint1?.y,
        circlePoint2X = preciseCirclePoint2?.x,
        circlePoint2Y = preciseCirclePoint2?.y,
        circlePoint3X = preciseCirclePoint3?.x,
        circlePoint3Y = preciseCirclePoint3?.y,
        expression = expression,
        variableName = variableName,
        label = label,
        frameWidthPx = frameWidthPx,
        frameHeightPx = frameHeightPx,
        guessX = preciseGuess?.x,
        guessY = preciseGuess?.y,
        searchStartValue = searchStartValue,
        searchEndValue = searchEndValue,
        searchRadius = searchRadius,
        n = n,
        angle = angle,
        useRadians = useRadians,
        axisStartX = preciseAxisStart?.x,
        axisStartY = preciseAxisStart?.y,
        axisEndX = preciseAxisEnd?.x,
        axisEndY = preciseAxisEnd?.y,
        selectedWidgetId = selectedWidgetIndex?.let { selectedId -> sourceWidgetIds.getOrNull(selectedId) } ?: selectedWidgetIds.firstOrNull(),
        selectedWidgetIds = selectedWidgetIds,
        sourceWidgetIds = if (selectedWidgetIds.isNotEmpty()) selectedWidgetIds else sourceWidgetIds,
        colorArgb = colorArgb,
    )
}

fun MathWidgetDependencySpec.toRequest(selectedWidgetIndex: Int?): MathEditorRequest {
    return MathEditorRequest(
        operation = operation,
        center = Offset(centerX.toFloat(), centerY.toFloat()),
        dependencyGroupId = groupId,
        pointMode = pointMode,
        lineMode = lineMode,
        circleMode = circleMode,
        point = pointX?.let { x -> pointY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        pointConstraintWidgetId = pointConstraintWidgetId,
        pointConstraintLineIndex = pointConstraintLineIndex,
        lineStart = lineStartX?.let { x -> lineStartY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        lineEnd = lineEndX?.let { x -> lineEndY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        lineAngleDegrees = lineAngleDegrees,
        lineLength = lineLength,
        circleCenter = circleCenterX?.let { x -> circleCenterY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        circleRadius = circleRadius,
        circleRadiusPoint = circleRadiusPointX?.let { x -> circleRadiusPointY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        circlePoint1 = circlePoint1X?.let { x -> circlePoint1Y?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        circlePoint2 = circlePoint2X?.let { x -> circlePoint2Y?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        circlePoint3 = circlePoint3X?.let { x -> circlePoint3Y?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        expression = expression,
        variableName = variableName,
        label = label,
        frameWidthPx = frameWidthPx,
        frameHeightPx = frameHeightPx,
        guess = guessX?.let { x -> guessY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        searchStartValue = searchStartValue,
        searchEndValue = searchEndValue,
        searchRadius = searchRadius,
        n = n,
        angle = angle,
        useRadians = useRadians,
        axisStart = axisStartX?.let { x -> axisStartY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        axisEnd = axisEndX?.let { x -> axisEndY?.let { y -> Offset(x.toFloat(), y.toFloat()) } },
        selectedWidgetIndex = selectedWidgetIndex,
        selectedWidgetIds = selectedWidgetIds,
        measurementDisplayMode = measurementDisplayMode,
        gridVisible = true,
        axisVisible = true,
        colorArgb = colorArgb,
        preciseCenter = MathPoint(centerX, centerY),
        precisePoint = pointX?.let { x -> pointY?.let { y -> MathPoint(x, y) } },
        preciseLineStart = lineStartX?.let { x -> lineStartY?.let { y -> MathPoint(x, y) } },
        preciseLineEnd = lineEndX?.let { x -> lineEndY?.let { y -> MathPoint(x, y) } },
        preciseCircleCenter = circleCenterX?.let { x -> circleCenterY?.let { y -> MathPoint(x, y) } },
        preciseCircleRadiusPoint = circleRadiusPointX?.let { x -> circleRadiusPointY?.let { y -> MathPoint(x, y) } },
        preciseCirclePoint1 = circlePoint1X?.let { x -> circlePoint1Y?.let { y -> MathPoint(x, y) } },
        preciseCirclePoint2 = circlePoint2X?.let { x -> circlePoint2Y?.let { y -> MathPoint(x, y) } },
        preciseCirclePoint3 = circlePoint3X?.let { x -> circlePoint3Y?.let { y -> MathPoint(x, y) } },
        preciseGuess = guessX?.let { x -> guessY?.let { y -> MathPoint(x, y) } },
        preciseAxisStart = axisStartX?.let { x -> axisStartY?.let { y -> MathPoint(x, y) } },
        preciseAxisEnd = axisEndX?.let { x -> axisEndY?.let { y -> MathPoint(x, y) } },
    )
}

fun buildMathWidgetsFromRequest(
    request: MathEditorRequest,
    widgets: List<MathWidget>,
    pageIndex: Int = widgets.firstOrNull()?.pageIndex ?: 0
): List<MathWidget> {
    val guess = request.guess ?: request.center
    val selectedWidget = request.selectedWidgetIndex?.let { widgets.getOrNull(it) }
    val selectedWidgets = when {
        request.selectedWidgetIds.isNotEmpty() -> request.selectedWidgetIds.mapNotNull { selectedId ->
            widgets.firstOrNull { it.id == selectedId }
        }
        selectedWidget != null -> listOf(selectedWidget)
        else -> emptyList()
    }
    val selectedLine = selectedWidgets.mapNotNull { it.firstLineSegmentOrNull() }.firstOrNull()
    val selectedCircle = selectedWidgets.mapNotNull { it.firstCircleOrNull() }.firstOrNull()
    val selectedGraphWidgets = (selectedWidgets.ifEmpty { widgets }).mapNotNull { widget ->
        widget.firstFunctionGraphOrNull()?.let { graph -> widget to graph }
    }
    val selectedSearchWidgets = selectedWidgets.filter { it.hasIntersectionSourceObject() }
    val selectedSearchObject = selectedSearchWidgets.firstOrNull()?.firstSearchTargetObjectOrNull()
    val searchOrientation = selectedGraphWidgets.mapNotNull { it.second.orientation }.firstOrNull() ?: GraphOrientation.Y_OF_X
    val allObjects = widgets.flatMap { it.geoObjects }
    val sourceObjects = if (selectedWidgets.isNotEmpty()) {
        selectedWidgets.flatMap { it.geoObjects }
    } else {
        allObjects
    }
    val sourceWidgetIds = when (request.operation) {
        MathEditorOperation.NEW_PAGE,
        MathEditorOperation.FUNCTION -> emptyList()
        MathEditorOperation.CIRCLE -> request.selectedWidgetIds
        MathEditorOperation.LINE -> request.selectedWidgetIds
        MathEditorOperation.POINT -> when (request.pointMode) {
            MathPointDefinitionMode.COORDINATE,
            MathPointDefinitionMode.INTEGER -> request.pointConstraintWidgetId?.let { listOf(it) } ?: emptyList()
            MathPointDefinitionMode.INTERSECTION -> widgets.filter { widget -> widget.hasIntersectionSourceObject() }.map { it.id }
            MathPointDefinitionMode.EXTREMUM_MIN,
            MathPointDefinitionMode.EXTREMUM_MAX -> selectedGraphWidgets.map { it.first.id }.ifEmpty { widgets.map { it.id } }
        }
        MathEditorOperation.INTERSECTION,
        MathEditorOperation.ANGLE_BISECTOR -> widgets.map { it.id }
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX -> selectedSearchWidgets.map { it.id }
        MathEditorOperation.MIDPOINT -> selectedWidget?.let { listOf(it.id) } ?: widgets.map { it.id }
        MathEditorOperation.N_DIVISION -> emptyList()
        MathEditorOperation.PARALLEL,
        MathEditorOperation.PERPENDICULAR,
        MathEditorOperation.PERPENDICULAR_BISECTOR,
        MathEditorOperation.EXTEND_LINE,
        MathEditorOperation.TANGENT,
        MathEditorOperation.ROTATE,
        MathEditorOperation.MIRROR_CENTER,
        MathEditorOperation.MIRROR_AXIS -> selectedWidgets.map { it.id }.ifEmpty { selectedWidget?.let { listOf(it.id) } ?: widgets.map { it.id } }
    }
    val dependencySpec = when (request.operation) {
        MathEditorOperation.NEW_PAGE -> null
        else -> request.toDependencySpec(groupId = request.dependencyGroupId ?: nextMathDependencyGroupId(), sourceWidgetIds = sourceWidgetIds)
    }

    val createdWidgets = when (request.operation) {
        MathEditorOperation.NEW_PAGE -> {
            listOf(
                createMathPageWidget(
                    center = request.center,
                    frameWidthPx = request.frameWidthPx.toFloat(),
                    frameHeightPx = request.frameHeightPx.toFloat(),
                    pageIndex = pageIndex,
                    label = request.label,
                    gridVisible = request.gridVisible,
                    axisVisible = request.axisVisible
                )
            )
        }

        MathEditorOperation.POINT -> {
            if (request.pointMode == MathPointDefinitionMode.INTERSECTION && request.point == null) {
                val guessPoint = request.guess ?: return emptyList()
                return listOf(
                    createMathPointWidgetAt(
                        point = guessPoint,
                        pageIndex = pageIndex,
                        interactionMode = MathWidgetInteractionMode.LOCKED,
                        dependency = null
                    ).withPointColor(INTERSECTION_POINT_COLOR)
                )
            }
            val rawPoint = request.point ?: request.guess ?: request.center
            val preciseRawPoint = request.precisePoint ?: request.preciseGuess ?: request.preciseCenter
            val constraintLine = request.pointConstraintWidgetId?.let { widgetId ->
                val constraintWidget = widgets.firstOrNull { it.id == widgetId }
                val lineIndex = request.pointConstraintLineIndex ?: 0
                constraintWidget?.geoObjects?.getOrNull(lineIndex) as? GeoObject.LineSegment
            }
            val point = when (request.pointMode) {
                MathPointDefinitionMode.COORDINATE -> rawPoint
                MathPointDefinitionMode.INTEGER -> Offset(rawPoint.x.roundToInt().toFloat(), rawPoint.y.roundToInt().toFloat())
                MathPointDefinitionMode.INTERSECTION -> {
                    val intersectionObjects = allObjects.filter { it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph }
                    nearestIntersection(intersectionObjects, rawPoint, viewport = combinedViewport(widgets)) ?: return emptyList()
                }
                MathPointDefinitionMode.EXTREMUM_MIN -> {
                    val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                        nearestExtremumPoint(graph, rawPoint, searchRadiusPx = request.searchRadius.toFloat(), viewport = widget.contentViewportOrDefault(), findMax = false)
                    }
                    extremumCandidates.minByOrNull { distance(it, rawPoint) } ?: return emptyList()
                }
                MathPointDefinitionMode.EXTREMUM_MAX -> {
                    val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                        nearestExtremumPoint(graph, rawPoint, searchRadiusPx = request.searchRadius.toFloat(), viewport = widget.contentViewportOrDefault(), findMax = true)
                    }
                    extremumCandidates.minByOrNull { distance(it, rawPoint) } ?: return emptyList()
                }
            }
            val precisePoint = when (request.pointMode) {
                MathPointDefinitionMode.COORDINATE -> preciseRawPoint
                MathPointDefinitionMode.INTEGER -> MathPoint(
                    rawPoint.x.roundToInt().toDouble(),
                    rawPoint.y.roundToInt().toDouble(),
                )
                MathPointDefinitionMode.INTERSECTION,
                MathPointDefinitionMode.EXTREMUM_MIN,
                MathPointDefinitionMode.EXTREMUM_MAX -> MathPoint.from(point)
            }
            val constrainedPoint = constraintLine?.let { line ->
                projectPointToLine(point, MathLine(Offset(line.startX, line.startY), Offset(line.endX, line.endY)))
            } ?: point
            val mode = when (request.pointMode) {
                MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER -> MathWidgetInteractionMode.DIRECT
                MathPointDefinitionMode.INTERSECTION, MathPointDefinitionMode.EXTREMUM_MIN, MathPointDefinitionMode.EXTREMUM_MAX -> MathWidgetInteractionMode.LOCKED
            }
            listOf(
                createMathPointWidgetAt(
                    point = constrainedPoint,
                    label = request.label ?: if (request.pointMode == MathPointDefinitionMode.INTERSECTION) "交点" else null,
                    pageIndex = pageIndex,
                    interactionMode = mode,
                    dependency = dependencySpec,
                    constraintLineWidgetId = request.pointConstraintWidgetId,
                    constraintLineIndex = request.pointConstraintLineIndex,
                    constraintLineStart = constraintLine?.let { Offset(it.startX, it.startY) },
                    constraintLineEnd = constraintLine?.let { Offset(it.endX, it.endY) },
                    precisePoint = if (constraintLine == null) precisePoint else MathPoint.from(constrainedPoint),
                )
            )
        }

        MathEditorOperation.LINE -> {
            val selectedPoints = selectedWidgets.mapNotNull { it.firstPointDocumentOrNull() }
            val requiredSelectedPointCount = if (request.lineMode == MathLineDefinitionMode.ANGLE) 1 else request.selectedWidgetIds.size
            if (request.selectedWidgetIds.isNotEmpty() && selectedPoints.size < requiredSelectedPointCount) {
                return emptyList()
            }
            val start = selectedPoints.getOrNull(0) ?: request.lineStart ?: return emptyList()
            val end = if (request.lineMode == MathLineDefinitionMode.ANGLE) {
                request.lineEnd?.let { candidate ->
                    resolveAngleLengthLineEnd(
                        start = start,
                        candidate = candidate,
                        lockedAngleDegrees = request.lineAngleDegrees,
                        lockedLength = request.lineLength
                    )
                }
            } else {
                selectedPoints.getOrNull(1) ?: request.lineEnd
            } ?: return emptyList()
            val lineWidget = createMathLineWidgetBetween(
                start = start,
                end = end,
                label = request.label,
                representation = request.lineMode.toLineRepresentation(),
                pageIndex = pageIndex,
                interactionMode = MathWidgetInteractionMode.DIRECT,
                dependency = dependencySpec,
                preciseStart = request.preciseLineStart ?: MathPoint.from(start),
                preciseEnd = request.preciseLineEnd ?: MathPoint.from(end),
            )
            if (request.lineMode == MathLineDefinitionMode.ANGLE) {
                listOf(
                    createMathPointWidgetAt(
                        point = end,
                        pageIndex = pageIndex,
                        interactionMode = MathWidgetInteractionMode.DIRECT,
                        dependency = dependencySpec
                    ),
                    lineWidget
                )
            } else {
                listOf(
                    lineWidget
                )
            }
        }

        MathEditorOperation.CIRCLE -> {
            val circle = when (request.circleMode) {
                MathCircleDefinitionMode.RADIUS -> {
                    val selectedCenter = request.selectedWidgetIds.firstOrNull()?.let { selectedId ->
                        widgets.firstOrNull { it.id == selectedId }?.firstPointDocumentOrNull()
                    }
                    if (request.selectedWidgetIds.isNotEmpty() && selectedCenter == null) {
                        return emptyList()
                    }
                    val circleCenter = selectedCenter ?: request.circleCenter ?: return emptyList()
                    val preciseCircleCenter = if (selectedCenter == null) {
                        request.preciseCircleCenter ?: MathPoint.from(circleCenter)
                    } else {
                        MathPoint.from(circleCenter)
                    }
                    val radius = request.circleRadius
                        ?: request.circleRadiusPoint?.let { radiusPoint -> distance(circleCenter, radiusPoint).toDouble() }
                        ?: return emptyList()
                    GeoObject.Circle(
                        centerX = circleCenter.x,
                        centerY = circleCenter.y,
                        radius = radius.toFloat(),
                        preciseRadius = radius,
                        strokeWidth = 4f,
                        label = request.label,
                        preciseCenterX = preciseCircleCenter.x,
                        preciseCenterY = preciseCircleCenter.y,
                    )
                }
                MathCircleDefinitionMode.THREE_POINT -> {
                    val first = request.circlePoint1 ?: return emptyList()
                    val second = request.circlePoint2 ?: return emptyList()
                    val third = request.circlePoint3 ?: return emptyList()
                    val circle = circleThroughThreePoints(first, second, third) ?: return emptyList()
                    GeoObject.Circle(
                        centerX = circle.center.x,
                        centerY = circle.center.y,
                        radius = circle.radius,
                        strokeWidth = 4f,
                        label = request.label,
                        preciseCenterX = circle.preciseCenter.x,
                        preciseCenterY = circle.preciseCenter.y,
                        preciseRadius = circle.preciseRadius,
                    )
                }
            }
            listOf(
                createMathWidgetFromGeoObjects(
                    geoObjects = listOf(circle),
                    label = request.label,
                    pageIndex = pageIndex,
                    interactionMode = MathWidgetInteractionMode.DIRECT,
                    dependency = dependencySpec
                )
            )
        }

        MathEditorOperation.FUNCTION -> {
            val parsed = parseGraphInput(request.expression, request.variableName)
            val normalizedExpression = normalizeMathExpression(parsed.expression, parsed.variableName)
            if (buildExpression(normalizedExpression, parsed.variableName) == null) {
                return emptyList()
            }
            listOf(
                createMathFunctionWidget(
                    center = Offset.Zero,
                    input = request.expression,
                    variableName = request.variableName,
                    label = request.label,
                    pageIndex = pageIndex,
                    interactionMode = MathWidgetInteractionMode.FUNCTION,
                    dependency = dependencySpec
                ).copy(
                    gridVisible = request.gridVisible,
                    axisVisible = request.axisVisible,
                    measurementDisplayMode = request.measurementDisplayMode,
                    showMeasurements = false,
                    backgroundColor = android.graphics.Color.TRANSPARENT
                )
            )
        }

        MathEditorOperation.INTERSECTION -> {
            val intersection = nearestIntersection(
                sourceObjects,
                guess,
                searchRadiusPx = request.searchRadius.toFloat(),
                viewport = combinedViewport(widgets),
                searchStartValue = request.searchStartValue?.toFloat(),
                searchEndValue = request.searchEndValue?.toFloat(),
                searchOrientation = searchOrientation
            ) ?: return emptyList()
            listOf(
                createMathPointWidgetAt(
                    intersection,
                    label = request.label ?: "交点",
                    interactionMode = MathWidgetInteractionMode.LOCKED,
                    dependency = dependencySpec
                )
            )
        }

        MathEditorOperation.ZERO -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val zeroPoint = nearestZeroPointOnObject(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue?.toFloat(),
                searchEndValue = request.searchEndValue?.toFloat(),
                viewport = searchWidget.contentViewportOrDefault()
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(zeroPoint, label = request.label ?: "零点", interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec))
        }

        MathEditorOperation.EXTREMUM_MIN -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val extremumPoint = nearestExtremumPointOnObject(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue?.toFloat(),
                searchEndValue = request.searchEndValue?.toFloat(),
                viewport = searchWidget.contentViewportOrDefault(),
                findMax = false
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(extremumPoint, label = request.label ?: "极小值", interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec))
        }

        MathEditorOperation.EXTREMUM_MAX -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val extremumPoint = nearestExtremumPointOnObject(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue?.toFloat(),
                searchEndValue = request.searchEndValue?.toFloat(),
                viewport = searchWidget.contentViewportOrDefault(),
                findMax = true
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(extremumPoint, label = request.label ?: "极大值", interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec))
        }

        MathEditorOperation.MIDPOINT -> {
            val pair = selectedLine?.let { Offset(it.startX, it.startY) to Offset(it.endX, it.endY) }
                ?: nearestPointPair(sourceObjects, guess)
                ?: return emptyList()
            listOf(createMathPointWidgetAt(midpoint(pair.first, pair.second), label = request.label ?: "中点", interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec))
        }

        MathEditorOperation.N_DIVISION -> {
            emptyList()
        }

        MathEditorOperation.PARALLEL -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val parallel = parallelLineThrough(line, through)
            listOf(widgetFromDocumentObject(parallel, request.label ?: "平行线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.PERPENDICULAR -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val perpendicular = perpendicularLineThrough(line, through)
            listOf(widgetFromDocumentObject(perpendicular, request.label ?: "垂线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.PERPENDICULAR_BISECTOR -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val bisector = perpendicularBisector(line)
            listOf(widgetFromDocumentObject(bisector, request.label ?: "中垂线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.EXTEND_LINE -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val extended = extendedLine(line)
            listOf(widgetFromDocumentObject(extended, request.label ?: "延长线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.TANGENT -> {
            val circle = selectedCircle ?: return emptyList()
            val through = request.guess?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess
            val tangent = tangentLine(circle, through)
            listOf(widgetFromDocumentObject(tangent, request.label ?: "切线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.ANGLE_BISECTOR -> {
            val anchors = collectAnchorPoints(sourceObjects)
            if (anchors.size < 3) {
                return emptyList()
            }
            val triple = nearestAnchorTriple(anchors, guess)
            val bisector = angleBisector(triple.first, triple.second, triple.third)
            listOf(widgetFromDocumentObject(bisector, request.label ?: "角平分线", selectedWidget, dependencySpec))
        }

        MathEditorOperation.ROTATE -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val localPivot = request.guess?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val degrees = if (request.useRadians) Math.toDegrees(request.angle).toFloat() else request.angle.toFloat()
            val rotatedObjects = sourceWidget.geoObjects.map { rotateObject(it, localPivot, degrees) }
            listOf(widgetFromLocalObjects(rotatedObjects, request.label ?: sourceWidget.label ?: "旋转", sourceWidget, dependencySpec))
        }

        MathEditorOperation.MIRROR_CENTER -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val localCenter = request.guess?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossPoint(it, localCenter) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: "中心对称", sourceWidget, dependencySpec))
        }

        MathEditorOperation.MIRROR_AXIS -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val axisStart = request.axisStart?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().topLeft()
            val axisEnd = request.axisEnd?.let { sourceWidget.documentToContent(it) } ?: Offset(sourceWidget.contentViewportOrDefault().right, sourceWidget.contentViewportOrDefault().top)
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossLine(it, axisStart, axisEnd) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: "轴对称", sourceWidget, dependencySpec))
        }
    }

    return createdWidgets.map { widget ->
        widget.copy(
            geoObjects = widget.geoObjects.map { it.withPrimaryColor(request.colorArgb) },
            measurementDisplayMode = request.measurementDisplayMode,
        )
    }
}

internal fun GeoObject.primaryColor(): Int = when (this) {
    is GeoObject.Point -> color
    is GeoObject.LineSegment -> color
    is GeoObject.Circle -> color
    is GeoObject.FunctionGraph -> color
}

internal fun GeoObject.withPrimaryColor(colorArgb: Int): GeoObject = when (this) {
    is GeoObject.Point -> copy(color = colorArgb)
    is GeoObject.LineSegment -> copy(color = colorArgb)
    is GeoObject.Circle -> copy(color = colorArgb)
    is GeoObject.FunctionGraph -> copy(color = colorArgb)
}

private fun widgetFromDocumentObject(
    geoObject: GeoObject,
    label: String,
    sourceWidget: MathWidget? = null,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = listOf(geoObject),
        label = label,
        pageIndex = sourceWidget?.pageIndex ?: 0,
        gridVisible = sourceWidget?.gridVisible ?: true,
        axisVisible = sourceWidget?.axisVisible ?: true,
        backgroundColor = sourceWidget?.backgroundColor ?: android.graphics.Color.WHITE,
        measurementDisplayMode = sourceWidget?.measurementDisplayMode ?: MathMeasurementDisplayMode.HOVER_TAP_ONLY,
        interactionMode = MathWidgetInteractionMode.LOCKED,
        dependency = dependency
    )
}

private fun widgetFromLocalObjects(
    geoObjects: List<GeoObject>,
    label: String,
    sourceWidget: MathWidget? = null,
    dependency: MathWidgetDependencySpec? = null
): MathWidget {
    return createMathWidgetFromGeoObjects(
        geoObjects = geoObjects,
        label = label,
        pageIndex = sourceWidget?.pageIndex ?: 0,
        gridVisible = sourceWidget?.gridVisible ?: true,
        axisVisible = sourceWidget?.axisVisible ?: true,
        backgroundColor = sourceWidget?.backgroundColor ?: android.graphics.Color.WHITE,
        measurementDisplayMode = sourceWidget?.measurementDisplayMode ?: MathMeasurementDisplayMode.HOVER_TAP_ONLY,
        interactionMode = MathWidgetInteractionMode.LOCKED,
        dependency = dependency
    )
}

fun buildMathWidgetsFromDependency(
    dependency: MathWidgetDependencySpec,
    widgets: List<MathWidget>,
    pageIndex: Int = widgets.firstOrNull()?.pageIndex ?: 0
): List<MathWidget> {
    val selectedWidgetIndex = dependency.selectedWidgetId?.let { selectedId ->
        widgets.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
    }
    val request = dependency.toRequest(selectedWidgetIndex)
    return buildMathWidgetsFromRequest(request, widgets, pageIndex = pageIndex).map { widget ->
        if (widget.interactionMode == MathWidgetInteractionMode.FUNCTION) {
            widget
        } else {
            widget.copy(
                interactionMode = MathWidgetInteractionMode.LOCKED,
                dependency = dependency
            )
        }
    }
}

fun MathWidget.toMathEditorRequest(
    selectedWidgetIndex: Int?,
    widgets: List<MathWidget>
): MathEditorRequest {
    dependency?.let { dependency ->
        return dependency.toRequest(selectedWidgetIndex).copy(
            colorArgb = geoObjects.firstOrNull()?.primaryColor() ?: dependency.colorArgb,
        )
    }

    val operation = inferredMathEditorOperation()
    val origin = bounds.safeCenter()
    val baseRequest = defaultMathEditorRequest(
        operation,
        origin,
        selectedWidgetIndex,
        widgets,
        geoObjects.firstOrNull()?.primaryColor() ?: android.graphics.Color.BLACK,
    )

    return when (operation) {
        MathEditorOperation.POINT -> {
            val point = geoObjects.firstOrNull { it is GeoObject.Point } as? GeoObject.Point
            val documentPoint = point?.let { contentToDocument(Offset(it.x, it.y)) } ?: origin
            baseRequest.copy(
                pointMode = MathPointDefinitionMode.COORDINATE,
                point = documentPoint,
                pointConstraintWidgetId = point?.constraintLineWidgetId,
                pointConstraintLineIndex = point?.constraintLineIndex,
                label = point?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        MathEditorOperation.LINE -> {
            val line = geoObjects.firstOrNull { it is GeoObject.LineSegment } as? GeoObject.LineSegment
            baseRequest.copy(
                lineMode = line?.representation?.toLineDefinitionMode() ?: MathLineDefinitionMode.SEGMENT,
                lineStart = line?.let { contentToDocument(Offset(it.startX, it.startY)) },
                lineEnd = line?.let { contentToDocument(Offset(it.endX, it.endY)) },
                label = line?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        MathEditorOperation.CIRCLE -> {
            val circle = geoObjects.firstOrNull { it is GeoObject.Circle } as? GeoObject.Circle
            val centerPoint = circle?.let { contentToDocument(Offset(it.centerX, it.centerY)) } ?: origin
            val radiusPoint = circle?.let { contentToDocument(Offset(it.centerX + it.radius, it.centerY)) }
            baseRequest.copy(
                circleMode = MathCircleDefinitionMode.RADIUS,
                circleCenter = centerPoint,
                circleRadiusPoint = radiusPoint,
                circleRadius = if (circle != null && radiusPoint != null) circle.preciseRadius else baseRequest.circleRadius,
                label = circle?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        MathEditorOperation.FUNCTION -> {
            val graph = geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
            baseRequest.copy(
                expression = graph?.expression ?: baseRequest.expression,
                variableName = graph?.variableName ?: baseRequest.variableName,
                label = graph?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        else -> baseRequest.copy(
            label = label,
            measurementDisplayMode = measurementDisplayMode,
            gridVisible = gridVisible,
            axisVisible = axisVisible
        )
    }
}

private fun MathWidget.inferredMathEditorOperation(): MathEditorOperation {
    return when (geoObjects.firstOrNull()) {
        is GeoObject.Point -> MathEditorOperation.POINT
        is GeoObject.LineSegment -> MathEditorOperation.LINE
        is GeoObject.Circle -> MathEditorOperation.CIRCLE
        is GeoObject.FunctionGraph -> MathEditorOperation.FUNCTION
        null -> MathEditorOperation.NEW_PAGE
    }
}

private fun LineRepresentation.toLineDefinitionMode(): MathLineDefinitionMode {
    return when (this) {
        LineRepresentation.SEGMENT -> MathLineDefinitionMode.SEGMENT
        LineRepresentation.RAY -> MathLineDefinitionMode.RAY
        LineRepresentation.LINE -> MathLineDefinitionMode.LINE
    }
}

private fun combinedViewport(widgets: List<MathWidget>): RectF? {
    var viewport: RectF? = null
    widgets.forEach { widget ->
        val candidate = widget.contentViewport ?: widget.bounds.takeIf { it.width() > 0f && it.height() > 0f }
        if (candidate != null) {
            val currentViewport = viewport
            viewport = if (currentViewport == null) {
                RectF(candidate)
            } else {
                currentViewport.apply { union(candidate) }
            }
        }
    }
    return viewport
}

private fun MathLineDefinitionMode.toLineRepresentation(): LineRepresentation {
    return when (this) {
        MathLineDefinitionMode.SEGMENT -> LineRepresentation.SEGMENT
        MathLineDefinitionMode.RAY -> LineRepresentation.RAY
        MathLineDefinitionMode.LINE -> LineRepresentation.LINE
        MathLineDefinitionMode.ANGLE -> LineRepresentation.SEGMENT
    }
}

fun resolveAngleLengthLineEnd(
    start: Offset,
    candidate: Offset,
    lockedAngleDegrees: Double?,
    lockedLength: Double?
): Offset {
    val dx = candidate.x - start.x
    val dy = candidate.y - start.y
    val candidateLength = hypot(dx, dy)
    val length = lockedLength?.takeIf { it > 0.0 } ?: candidateLength.toDouble().takeIf { it > 1e-4 } ?: 120.0
    if (lockedAngleDegrees == null) {
        return if (lockedLength != null && candidateLength > 1e-4f) {
            val directionX = dx / candidateLength
            val directionY = dy / candidateLength
            Offset(start.x + (directionX * length).toFloat(), start.y + (directionY * length).toFloat())
        } else {
            candidate
        }
    }

    val candidateAngle = if (candidateLength > 1e-4f) {
        Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    } else {
        -90f
    }
    val northDelta = shortestAngleDelta(-90f, candidateAngle)
    val southDelta = shortestAngleDelta(90f, candidateAngle)
    val baseAngle = if (abs(northDelta) <= abs(southDelta)) -90f else 90f
    val signedAngle = lockedAngleDegrees.coerceIn(0.0, 90.0) * if (shortestAngleDelta(baseAngle, candidateAngle) < 0f) -1.0 else 1.0
    val finalAngleRadians = Math.toRadians(baseAngle.toDouble() + signedAngle)
    return Offset(
        x = start.x + (cos(finalAngleRadians) * length).toFloat(),
        y = start.y + (sin(finalAngleRadians) * length).toFloat()
    )
}

fun northSouthAngleDegrees(start: Offset, end: Offset): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = hypot(dx, dy)
    if (length <= 1e-4f) {
        return 0f
    }
    val vectorAngle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    return minOf(abs(shortestAngleDelta(-90f, vectorAngle)), abs(shortestAngleDelta(90f, vectorAngle)))
}

fun shortestAngleDelta(fromDegrees: Float, toDegrees: Float): Float {
    var delta = (toDegrees - fromDegrees) % 360f
    if (delta > 180f) {
        delta -= 360f
    }
    if (delta < -180f) {
        delta += 360f
    }
    return delta
}

fun MathWidget.firstLineSegmentOrNull(): GeoObject.LineSegment? {
    return geoObjects.firstOrNull { it is GeoObject.LineSegment } as? GeoObject.LineSegment
}

private fun MathWidget.firstPointDocumentOrNull(): Offset? {
    val point = geoObjects.firstOrNull { it is GeoObject.Point } as? GeoObject.Point ?: return null
    return contentToDocument(Offset(point.x, point.y))
}

private fun MathWidget.firstCircleOrNull(): GeoObject.Circle? {
    return geoObjects.firstOrNull { it is GeoObject.Circle } as? GeoObject.Circle
}

private fun MathWidget.withPointColor(color: Int): MathWidget {
    val pointIndex = geoObjects.indexOfFirst { it is GeoObject.Point }
    if (pointIndex < 0) {
        return this
    }
    val updatedObjects = geoObjects.toMutableList()
    val point = updatedObjects[pointIndex] as? GeoObject.Point ?: return this
    updatedObjects[pointIndex] = point.copy(color = color)
    return copy(geoObjects = updatedObjects)
}

private fun MathWidget.hasIntersectionSourceObject(): Boolean {
    return geoObjects.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    }
}

private fun MathWidget.firstSearchTargetObjectOrNull(): GeoObject? {
    return geoObjects.firstOrNull {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    }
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

private fun lineFromPoints(first: Offset, second: Offset): GeoObject.LineSegment {
    return GeoObject.LineSegment(
        startX = first.x,
        startY = first.y,
        endX = second.x,
        endY = second.y,
        representation = LineRepresentation.LINE
    )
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
                val score = distance(tripleCentroid(first, second, third), guess)
                if (score < bestScore) {
                    bestScore = score
                    bestTriple = Triple(first, second, third)
                }
            }
        }
    }
    return bestTriple
}

private fun tripleCentroid(first: Offset, second: Offset, third: Offset): Offset {
    return Offset(
        (first.x + second.x + third.x) / 3f,
        (first.y + second.y + third.y) / 3f
    )
}

private fun RectF.topLeft(): Offset = Offset(left, top)
