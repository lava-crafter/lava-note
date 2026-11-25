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
    MIRROR_AXIS,
    // P7-C2; stored by ordinal: new operations only at the end.
    DERIVATIVE,
}

@Serializable
enum class MathSearchSelectionMode {
    START_BOUNDARY,
    END_BOUNDARY,
    GUESS
}

data class MathEditorRequest(
    val operation: MathEditorOperation,
    val center: MathPoint,
    val dependencyGroupId: Long? = null,
    val pointMode: MathPointDefinitionMode = MathPointDefinitionMode.COORDINATE,
    val lineMode: MathLineDefinitionMode = MathLineDefinitionMode.SEGMENT,
    val circleMode: MathCircleDefinitionMode = MathCircleDefinitionMode.RADIUS,
    val point: MathPoint? = null,
    val pointConstraintWidgetId: Long? = null,
    val pointConstraintLineIndex: Int? = null,
    val lineStart: MathPoint? = null,
    val lineEnd: MathPoint? = null,
    val lineAngleDegrees: Double? = null,
    val lineLength: Double? = null,
    val circleCenter: MathPoint? = null,
    val circleRadius: Double? = null,
    val circleRadiusPoint: MathPoint? = null,
    val circlePoint1: MathPoint? = null,
    val circlePoint2: MathPoint? = null,
    val circlePoint3: MathPoint? = null,
    val expression: String = "sin(x)",
    val variableName: String = "x",
    val label: String? = null,
    val frameWidthPx: Double = 640.0,
    val frameHeightPx: Double = 420.0,
    val guess: MathPoint? = null,
    val searchStartValue: Double? = null,
    val searchEndValue: Double? = null,
    val searchSelectionMode: MathSearchSelectionMode = MathSearchSelectionMode.START_BOUNDARY,
    val searchRadius: Double = 250.0,
    val n: Int = 2,
    val angle: Double = 0.0,
    val useRadians: Boolean = false,
    val axisStart: MathPoint? = null,
    val axisEnd: MathPoint? = null,
    val selectedWidgetIndex: Int? = null,
    val selectedWidgetIds: List<Long> = emptyList(),
    val measurementDisplayMode: MathMeasurementDisplayMode = MathMeasurementDisplayMode.OFF,
    val gridVisible: Boolean = true,
    val axisVisible: Boolean = true,
    val colorArgb: Int = Color.BLACK,
    val scalarInputs: Map<String, MathScalarInput> = emptyMap(),
    val numericInputsReady: Boolean = true,
    val preparedGraph: PreparedGraphInput? = null,
    /** P7-B4: set when the plugin read [expression] as a curve; the range is in [scalarInputs]. */
    val preparedCurve: PreparedCurveInput? = null,
)

fun MathEditorRequest.toDependencySpec(
    groupId: Long,
    sourceWidgetIds: List<Long>
): MathWidgetDependencySpec {
    return MathWidgetDependencySpec(
        groupId = groupId,
        operation = operation,
        centerX = center.x,
        centerY = center.y,
        pointMode = pointMode,
        lineMode = lineMode,
        circleMode = circleMode,
        pointX = point?.x,
        pointY = point?.y,
        pointConstraintWidgetId = pointConstraintWidgetId,
        pointConstraintLineIndex = pointConstraintLineIndex,
        lineStartX = lineStart?.x,
        lineStartY = lineStart?.y,
        lineEndX = lineEnd?.x,
        lineEndY = lineEnd?.y,
        lineAngleDegrees = lineAngleDegrees,
        lineLength = lineLength,
        circleCenterX = circleCenter?.x,
        circleCenterY = circleCenter?.y,
        circleRadius = circleRadius,
        circleRadiusPointX = circleRadiusPoint?.x,
        circleRadiusPointY = circleRadiusPoint?.y,
        circlePoint1X = circlePoint1?.x,
        circlePoint1Y = circlePoint1?.y,
        circlePoint2X = circlePoint2?.x,
        circlePoint2Y = circlePoint2?.y,
        circlePoint3X = circlePoint3?.x,
        circlePoint3Y = circlePoint3?.y,
        expression = expression,
        variableName = variableName,
        label = label,
        frameWidthPx = frameWidthPx,
        frameHeightPx = frameHeightPx,
        guessX = guess?.x,
        guessY = guess?.y,
        searchStartValue = searchStartValue,
        searchEndValue = searchEndValue,
        searchRadius = searchRadius,
        n = n,
        angle = angle,
        useRadians = useRadians,
        axisStartX = axisStart?.x,
        axisStartY = axisStart?.y,
        axisEndX = axisEnd?.x,
        axisEndY = axisEnd?.y,
        selectedWidgetId = selectedWidgetIndex?.let { selectedId -> sourceWidgetIds.getOrNull(selectedId) } ?: selectedWidgetIds.firstOrNull(),
        selectedWidgetIds = selectedWidgetIds,
        // Functions and pages have no sources, whatever was selected when they were made.
        sourceWidgetIds = if (operation == MathEditorOperation.FUNCTION || operation == MathEditorOperation.NEW_PAGE) emptyList()
            else if (selectedWidgetIds.isNotEmpty()) selectedWidgetIds else sourceWidgetIds,
        colorArgb = colorArgb,
        scalarInputs = scalarInputs,
    )
}

