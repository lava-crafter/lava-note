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
        MathEditorOperation.LINE,
        MathEditorOperation.CIRCLE,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX -> emptyList()
        else -> selectedWidget?.id?.let { listOf(it) }.orEmpty()
    }
    return MathEditorRequest(
        operation = operation,
        center = workspaceOrigin,
        dependencyGroupId = nextMathDependencyGroupId(),
        point = workspaceOrigin,
        lineStart = when (operation) {
            MathEditorOperation.LINE -> null
            else -> Offset(workspaceOrigin.x - 120f, workspaceOrigin.y)
        },
        lineEnd = when (operation) {
            MathEditorOperation.LINE -> null
            else -> Offset(workspaceOrigin.x + 120f, workspaceOrigin.y)
        },
        // In radius mode, the first tap should define center. Do not prefill center.
        circleCenter = when (operation) {
            MathEditorOperation.CIRCLE -> null
            else -> workspaceOrigin
        },
        guess = when (operation) {
            MathEditorOperation.ROTATE,
            MathEditorOperation.MIRROR_CENTER,
            MathEditorOperation.MIRROR_AXIS -> null
            else -> workspaceOrigin
        },
        axisStart = when (operation) {
            MathEditorOperation.MIRROR_AXIS -> null
            else -> Offset(workspaceOrigin.x - 120f, workspaceOrigin.y)
        },
        axisEnd = when (operation) {
            MathEditorOperation.MIRROR_AXIS -> null
            else -> Offset(workspaceOrigin.x + 120f, workspaceOrigin.y)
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

fun MathEditorRequest.selectionHint(widgets: List<MathWidget>): String {
    val selectedWidgets = selectedWidgetIds.mapNotNull { widgetId -> widgets.firstOrNull { it.id == widgetId } }
    val selectedLine = selectedWidgets.mapNotNull { it.firstLineSegmentOrNull() }.firstOrNull()
    val selectedSearchWidget = selectedSearchWidgets(widgets).firstOrNull()
    val searchStageHint = when {
        selectedSearchWidget == null -> "先点选一个线、函数或圆。"
        searchSelectionMode == MathSearchSelectionMode.START_BOUNDARY -> "先放左边界。"
        searchSelectionMode == MathSearchSelectionMode.END_BOUNDARY -> "再放右边界，必须在左边界右侧。"
        guess == null -> "最后放猜测点，系统只会在已选图元上找最近候选。"
        else -> "已给出猜测点，可以放入页面或继续微调。"
    }
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> "定义新数学页面。"
        MathEditorOperation.POINT -> when (pointMode) {
            MathPointDefinitionMode.COORDINATE -> "点选画布坐标，或直接输入坐标。"
            MathPointDefinitionMode.INTEGER -> "点选画布位置，坐标会自动取整。"
            MathPointDefinitionMode.INTERSECTION -> if (point == null) {
                "先用笔放置橙色猜测点，再根据猜测点寻找最近的线、函数、圆交点。"
            } else {
                "已放置猜测点，系统会预览最近交点；放入页面或取消会移除猜测点。"
            }
            MathPointDefinitionMode.EXTREMUM_MIN -> if (selectedGraphWidgets(widgets).isEmpty()) {
                "先点选函数图像，再给出搜索范围。"
            } else {
                "已选中函数图像，可以继续调搜索范围。"
            }
            MathPointDefinitionMode.EXTREMUM_MAX -> if (selectedGraphWidgets(widgets).isEmpty()) {
                "先点选函数图像，再给出搜索范围。"
            } else {
                "已选中函数图像，可以继续调搜索范围。"
            }
        }
        MathEditorOperation.LINE -> when (selectedWidgetIds.size) {
            0 -> "先点选第一个已放置的点。"
            1 -> "再点选第二个已放置的点。"
            else -> "两个点已选好，可以预览并放入页面。"
        }
        MathEditorOperation.CIRCLE -> when (circleMode) {
            MathCircleDefinitionMode.RADIUS -> when {
                circleCenter == null -> "第一下点选一个已放置的点作为圆心。"
                circleRadiusPoint == null -> "第二下点选半径点，或直接输入半径。"
                else -> "圆已定义完成，可以继续微调。"
            }
            MathCircleDefinitionMode.THREE_POINT -> when {
                circlePoint1 == null -> "依次点选三个圆上点。先选第一个点。"
                circlePoint2 == null -> "再选第二个点。"
                circlePoint3 == null -> "第三个点会跟随笔尖悬浮预览，落笔确认。"
                else -> "三点定圆已完成，可以放入页面。"
            }
        }
        MathEditorOperation.FUNCTION -> "输入表达式后会实时预览，非法表达式会被忽略。"
        MathEditorOperation.INTERSECTION -> if (selectedWidgetIds.size < 2) {
            searchStageHint
        } else {
            searchStageHint
        }
        MathEditorOperation.ZERO -> searchStageHint
        MathEditorOperation.EXTREMUM_MIN -> searchStageHint
        MathEditorOperation.EXTREMUM_MAX -> searchStageHint
        MathEditorOperation.MIDPOINT -> "点选两端点或图元，系统会取中点。"
        MathEditorOperation.N_DIVISION -> "n 等分点已停用。"
        MathEditorOperation.PARALLEL -> if (selectedLine == null) {
            "先点选一条线，或者依次点两个点来定线。"
        } else {
            "已选中参考线，继续点选通过点。"
        }
        MathEditorOperation.PERPENDICULAR -> if (selectedLine == null) {
            "先点选一条线，或者依次点两个点来定线。"
        } else {
            "已选中参考线，继续点选通过点。"
        }
        MathEditorOperation.PERPENDICULAR_BISECTOR -> if (selectedLine == null) {
            "先点选一条线，或者依次点两个点来定线。"
        } else {
            "已选中参考线，继续确认即可。"
        }
        MathEditorOperation.EXTEND_LINE -> if (selectedLine == null) {
            "先点选一条线，或者依次点两个点来定线。"
        } else {
            "已选中参考线，可以直接放入页面。"
        }
        MathEditorOperation.TANGENT -> if (selectedWidgetIds.isEmpty()) {
            "第 1 步：先用笔点选圆。"
        } else {
            "第 2 步：再点切点或通过点。"
        }
        MathEditorOperation.ANGLE_BISECTOR -> "点选三个角点，或直接依赖当前对象集合。"
        MathEditorOperation.ROTATE -> when {
            selectedWidgetIds.isEmpty() -> "第 1 步：先用笔点要旋转的对象。"
            guess == null -> "第 2 步：再点旋转中心，空白处或锚点都可以。"
            else -> "中心已定，角度可在气泡里继续输入。"
        }
        MathEditorOperation.MIRROR_CENTER -> when {
            selectedWidgetIds.isEmpty() -> "第 1 步：先点要中心对称的对象。"
            guess == null -> "第 2 步：再点对称中心。"
            else -> "对称中心已定，可以继续调整。"
        }
        MathEditorOperation.MIRROR_AXIS -> when {
            selectedWidgetIds.isEmpty() -> "第 1 步：先点要轴对称的对象。"
            axisStart == null -> "第 2 步：再点对称轴起点，最好直接落在图元或线段上。"
            axisEnd == null -> "第 3 步：再点对称轴终点。"
            else -> "对称轴已定，可以继续调整。"
        }
    }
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
    val targetPoint = target?.selectionPoint(widgets, documentPoint) ?: documentPoint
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
        MathEditorOperation.FUNCTION -> this

        MathEditorOperation.POINT -> when (pointMode) {
            MathPointDefinitionMode.COORDINATE -> copy(
                point = targetPoint,
                precisePoint = MathPoint.from(targetPoint),
                pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) targetWidgetId else null,
                pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            MathPointDefinitionMode.INTEGER -> copy(
                point = Offset(targetPoint.x.roundToInt().toFloat(), targetPoint.y.roundToInt().toFloat()),
                precisePoint = MathPoint(targetPoint.x.roundToInt().toDouble(), targetPoint.y.roundToInt().toDouble()),
                pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) targetWidgetId else null,
                pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            MathPointDefinitionMode.INTERSECTION -> copy(
                guess = documentPoint,
                point = documentPoint,
                preciseGuess = MathPoint.from(documentPoint),
                precisePoint = MathPoint.from(documentPoint),
                pointConstraintWidgetId = null,
                pointConstraintLineIndex = null,
                selectedWidgetIds = emptyList(),
                selectedWidgetIndex = selectedWidgetIndex
            )
            MathPointDefinitionMode.EXTREMUM_MIN,
            MathPointDefinitionMode.EXTREMUM_MAX -> copy(
                guess = targetPoint,
                preciseGuess = MathPoint.from(targetPoint),
                pointConstraintWidgetId = null,
                pointConstraintLineIndex = null,
                selectedWidgetIds = if (targetWidgetId != null) withSelectedWidget(targetWidgetId, 1) else selectedWidgetIds,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.LINE -> {
            if (lineMode == MathLineDefinitionMode.ANGLE && selectedWidgetIds.size >= 1) {
                val start = selectedWidgets.firstOrNull()?.firstPointDocumentOrNull() ?: lineStart ?: return this
                val end = resolveAngleLengthLineEnd(
                    start = start,
                    candidate = targetPoint,
                    lockedAngleDegrees = lineAngleDegrees,
                    lockedLength = lineLength,
                )
                return copy(
                    lineEnd = end,
                    preciseLineEnd = MathPoint.from(end),
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
            val pointWidgetId = targetWidgetId ?: return this
            val pointWidget = widgets.firstOrNull { it.id == pointWidgetId } ?: return this
            if (pointWidget.firstPointDocumentOrNull() == null) {
                return this
            }
            val updatedPointIds = withSelectedWidget(pointWidgetId, if (lineMode == MathLineDefinitionMode.ANGLE) 1 else 2)
            val selectedPoints = updatedPointIds.mapNotNull { selectedId ->
                widgets.firstOrNull { it.id == selectedId }?.firstPointDocumentOrNull()
            }
            copy(
                lineStart = selectedPoints.getOrNull(0),
                lineEnd = selectedPoints.getOrNull(1),
                preciseLineStart = selectedPoints.getOrNull(0)?.let(MathPoint::from),
                preciseLineEnd = selectedPoints.getOrNull(1)?.let(MathPoint::from),
                selectedWidgetIds = updatedPointIds,
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.CIRCLE -> when (circleMode) {
            MathCircleDefinitionMode.RADIUS -> when {
                circleCenter == null -> {
                    val pointWidgetId = targetWidgetId ?: return this
                    val pointWidget = widgets.firstOrNull { it.id == pointWidgetId } ?: return this
                    val centerPoint = pointWidget.firstPointDocumentOrNull() ?: return this
                    copy(
                        circleCenter = centerPoint,
                        circleRadiusPoint = null,
                        preciseCircleCenter = MathPoint.from(centerPoint),
                        preciseCircleRadiusPoint = null,
                        selectedWidgetIds = withSelectedWidget(pointWidgetId, 1),
                        selectedWidgetIndex = updatedSelectedWidgetIndex
                    )
                }
                circleRadiusPoint == null -> copy(
                    circleRadiusPoint = targetPoint,
                    circleRadius = distance(circleCenter, targetPoint).toDouble(),
                    preciseCircleRadiusPoint = MathPoint.from(targetPoint),
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
                else -> copy(
                    circleRadiusPoint = targetPoint,
                    circleRadius = distance(circleCenter, targetPoint).toDouble(),
                    preciseCircleRadiusPoint = MathPoint.from(targetPoint),
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
            MathCircleDefinitionMode.THREE_POINT -> when {
                circlePoint1 == null -> copy(circlePoint1 = targetPoint, preciseCirclePoint1 = MathPoint.from(targetPoint), selectedWidgetIndex = updatedSelectedWidgetIndex)
                circlePoint2 == null -> copy(circlePoint2 = targetPoint, preciseCirclePoint2 = MathPoint.from(targetPoint), selectedWidgetIndex = updatedSelectedWidgetIndex)
                else -> copy(circlePoint3 = targetPoint, preciseCirclePoint3 = MathPoint.from(targetPoint), selectedWidgetIndex = updatedSelectedWidgetIndex)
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
            val searchValue = searchAxisValue(targetPoint, widgets)
            when (searchSelectionMode) {
                MathSearchSelectionMode.START_BOUNDARY -> copy(
                    searchStartValue = searchValue.toDouble(),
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
                        searchEndValue = searchValue.toDouble(),
                        searchSelectionMode = MathSearchSelectionMode.GUESS,
                        selectedWidgetIds = selectedWidgetIds,
                        selectedWidgetIndex = updatedSelectedWidgetIndex
                    )
                }
                MathSearchSelectionMode.GUESS -> copy(
                    guess = targetPoint,
                    preciseGuess = MathPoint.from(targetPoint),
                    selectedWidgetIds = selectedWidgetIds,
                    selectedWidgetIndex = updatedSelectedWidgetIndex
                )
            }
        }

        MathEditorOperation.MIDPOINT -> copy(
            guess = targetPoint,
            preciseGuess = MathPoint.from(targetPoint),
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
                guess = targetPoint,
                preciseGuess = MathPoint.from(targetPoint),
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
                guess = targetPoint,
                preciseGuess = MathPoint.from(targetPoint),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.ANGLE_BISECTOR -> copy(
            guess = targetPoint,
            preciseGuess = MathPoint.from(targetPoint),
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
                guess = targetPoint,
                preciseGuess = MathPoint.from(targetPoint),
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
                guess = targetPoint,
                preciseGuess = MathPoint.from(targetPoint),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
        }

        MathEditorOperation.MIRROR_AXIS -> when {
            selectedWidgetIds.isEmpty() && targetWidgetId != null -> copy(
                selectedWidgetIds = withSelectedWidget(targetWidgetId, 1),
                selectedWidgetIndex = updatedSelectedWidgetIndex
            )
            axisStart == null -> copy(axisStart = targetPoint, preciseAxisStart = MathPoint.from(targetPoint), selectedWidgetIndex = updatedSelectedWidgetIndex)
            axisEnd == null -> copy(axisEnd = targetPoint, preciseAxisEnd = MathPoint.from(targetPoint), selectedWidgetIndex = updatedSelectedWidgetIndex)
            else -> copy(axisStart = targetPoint, axisEnd = null, preciseAxisStart = MathPoint.from(targetPoint), preciseAxisEnd = null, selectedWidgetIndex = updatedSelectedWidgetIndex)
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

private fun MathWidgetPickTarget.selectionPoint(widgets: List<MathWidget>, fallback: Offset): Offset {
    return when (this) {
        is MathWidgetPickTarget.Widget -> {
            widgets.firstOrNull { it.id == widgetId }?.firstPointDocumentOrNull() ?: fallback
        }
        is MathWidgetPickTarget.Anchor -> {
            widgets.firstOrNull { it.id == anchorHit.widgetId }?.contentToDocument(Offset(anchorHit.anchor.x, anchorHit.anchor.y)) ?: Offset(anchorHit.anchor.x, anchorHit.anchor.y)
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

private fun MathEditorRequest.searchAxisValue(point: Offset, widgets: List<MathWidget>): Float {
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

private fun MathWidget.firstPointDocumentOrNull(): Offset? {
    val point = geoObjects.firstOrNull { it is GeoObject.Point } as? GeoObject.Point ?: return null
    return contentToDocument(Offset(point.x, point.y))
}

private fun MathWidget.hasSearchTargetObject(): Boolean {
    return geoObjects.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    }
}
