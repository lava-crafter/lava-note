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


import androidx.compose.ui.geometry.Offset
import kotlin.math.roundToInt

fun defaultMathEditorRequest(
    operation: MathEditorOperation,
    workspaceOrigin: Offset,
    selectedWidgetIndex: Int?,
    widgets: List<MathWidget>,
    defaultColorArgb: Int = android.graphics.Color.BLACK,
): MathEditorRequest {
    val selectedWidget = selectedWidgetIndex?.let { widgets.getOrNull(it) }
    val selectedWidgetIds = when (operation) {
        // A function or curve depends on nothing; the selection must not become its source (P7-B4).
        MathEditorOperation.FUNCTION,
        MathEditorOperation.LINE,
        MathEditorOperation.CIRCLE,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX -> emptyList()
        else -> selectedWidget?.id?.let { listOf(it) }.orEmpty()
    }
    return MathEditorRequest(
        operation = operation,
        center = MathPoint.from(workspaceOrigin),
        dependencyGroupId = nextMathDependencyGroupId(),
        point = MathPoint.from(workspaceOrigin),
        lineStart = when (operation) {
            MathEditorOperation.LINE -> null
            else -> MathPoint((workspaceOrigin.x - 120f).toDouble(), workspaceOrigin.y.toDouble())
        },
        lineEnd = when (operation) {
            MathEditorOperation.LINE -> null
            else -> MathPoint((workspaceOrigin.x + 120f).toDouble(), workspaceOrigin.y.toDouble())
        },
        // In radius mode, the first tap should define center. Do not prefill center.
        circleCenter = when (operation) {
            MathEditorOperation.CIRCLE -> null
            else -> MathPoint.from(workspaceOrigin)
        },
        guess = when (operation) {
            MathEditorOperation.ROTATE,
            MathEditorOperation.MIRROR_CENTER,
            MathEditorOperation.MIRROR_AXIS -> null
            else -> MathPoint.from(workspaceOrigin)
        },
        axisStart = when (operation) {
            MathEditorOperation.MIRROR_AXIS -> null
            else -> MathPoint((workspaceOrigin.x - 120f).toDouble(), workspaceOrigin.y.toDouble())
        },
        axisEnd = when (operation) {
            MathEditorOperation.MIRROR_AXIS -> null
            else -> MathPoint((workspaceOrigin.x + 120f).toDouble(), workspaceOrigin.y.toDouble())
        },
        selectedWidgetIndex = selectedWidgetIndex,
        selectedWidgetIds = selectedWidgetIds,
        colorArgb = selectedWidget?.geoObjects?.firstOrNull()?.primaryColor() ?: defaultColorArgb,
        measurementDisplayMode = selectedWidget
            ?.takeUnless { operation == MathEditorOperation.LINE || operation == MathEditorOperation.CIRCLE || operation == MathEditorOperation.FUNCTION }
            ?.measurementDisplayMode ?: when (operation) {
            MathEditorOperation.POINT,
            MathEditorOperation.CIRCLE,
            MathEditorOperation.FUNCTION -> MathMeasurementDisplayMode.HOVER_TAP_ONLY
            else -> MathMeasurementDisplayMode.OFF
        }
    )
}

fun MathEditorRequest.requiresCanvasSelection(): Boolean {
    return when (operation) {
        MathEditorOperation.NEW_PAGE,
        MathEditorOperation.FUNCTION -> false
        else -> true
    }
}