fun MathWidgetDependencySpec.toRequest(selectedWidgetIndex: Int?): MathEditorRequest {
    return MathEditorRequest(
        operation = operation,
        center = MathPoint(centerX, centerY),
        dependencyGroupId = groupId,
        pointMode = pointMode,
        lineMode = lineMode,
        circleMode = circleMode,
        point = pointX?.let { x -> pointY?.let { y -> MathPoint(x, y) } },
        pointConstraintWidgetId = pointConstraintWidgetId,
        pointConstraintLineIndex = pointConstraintLineIndex,
        lineStart = lineStartX?.let { x -> lineStartY?.let { y -> MathPoint(x, y) } },
        lineEnd = lineEndX?.let { x -> lineEndY?.let { y -> MathPoint(x, y) } },
        lineAngleDegrees = lineAngleDegrees,
        lineLength = lineLength,
        circleCenter = circleCenterX?.let { x -> circleCenterY?.let { y -> MathPoint(x, y) } },
        circleRadius = circleRadius,
        circleRadiusPoint = circleRadiusPointX?.let { x -> circleRadiusPointY?.let { y -> MathPoint(x, y) } },
        circlePoint1 = circlePoint1X?.let { x -> circlePoint1Y?.let { y -> MathPoint(x, y) } },
        circlePoint2 = circlePoint2X?.let { x -> circlePoint2Y?.let { y -> MathPoint(x, y) } },
        circlePoint3 = circlePoint3X?.let { x -> circlePoint3Y?.let { y -> MathPoint(x, y) } },
        expression = expression,
        variableName = variableName,
        label = label,
        frameWidthPx = frameWidthPx,
        frameHeightPx = frameHeightPx,
        guess = guessX?.let { x -> guessY?.let { y -> MathPoint(x, y) } },
        searchStartValue = searchStartValue,
        searchEndValue = searchEndValue,
        searchRadius = searchRadius,
        n = n,
        angle = angle,
        useRadians = useRadians,
        axisStart = axisStartX?.let { x -> axisStartY?.let { y -> MathPoint(x, y) } },
        axisEnd = axisEndX?.let { x -> axisEndY?.let { y -> MathPoint(x, y) } },
        selectedWidgetIndex = selectedWidgetIndex,
        selectedWidgetIds = selectedWidgetIds,
        measurementDisplayMode = measurementDisplayMode,
        gridVisible = true,
        axisVisible = true,
        colorArgb = colorArgb,
        scalarInputs = scalarInputs,
    )
}

/**
 * Builds the widgets a request describes. Function zeros, extrema and crossings are read from
 * [solver]; while one is still being computed the result is empty and the caller resolves it.
 */