fun MathEditorRequest.applyCanvasSelection(
    target: MathWidgetPickTarget?,
    documentPoint: Offset,
    widgets: List<MathWidget>
): MathEditorRequest {
    val targetWidgetId = target?.widgetIdOrNull()
    val targetMathPoint = target?.selectionMathPoint(widgets, MathPoint.from(documentPoint)) ?: MathPoint.from(documentPoint)
    val targetWidgetIndex = targetWidgetId?.let { widgetId -> widgets.indexOfFirst { it.id == widgetId }.takeIf { it >= 0 } }
    val updatedSelectedWidgetIndex = targetWidgetIndex ?: selectedWidgetIndex
    val selectedWidgets = selectedWidgetIds.mapNotNull { widgetId -> widgets.firstOrNull { it.id == widgetId } }
    val selectedLine = selectedWidgets.mapNotNull { it.firstLineSegmentOrNull() }.firstOrNull()

    fun withSelectedWidget(widgetId: Long, limit: Int): List<Long> {
        if (limit <= 0) {
            return selectedWidgetIds
        }
        val updated = selectedWidgetIds.toMutableList()
        updated.remove(widgetId)
        updated.add(widgetId)
        return if (updated.size > limit) {
            updated.takeLast(limit)
        } else {
            updated
        }
    }

    return when (operation) {
        MathEditorOperation.NEW_PAGE,
        MathEditorOperation.DERIVATIVE,
        MathEditorOperation.FUNCTION -> this

        MathEditorOperation.POINT -> when (pointMode) {
            MathPointDefinitionMode.COORDINATE -> copy(
                point = targetMathPoint,
                pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) targetWidgetId else null,
                pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            MathPointDefinitionMode.INTEGER -> copy(
                point = MathPoint(targetMathPoint.x.roundToInt().toDouble(), targetMathPoint.y.roundToInt().toDouble()),
                pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) targetWidgetId else null,
                pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            MathPointDefinitionMode.INTERSECTION -> copy(
                guess = MathPoint.from(documentPoint),
                point = MathPoint.from(documentPoint),
                pointConstraintWidgetId = null,
                pointConstraintLineIndex = null,
                selectedWidgetIds = emptyList(),
                selectedWidgetIndex = selectedWidgetIndex
            )
            MathPointDefinitionMode.EXTREMUM_MIN,
            MathPointDefinitionMode.EXTREMUM_MAX -> copy(
                guess = targetMathPoint,
                pointConstraintWidgetId = null,
                pointConstraintLineIndex = null,
                selectedWidgetIds = if (targetWidgetId != null) withSelectedWidget(targetWidgetId, 1) else selectedWidgetIds,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.LINE -> {
            if (lineMode == MathLineDefinitionMode.ANGLE && selectedWidgetIds.size >= 1) {
                val start = selectedWidgets.firstOrNull()?.firstPointDocumentMathPointOrNull() ?: lineStart ?: return this
                val end = resolveAngleLengthLineEnd(
                    start = start,
                    candidate = targetMathPoint,
                    lockedAngleDegrees = lineAngleDegrees,
                    lockedLength = lineLength,
                )
                return copy(
                    lineEnd = end,
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
            val pointWidgetId = targetWidgetId ?: return this
            val pointWidget = widgets.firstOrNull { it.id == pointWidgetId } ?: return this
            if (pointWidget.firstPointDocumentMathPointOrNull() == null) {
                return this
            }
            val updatedPointIds = withSelectedWidget(pointWidgetId, if (lineMode == MathLineDefinitionMode.ANGLE) 1 else 2)
            val selectedPoints = updatedPointIds.mapNotNull { selectedId ->
                widgets.firstOrNull { it.id == selectedId }?.firstPointDocumentMathPointOrNull()
            }
            copy(
                lineStart = selectedPoints.getOrNull(0),
                lineEnd = selectedPoints.getOrNull(1),
                selectedWidgetIds = updatedPointIds,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.CIRCLE -> when (circleMode) {
            MathCircleDefinitionMode.RADIUS -> when {
                circleCenter == null -> {
                    val pointWidgetId = targetWidgetId ?: return this
                    val pointWidget = widgets.firstOrNull { it.id == pointWidgetId } ?: return this
                    val centerPoint = pointWidget.firstPointDocumentMathPointOrNull() ?: return this
                    copy(
                        circleCenter = centerPoint,
                        circleRadiusPoint = null,
                        selectedWidgetIds = withSelectedWidget(pointWidgetId, 1),
                        selectedWidgetIndex = updatedSelectedWidgetIndex
                    )
                }
                circleRadiusPoint == null -> copy(
                    circleRadiusPoint = targetMathPoint,
                    circleRadius = circleCenter.distanceTo(targetMathPoint),
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
                else -> copy(
                    circleRadiusPoint = targetMathPoint,
                    circleRadius = circleCenter.distanceTo(targetMathPoint),
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
            MathCircleDefinitionMode.THREE_POINT -> when {
                circlePoint1 == null -> copy(circlePoint1 = targetMathPoint, selectedWidgetIndex = updatedSelectedWidgetIndex)
                circlePoint2 == null -> copy(circlePoint2 = targetMathPoint, selectedWidgetIndex = updatedSelectedWidgetIndex)
                else -> copy(circlePoint3 = targetMathPoint, selectedWidgetIndex = updatedSelectedWidgetIndex)
            }
        }

        MathEditorOperation.INTERSECTION,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX -> {
            if (operation != MathEditorOperation.INTERSECTION && selectedSearchWidgets(widgets).isEmpty()) {
                val searchWidgetId = targetWidgetId ?: return this
                val searchWidget = widgets.firstOrNull { it.id == searchWidgetId } ?: return this
                if (!searchWidget.hasSearchTargetObject()) {
                    return this
                }
                return copy(
                    selectedWidgetIds = listOf(searchWidgetId),
                    selectedWidgetIndex = updatedSelectedWidgetIndex,
                    searchSelectionMode = MathSearchSelectionMode.START_BOUNDARY,
                    searchStartValue = null,
                    searchEndValue = null,
                    guess = null
                )
            }
            val searchValue = searchAxisValue(targetMathPoint, widgets)
            when (searchSelectionMode) {
                MathSearchSelectionMode.START_BOUNDARY -> copy(
                    searchStartValue = searchValue,
                    searchSelectionMode = MathSearchSelectionMode.END_BOUNDARY,
                    selectedWidgetIds = selectedWidgetIds,
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
                MathSearchSelectionMode.END_BOUNDARY -> {
                    val startValue = searchStartValue ?: return this
                    if (searchValue <= startValue) {
                        return this
                    }
                    copy(
                        searchEndValue = searchValue,
                        searchSelectionMode = MathSearchSelectionMode.GUESS,
                        selectedWidgetIds = selectedWidgetIds,
                        selectedWidgetIndex = updatedSelectedWidgetIndex
                    )
                }
                MathSearchSelectionMode.GUESS -> copy(
                    guess = targetMathPoint,
                    selectedWidgetIds = selectedWidgetIds,
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
        }

        MathEditorOperation.MIDPOINT -> copy(
            guess = targetMathPoint,
            selectedWidgetIds = if (targetWidgetId != null) withSelectedWidget(targetWidgetId, 2) else selectedWidgetIds,
            selectedWidgetIndex = updatedSelectedWidgetIndex
        )

        MathEditorOperation.N_DIVISION -> this

        MathEditorOperation.PARALLEL,
        MathEditorOperation.PERPENDICULAR,
        MathEditorOperation.PERPENDICULAR_BISECTOR,
        MathEditorOperation.EXTEND_LINE -> if (targetWidgetId != null && selectedLine == null) {
            copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 2),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        } else {
            copy(
                guess = targetMathPoint,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.TANGENT -> if (selectedWidgetIds.isEmpty() && targetWidgetId != null) {
            copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 1),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        } else {
            copy(
                guess = targetMathPoint,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.ANGLE_BISECTOR -> copy(
            guess = targetMathPoint,
            selectedWidgetIds = if (targetWidgetId != null) withSelectedWidget(targetWidgetId, 3) else selectedWidgetIds,
            selectedWidgetIndex = updatedSelectedWidgetIndex
        )

        MathEditorOperation.ROTATE -> if (selectedWidgetIds.isEmpty() && targetWidgetId != null) {
            copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 1),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        } else {
            copy(
                guess = targetMathPoint,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.MIRROR_CENTER -> if (selectedWidgetIds.isEmpty() && targetWidgetId != null) {
            copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 1),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        } else {
            copy(
                guess = targetMathPoint,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.MIRROR_AXIS -> when {
            selectedWidgetIds.isEmpty() && targetWidgetId != null -> copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 1),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            axisStart == null -> copy(axisStart = targetMathPoint, selectedWidgetIndex = updatedSelectedWidgetIndex)
            axisEnd == null -> copy(axisEnd = targetMathPoint, selectedWidgetIndex = updatedSelectedWidgetIndex)
            else -> copy(axisStart = targetMathPoint, axisEnd = null, selectedWidgetIndex = updatedSelectedWidgetIndex)
        }
    }
}

private fun MathWidgetPickTarget.widgetIdOrNull(): Long? {
    return when (this) {
        is MathWidgetPickTarget.Widget -> widgetId
        is MathWidgetPickTarget.Anchor -> anchorHit.widgetId
        is MathWidgetPickTarget.PointOnLine -> widgetId
    }
}

private fun MathWidgetPickTarget.selectionMathPoint(widgets: List<MathWidget>, fallback: MathPoint): MathPoint {
    return when (this) {
        is MathWidgetPickTarget.Widget -> {
            widgets.firstOrNull { it.id == widgetId }?.firstPointDocumentMathPointOrNull() ?: fallback
        }
        is MathWidgetPickTarget.Anchor -> {
            widgets.firstOrNull { it.id == anchorHit.widgetId }
                ?.contentToDocument(anchorHit.anchor.toMathPoint())
                ?: anchorHit.anchor.toMathPoint()
        }
        is MathWidgetPickTarget.PointOnLine -> projectedPoint
    }
}

private fun MathEditorRequest.selectedGraphWidgets(widgets: List<MathWidget>): List<MathWidget> {
    if (selectedWidgetIds.isEmpty()) {
        return emptyList()
    }
    return selectedWidgetIds.mapNotNull { widgetId -> widgets.firstOrNull { it.id == widgetId } }
}

private fun MathEditorRequest.selectedSearchWidgets(widgets: List<MathWidget>): List<MathWidget> {
    return selectedGraphWidgets(widgets).filter { it.hasSearchTargetObject() }
}

fun MathEditorRequest.selectionChangedComparedTo(previous: MathEditorRequest): Boolean {
    return selectedWidgetIndex != previous.selectedWidgetIndex ||
        selectedWidgetIds != previous.selectedWidgetIds ||
        pointConstraintWidgetId != previous.pointConstraintWidgetId ||
    pointConstraintLineIndex != previous.pointConstraintLineIndex ||
    searchSelectionMode != previous.searchSelectionMode ||
    searchStartValue != previous.searchStartValue ||
    searchEndValue != previous.searchEndValue ||
    guess != previous.guess
}

fun MathWidgetPickTarget?.widgetIndexOrNull(widgets: List<MathWidget>): Int? {
    val widgetId = when (this) {
        is MathWidgetPickTarget.Widget -> widgetId
        is MathWidgetPickTarget.Anchor -> anchorHit.widgetId
        is MathWidgetPickTarget.PointOnLine -> widgetId
        null -> return null
    }
    return widgets.indexOfFirst { it.id == widgetId }.takeIf { it >= 0 }
}

private fun MathEditorRequest.searchAxisValue(point: MathPoint, widgets: List<MathWidget>): Double {
    return when (primarySearchOrientation(widgets)) {
        GraphOrientation.Y_OF_X -> point.x
        GraphOrientation.X_OF_Y -> point.y
    }
}

fun MathEditorRequest.primarySearchOrientation(widgets: List<MathWidget>): GraphOrientation {
    fun MathWidget.functionGraphOrNull(): GeoObject.FunctionGraph? {
        return geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
    }

    selectedWidgetIndex?.let { index ->
        widgets.getOrNull(index)?.functionGraphOrNull()?.orientation?.let { return it }
    }

    val selectedGraphOrientation = selectedSearchWidgets(widgets)
        .mapNotNull { widget -> widget.functionGraphOrNull()?.orientation }
        .firstOrNull()
    if (selectedGraphOrientation != null) {
        return selectedGraphOrientation
    }

    return widgets.mapNotNull { widget -> widget.functionGraphOrNull()?.orientation }.firstOrNull() ?: GraphOrientation.Y_OF_X
}

private fun MathWidget.hasSearchTargetObject(): Boolean {
    return geoObjects.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    }
}