fun buildMathWidgetsFromRequest(
    request: MathEditorRequest,
    widgets: List<MathWidget>,
    pageIndex: Int = widgets.firstOrNull()?.pageIndex ?: 0,
    solver: MathGraphSolver,
    labels: MathConstructionLabels = MathConstructionLabels.Fallback,
): List<MathWidget> {
    if (!request.numericInputsReady) return emptyList()
    // P7-C1: undefined constructions keep their list positions (selection indices) but offer nothing to build from.
    @Suppress("NAME_SHADOWING")
    val widgets = widgets.map { if (it.isDefined) it else it.copy(geoObjects = emptyList()) }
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
        MathEditorOperation.DERIVATIVE -> request.selectedWidgetIds
    }
    val dependencySpec = when (request.operation) {
        MathEditorOperation.NEW_PAGE -> null
        else -> request.toDependencySpec(groupId = request.dependencyGroupId ?: nextMathDependencyGroupId(), sourceWidgetIds = sourceWidgetIds)
    }

    val createdWidgets = when (request.operation) {
        MathEditorOperation.NEW_PAGE -> {
            listOf(
                createMathPageWidget(
                    center = request.center.toOffset(),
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
            var pointSolution: MathConstructedPoint? = null
            val constraintLine = request.pointConstraintWidgetId?.let { widgetId ->
                val constraintWidget = widgets.firstOrNull { it.id == widgetId }
                val lineIndex = request.pointConstraintLineIndex ?: 0
                constraintWidget?.geoObjects?.getOrNull(lineIndex) as? GeoObject.LineSegment
            }
            val point = when (request.pointMode) {
                MathPointDefinitionMode.COORDINATE -> rawPoint
                MathPointDefinitionMode.INTEGER -> MathPoint(rawPoint.x.roundToInt().toDouble(), rawPoint.y.roundToInt().toDouble())
                MathPointDefinitionMode.INTERSECTION -> {
                    val intersectionObjects = allObjects.filter { it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph }
                    (nearestIntersectionSolved(intersectionObjects, rawPoint, viewport = combinedViewport(widgets), solver = solver) ?: return emptyList())
                        .also { pointSolution = it }.point
                }
                MathPointDefinitionMode.EXTREMUM_MIN -> {
                    val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                        nearestExtremumPoint(graph, rawPoint, searchRadiusPx = request.searchRadius, viewport = widget.contentViewportOrDefault(), findMax = false, solver = solver)
                    }
                    extremumCandidates.minByOrNull { it.distanceTo(rawPoint) } ?: return emptyList()
                }
                MathPointDefinitionMode.EXTREMUM_MAX -> {
                    val extremumCandidates = selectedGraphWidgets.mapNotNull { (widget, graph) ->
                        nearestExtremumPoint(graph, rawPoint, searchRadiusPx = request.searchRadius, viewport = widget.contentViewportOrDefault(), findMax = true, solver = solver)
                    }
                    extremumCandidates.minByOrNull { it.distanceTo(rawPoint) } ?: return emptyList()
                }
            }
            val constrainedPoint = constraintLine?.let { line ->
                projectPointToLine(point, MathLine(MathPoint(line.startX, line.startY), MathPoint(line.endX, line.endY)))
            } ?: point
            val pointRecipe = when {
                constraintLine != null -> recipe(MathExactKind.PROJECT, listOf(point.x, point.y,
                    constraintLine.startX, constraintLine.startY, constraintLine.endX, constraintLine.endY), listOf("x", "y"))
                request.pointMode == MathPointDefinitionMode.INTERSECTION -> intersectionRecipe(allObjects, point)
                else -> null
            }
            val mode = when (request.pointMode) {
                MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER -> MathWidgetInteractionMode.DIRECT
                MathPointDefinitionMode.INTERSECTION, MathPointDefinitionMode.EXTREMUM_MIN, MathPointDefinitionMode.EXTREMUM_MAX -> MathWidgetInteractionMode.LOCKED
            }
            listOf(
                createMathPointWidgetAt(
                    point = constrainedPoint,
                    label = request.label ?: if (request.pointMode == MathPointDefinitionMode.INTERSECTION) labels.intersection else null,
                    pageIndex = pageIndex,
                    interactionMode = mode,
                    dependency = dependencySpec,
                    constraintLineWidgetId = request.pointConstraintWidgetId,
                    constraintLineIndex = request.pointConstraintLineIndex,
                    constraintLineStart = constraintLine?.let { MathPoint(it.startX, it.startY) },
                    constraintLineEnd = constraintLine?.let { MathPoint(it.endX, it.endY) },
                ).withExactRecipes { listOfNotNull(pointRecipe) }
                    .let { widget -> pointSolution?.takeIf { constraintLine == null }?.let(widget::withSolution) ?: widget }
            )
        }

        MathEditorOperation.LINE -> {
            val selectedPoints = selectedWidgets.mapNotNull { it.firstPointDocumentMathPointOrNull() }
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
            var circleRecipe: MathExactRecipe? = null
            val circle = when (request.circleMode) {
                MathCircleDefinitionMode.RADIUS -> {
                    val selectedCenter = request.selectedWidgetIds.firstOrNull()?.let { selectedId ->
                        widgets.firstOrNull { it.id == selectedId }?.firstPointDocumentMathPointOrNull()
                    }
                    if (request.selectedWidgetIds.isNotEmpty() && selectedCenter == null) {
                        return emptyList()
                    }
                    val circleCenter = selectedCenter ?: request.circleCenter ?: return emptyList()
                    val radius = request.circleRadius
                        ?: request.circleRadiusPoint?.let { radiusPoint ->
                            circleRecipe = recipe(MathExactKind.LENGTH, listOf(circleCenter.x, circleCenter.y, radiusPoint.x, radiusPoint.y), listOf("radius"))
                            circleCenter.distanceTo(radiusPoint)
                        }
                        ?: return emptyList()
                    GeoObject.Circle(
                        centerX = circleCenter.x,
                        centerY = circleCenter.y,
                        radius = radius,
                        strokeWidth = 4f,
                        label = request.label,
                    )
                }
                MathCircleDefinitionMode.THREE_POINT -> {
                    val first = request.circlePoint1 ?: return emptyList()
                    val second = request.circlePoint2 ?: return emptyList()
                    val third = request.circlePoint3 ?: return emptyList()
                    val circle = circleThroughThreePoints(first, second, third) ?: return emptyList()
                    circleRecipe = recipe(MathExactKind.CIRCLE_3P, listOf(first.x, first.y, second.x, second.y, third.x, third.y),
                        listOf("centerX", "centerY", "radius"))
                    GeoObject.Circle(
                        centerX = circle.center.x,
                        centerY = circle.center.y,
                        radius = circle.radius,
                        strokeWidth = 4f,
                        label = request.label,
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
                ).withExactRecipes { listOfNotNull(circleRecipe) }
            )
        }

        MathEditorOperation.FUNCTION -> {
            if (request.preparedCurve != null && request.preparedGraph == null) {
                if (!request.preparedCurve.matches(request.expression)) return emptyList()
                val start = request.scalarInputs[CURVE_START_FIELD] ?: DefaultCurveStart
                val end = request.scalarInputs[CURVE_END_FIELD] ?: DefaultCurveEnd
                if (request.preparedCurve.kind != MathCurveKind.IMPLICIT && !validCurveRange(start.projection, end.projection)) return emptyList()
                return listOf(
                    createMathCurveWidget(request.expression, request.preparedCurve.kind, start, end, request.label, pageIndex, dependencySpec).copy(
                        gridVisible = request.gridVisible,
                        axisVisible = request.axisVisible,
                        measurementDisplayMode = request.measurementDisplayMode,
                        showMeasurements = false,
                        backgroundColor = android.graphics.Color.TRANSPARENT
                    )
                )
            }
            if (request.preparedGraph != null && !request.preparedGraph.matches(request.expression, request.variableName)) return emptyList()
            // Only an input the math plugin has interpreted can become a function; there is no host parser fallback.
            val parsed = request.preparedGraph?.graph ?: return emptyList()
            listOf(
                createMathFunctionWidget(
                    center = Offset.Zero,
                    input = request.expression,
                    variableName = request.variableName,
                    label = request.label,
                    pageIndex = pageIndex,
                    interactionMode = MathWidgetInteractionMode.FUNCTION,
                    dependency = dependencySpec,
                    preparedInput = parsed,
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
            val solved = nearestIntersectionSolved(
                sourceObjects,
                guess,
                searchRadiusPx = request.searchRadius,
                viewport = combinedViewport(widgets),
                searchStartValue = request.searchStartValue,
                searchEndValue = request.searchEndValue,
                searchOrientation = searchOrientation,
                solver = solver,
            ) ?: return emptyList()
            val intersection = solved.point
            listOf(
                createMathPointWidgetAt(
                    intersection,
                    label = request.label ?: labels.intersection,
                    interactionMode = MathWidgetInteractionMode.LOCKED,
                    dependency = dependencySpec
                ).withExactRecipes { listOfNotNull(intersectionRecipe(sourceObjects, intersection)) }.withSolution(solved)
            )
        }

        MathEditorOperation.ZERO -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val zero = nearestZeroPointSolved(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue,
                searchEndValue = request.searchEndValue,
                viewport = searchWidget.contentViewportOrDefault(),
                solver = solver,
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(zero.point, label = request.label ?: labels.zero, interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec)
                .withSolution(zero))
        }

        MathEditorOperation.EXTREMUM_MIN -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val extremum = nearestExtremumPointSolved(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue,
                searchEndValue = request.searchEndValue,
                viewport = searchWidget.contentViewportOrDefault(),
                findMax = false,
                solver = solver,
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(extremum.point, label = request.label ?: labels.minimum, interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec)
                .withSolution(extremum))
        }

        MathEditorOperation.EXTREMUM_MAX -> {
            val searchWidget = selectedSearchWidgets.firstOrNull() ?: return emptyList()
            val searchObject = selectedSearchObject ?: return emptyList()
            val extremum = nearestExtremumPointSolved(
                geoObject = searchObject,
                guess = guess,
                searchStartValue = request.searchStartValue,
                searchEndValue = request.searchEndValue,
                viewport = searchWidget.contentViewportOrDefault(),
                findMax = true,
                solver = solver,
            ) ?: return emptyList()
            listOf(createMathPointWidgetAt(extremum.point, label = request.label ?: labels.maximum, interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec)
                .withSolution(extremum))
        }

        MathEditorOperation.MIDPOINT -> {
            val pair = selectedLine?.let { MathPoint(it.startX, it.startY) to MathPoint(it.endX, it.endY) }
                ?: nearestPointPair(sourceObjects, guess)
                ?: return emptyList()
            listOf(createMathPointWidgetAt(midpoint(pair.first, pair.second), label = request.label ?: labels.midpoint, interactionMode = MathWidgetInteractionMode.LOCKED, dependency = dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.MIDPOINT, listOf(pair.first.x, pair.first.y, pair.second.x, pair.second.y), listOf("x", "y"))) })
        }

        MathEditorOperation.N_DIVISION -> {
            emptyList()
        }

        MathEditorOperation.PARALLEL -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val through = request.guess?.toOffset()?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess.toOffset()
            val parallel = parallelLineThrough(line, MathPoint.from(through))
            val throughPoint = MathPoint.from(through)
            listOf(widgetFromDocumentObject(parallel, request.label ?: labels.parallel, selectedWidget, dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.PARALLEL, listOf(line.startX, line.startY, line.endX, line.endY,
                    throughPoint.x, throughPoint.y, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
        }

        MathEditorOperation.PERPENDICULAR -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val through = request.guess?.toOffset()?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess.toOffset()
            val perpendicular = perpendicularLineThrough(line, MathPoint.from(through))
            val throughPoint = MathPoint.from(through)
            listOf(widgetFromDocumentObject(perpendicular, request.label ?: labels.perpendicular, selectedWidget, dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.PERPENDICULAR, listOf(line.startX, line.startY, line.endX, line.endY,
                    throughPoint.x, throughPoint.y, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
        }

        MathEditorOperation.PERPENDICULAR_BISECTOR -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val bisector = perpendicularBisector(line)
            listOf(widgetFromDocumentObject(bisector, request.label ?: labels.perpendicularBisector, selectedWidget, dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.PERPENDICULAR_BISECTOR, listOf(line.startX, line.startY, line.endX, line.endY, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
        }

        MathEditorOperation.EXTEND_LINE -> {
            val line = selectedLine ?: nearestPointPair(sourceObjects, guess)?.let { pair ->
                GeoObject.LineSegment(pair.first.x, pair.first.y, pair.second.x, pair.second.y, representation = LineRepresentation.LINE)
            } ?: return emptyList()
            val extended = extendedLine(line)
            listOf(widgetFromDocumentObject(extended, request.label ?: labels.extended, selectedWidget, dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.EXTEND, listOf(line.startX, line.startY, line.endX, line.endY, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
        }

        MathEditorOperation.TANGENT -> {
            val circle = selectedCircle
            if (circle == null) {
                // P7-C2: a tangent to a selected function at the typed (or tapped) x; for x = f(y), at y.
                val graphWidget = selectedWidgets.firstOrNull { it.firstFunctionGraphOrNull() != null } ?: return emptyList()
                val graph = graphWidget.firstFunctionGraphOrNull()!!
                val at = request.guess ?: return emptyList()
                val sideways = graph.orientation == GraphOrientation.X_OF_Y
                val axis = if (sideways) at.y else at.x
                val typed = request.scalarInputs[if (sideways) "guessY" else "guessX"]?.takeIf { it.projection.toBits() == axis.toBits() }?.raw
                val line = functionTangentLine(graph, axis, typed, solver) ?: return emptyList()
                listOf(widgetFromDocumentObject(line, request.label ?: labels.tangent, graphWidget, dependencySpec))
            } else {
                val through = request.guess?.toOffset()?.let { selectedWidget?.documentToContent(it) } ?: selectedWidget?.contentViewportOrDefault()?.safeCenter() ?: guess.toOffset()
                val tangent = tangentLine(circle, MathPoint.from(through))
                val tangentThrough = MathPoint.from(through)
                listOf(widgetFromDocumentObject(tangent, request.label ?: labels.tangent, selectedWidget, dependencySpec)
                    .withExactRecipes { listOf(recipe(MathExactKind.TANGENT, listOf(circle.centerX, circle.centerY, circle.radius,
                        tangentThrough.x, tangentThrough.y, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
            }
        }

        MathEditorOperation.DERIVATIVE -> {
            // P7-C2: the derivative of the selected function, a function that follows its source.
            val sourceWidget = selectedWidgets.firstOrNull { it.firstFunctionGraphOrNull() != null } ?: return emptyList()
            val graph = sourceWidget.firstFunctionGraphOrNull()!!
            val derivative = derivativeFunctionWidget(graph, request.label ?: derivativeLabel(graph.label ?: sourceWidget.label),
                pageIndex, dependencySpec, solver) ?: return emptyList()
            listOf(derivative.copy(gridVisible = request.gridVisible, axisVisible = request.axisVisible, showMeasurements = false,
                backgroundColor = android.graphics.Color.TRANSPARENT))
        }

        MathEditorOperation.ANGLE_BISECTOR -> {
            val anchors = collectAnchorPoints(sourceObjects)
            if (anchors.size < 3) {
                return emptyList()
            }
            val (first, vertex, second) = nearestAnchorTriple(anchors, guess)
            val bisector = angleBisector(first, vertex, second)
            listOf(widgetFromDocumentObject(bisector, request.label ?: labels.angleBisector, selectedWidget, dependencySpec)
                .withExactRecipes { listOf(recipe(MathExactKind.ANGLE_BISECTOR, listOf(first.x, first.y, vertex.x, vertex.y,
                    second.x, second.y, LARGE_CONSTRUCTION_LINE_LENGTH), listOf("startX", "startY", "endX", "endY"))) })
        }

        MathEditorOperation.ROTATE -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val localPivot = request.guess?.toOffset()?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val degrees = if (request.useRadians) Math.toDegrees(request.angle) else request.angle
            val pivot = MathPoint.from(localPivot)
            val rotatedObjects = sourceWidget.geoObjects.map { rotateObject(it, pivot, degrees) }
            listOf(widgetFromLocalObjects(rotatedObjects, request.label ?: sourceWidget.label ?: labels.rotation, sourceWidget, dependencySpec)
                .withTransformRecipes(sourceWidget.geoObjects) { x, y, keys -> recipe(MathExactKind.ROTATE, listOf(x, y, pivot.x, pivot.y, degrees), keys) })
        }

        MathEditorOperation.MIRROR_CENTER -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val localCenter = request.guess?.toOffset()?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().safeCenter()
            val center = MathPoint.from(localCenter)
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossPoint(it, center) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: labels.pointReflection, sourceWidget, dependencySpec)
                .withTransformRecipes(sourceWidget.geoObjects) { x, y, keys -> recipe(MathExactKind.ROTATE, listOf(x, y, center.x, center.y, 180.0), keys) })
        }

        MathEditorOperation.MIRROR_AXIS -> {
            val sourceWidget = selectedWidgets.firstOrNull() ?: return emptyList()
            val axisStart = request.axisStart?.toOffset()?.let { sourceWidget.documentToContent(it) } ?: sourceWidget.contentViewportOrDefault().topLeft()
            val axisEnd = request.axisEnd?.toOffset()?.let { sourceWidget.documentToContent(it) } ?: Offset(sourceWidget.contentViewportOrDefault().right, sourceWidget.contentViewportOrDefault().top)
            val (start, end) = MathPoint.from(axisStart) to MathPoint.from(axisEnd)
            val mirroredObjects = sourceWidget.geoObjects.map { mirrorObjectAcrossLine(it, start, end) }
            listOf(widgetFromLocalObjects(mirroredObjects, request.label ?: sourceWidget.label ?: labels.axisReflection, sourceWidget, dependencySpec)
                .withTransformRecipes(sourceWidget.geoObjects) { x, y, keys -> recipe(MathExactKind.MIRROR_LINE, listOf(x, y, start.x, start.y, end.x, end.y), keys) })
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
    is GeoObject.Curve -> color
}

internal fun GeoObject.withPrimaryColor(colorArgb: Int): GeoObject = when (this) {
    is GeoObject.Point -> copy(color = colorArgb)
    is GeoObject.LineSegment -> copy(color = colorArgb)
    is GeoObject.Circle -> copy(color = colorArgb)
    is GeoObject.FunctionGraph -> copy(color = colorArgb)
    is GeoObject.Curve -> copy(color = colorArgb)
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
    pageIndex: Int = widgets.firstOrNull()?.pageIndex ?: 0,
    solver: MathGraphSolver,
): List<MathWidget> {
    val selectedWidgetIndex = dependency.selectedWidgetId?.let { selectedId ->
        widgets.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
    }
    val request = dependency.toRequest(selectedWidgetIndex)
    return buildMathWidgetsFromRequest(request, widgets, pageIndex = pageIndex, solver = solver).map { widget ->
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
            val documentPoint = point?.let { contentToDocument(MathPoint(it.x, it.y)) } ?: MathPoint.from(origin)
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
                lineStart = line?.let { contentToDocument(MathPoint(it.startX, it.startY)) },
                lineEnd = line?.let { contentToDocument(MathPoint(it.endX, it.endY)) },
                label = line?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        MathEditorOperation.CIRCLE -> {
            val circle = geoObjects.firstOrNull { it is GeoObject.Circle } as? GeoObject.Circle
            val centerPoint = circle?.let { contentToDocument(MathPoint(it.centerX, it.centerY)) } ?: MathPoint.from(origin)
            val radiusPoint = circle?.let { contentToDocument(MathPoint(it.centerX + it.radius, it.centerY)) }
            baseRequest.copy(
                circleMode = MathCircleDefinitionMode.RADIUS,
                circleCenter = centerPoint,
                circleRadiusPoint = radiusPoint,
                circleRadius = if (circle != null && radiusPoint != null) circle.radius else baseRequest.circleRadius,
                label = circle?.label ?: label,
                measurementDisplayMode = measurementDisplayMode,
                gridVisible = gridVisible,
                axisVisible = axisVisible
            )
        }

        MathEditorOperation.FUNCTION -> {
            val graph = geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
            baseRequest.copy(
                expression = graph?.rawInput ?: graph?.expression ?: baseRequest.expression,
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
        is GeoObject.FunctionGraph, is GeoObject.Curve -> MathEditorOperation.FUNCTION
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
    start: MathPoint,
    candidate: MathPoint,
    lockedAngleDegrees: Double?,
    lockedLength: Double?
): MathPoint {
    val dx = candidate.x - start.x
    val dy = candidate.y - start.y
    val candidateLength = hypot(dx, dy)
    val length = lockedLength?.takeIf { it > 0.0 } ?: candidateLength.takeIf { it > 1e-4 } ?: 120.0
    if (lockedAngleDegrees == null) {
        return if (lockedLength != null && candidateLength > 1e-4) {
            val directionX = dx / candidateLength
            val directionY = dy / candidateLength
            MathPoint(start.x + directionX * length, start.y + directionY * length)
        } else {
            candidate
        }
    }

    val candidateAngle = if (candidateLength > 1e-4) {
        Math.toDegrees(atan2(dy, dx)).toFloat()
    } else {
        -90f
    }
    val northDelta = shortestAngleDelta(-90f, candidateAngle)
    val southDelta = shortestAngleDelta(90f, candidateAngle)
    val baseAngle = if (abs(northDelta) <= abs(southDelta)) -90f else 90f
    val signedAngle = lockedAngleDegrees.coerceIn(0.0, 90.0) * if (shortestAngleDelta(baseAngle, candidateAngle) < 0f) -1.0 else 1.0
    val finalAngleRadians = Math.toRadians(baseAngle.toDouble() + signedAngle)
    return MathPoint(
        x = start.x + cos(finalAngleRadians) * length,
        y = start.y + sin(finalAngleRadians) * length,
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

internal fun MathWidget.firstFunctionGraphOrNull(): GeoObject.FunctionGraph? {
    return geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
}

// Anchors stay Double: routing them through Compose Offsets (Float) lost precision and exactness.
private fun nearestPointPair(objects: List<GeoObject>, guess: MathPoint): Pair<MathPoint, MathPoint>? {
    val points = collectAnchorPoints(objects)
    if (points.size < 2) {
        return null
    }
    var bestPair: Pair<MathPoint, MathPoint>? = null
    var bestScore = Double.POSITIVE_INFINITY
    for (firstIndex in 0 until points.lastIndex) {
        for (secondIndex in firstIndex + 1 until points.size) {
            val first = points[firstIndex]
            val second = points[secondIndex]
            val score = midpoint(first, second).distanceTo(guess)
            if (score < bestScore) {
                bestScore = score
                bestPair = first to second
            }
        }
    }
    return bestPair
}

private fun collectAnchorPoints(objects: List<GeoObject>): List<MathPoint> {
    val points = mutableListOf<MathPoint>()
    objects.forEach { objectItem ->
        when (objectItem) {
            is GeoObject.Point -> points += MathPoint(objectItem.x, objectItem.y)
            is GeoObject.LineSegment -> {
                points += MathPoint(objectItem.startX, objectItem.startY)
                points += MathPoint(objectItem.endX, objectItem.endY)
            }
            is GeoObject.Circle -> {
                points += MathPoint(objectItem.centerX, objectItem.centerY)
                points += MathPoint(objectItem.centerX + objectItem.radius, objectItem.centerY)
            }
            is GeoObject.FunctionGraph, is GeoObject.Curve -> Unit
        }
    }
    return points
}

private fun nearestAnchorTriple(points: List<MathPoint>, guess: MathPoint): Triple<MathPoint, MathPoint, MathPoint> {
    var bestTriple = Triple(points[0], points[1], points[2])
    var bestScore = Double.POSITIVE_INFINITY
    for (firstIndex in 0 until points.size - 2) {
        for (secondIndex in firstIndex + 1 until points.size - 1) {
            for (thirdIndex in secondIndex + 1 until points.size) {
                val first = points[firstIndex]
                val second = points[secondIndex]
                val third = points[thirdIndex]
                val score = MathPoint((first.x + second.x + third.x) / 3.0, (first.y + second.y + third.y) / 3.0).distanceTo(guess)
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

/** Point-wise recipes for a transformed copy of [sources]: one per point of each object, by index. */
private fun MathWidget.withTransformRecipes(sources: List<GeoObject>, transform: (Double, Double, List<String>) -> MathExactRecipe): MathWidget {
    if (geoObjects.size != sources.size) return this
    val recipes = sources.map { source ->
        when (source) {
            is GeoObject.Point -> listOf(transform(source.x, source.y, listOf("x", "y")))
            is GeoObject.LineSegment -> listOf(transform(source.startX, source.startY, listOf("startX", "startY")),
                transform(source.endX, source.endY, listOf("endX", "endY")))
            is GeoObject.Circle -> listOf(transform(source.centerX, source.centerY, listOf("centerX", "centerY")))
            is GeoObject.FunctionGraph, is GeoObject.Curve -> emptyList()
        }
    }
    var index = 0
    // A rotated or mirrored copy is a new object: it must not keep the source object's identity (two objects
    // with one ID fail the page's save), nor the source's derived values.
    val copies = copy(geoObjects = geoObjects.map { it.asNewObject() })
    return copies.withExactRecipes { recipes.getOrElse(index++) { emptyList() } }
}

private fun GeoObject.asNewObject(): GeoObject {
    val metadata = metadata?.copy(id = java.util.UUID.randomUUID().toString(), sourceId = "", widgetId = 0, derivedValues = emptyMap()) ?: return this
    return when (this) {
        is GeoObject.Point -> copy(metadata = metadata)
        is GeoObject.LineSegment -> copy(metadata = metadata)
        is GeoObject.Circle -> copy(metadata = metadata)
        is GeoObject.FunctionGraph -> copy(metadata = metadata)
        is GeoObject.Curve -> copy(metadata = metadata)
    }
}

/**
 * Default names given to constructed objects when the user gave none. They are stored with the
 * object, so they are taken from the creating screen's language once; a dependency rebuild keeps
 * the stored name ([rebuildDependentMathWidgets]).
 */
data class MathConstructionLabels(
    val intersection: String,
    val zero: String,
    val minimum: String,
    val maximum: String,
    val midpoint: String,
    val parallel: String,
    val perpendicular: String,
    val perpendicularBisector: String,
    val extended: String,
    val tangent: String,
    val angleBisector: String,
    val rotation: String,
    val pointReflection: String,
    val axisReflection: String,
) {
    companion object {
        val Fallback = MathConstructionLabels("Intersection", "Zero", "Minimum", "Maximum", "Midpoint", "Parallel line",
            "Perpendicular", "Perpendicular bisector", "Extended line", "Tangent", "Angle bisector", "Rotation",
            "Point reflection", "Axis reflection")

        fun of(context: android.content.Context): MathConstructionLabels = MathConstructionLabels(
            context.getString(com.lavacrafter.notes.R.string.math_default_label_intersection),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_zero),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_minimum),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_maximum),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_midpoint),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_parallel),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_perpendicular),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_perpendicular_bisector),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_extended),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_tangent),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_angle_bisector),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_rotation),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_point_reflection),
            context.getString(com.lavacrafter.notes.R.string.math_default_label_axis_reflection),
        )
    }
}
