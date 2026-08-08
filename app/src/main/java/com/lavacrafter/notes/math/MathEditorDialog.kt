package com.lavacrafter.notes.math
import android.graphics.Paint
import android.graphics.Typeface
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


import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Raw math-editor fields retained separately from the parsed request. */
data class MathEditorDraft(
    val request: MathEditorRequest,
    val operation: MathEditorOperation,
    val dependencyGroupId: Long,
    val creationLabel: String,
    val expression: String,
    val variableName: String,
    val pointMode: MathPointDefinitionMode,
    val lineMode: MathLineDefinitionMode,
    val circleMode: MathCircleDefinitionMode,
    val pointConstraintWidgetId: Long?,
    val pointConstraintLineIndex: Int?,
    val pointX: String,
    val pointY: String,
    val lineStartX: String,
    val lineStartY: String,
    val lineEndX: String,
    val lineEndY: String,
    val lineAngleDegrees: String,
    val lineLengthInput: String,
    val circleCenterX: String,
    val circleCenterY: String,
    val circleRadius: String,
    val circleRadiusPointX: String,
    val circleRadiusPointY: String,
    val circlePoint1X: String,
    val circlePoint1Y: String,
    val circlePoint2X: String,
    val circlePoint2Y: String,
    val circlePoint3X: String,
    val circlePoint3Y: String,
    val guessX: String,
    val guessY: String,
    val searchStartValue: String,
    val searchEndValue: String,
    val searchSelectionMode: MathSearchSelectionMode,
    val searchRadius: String,
    val frameWidth: String,
    val frameHeight: String,
    val nDivision: String,
    val angleValue: String,
    val useRadians: Boolean,
    val axisStartX: String,
    val axisStartY: String,
    val axisEndX: String,
    val axisEndY: String,
    val measurementDisplayMode: MathMeasurementDisplayMode,
    val gridVisible: Boolean,
    val axisVisible: Boolean,
) {
    companion object {
        fun fromRequest(source: MathEditorRequest): MathEditorDraft {
            val dependencyGroupId = source.dependencyGroupId ?: nextMathDependencyGroupId()
            val request = source.copy(dependencyGroupId = dependencyGroupId)
            return MathEditorDraft(
                request = request,
                operation = request.operation,
                dependencyGroupId = dependencyGroupId,
                creationLabel = request.label.orEmpty(),
                expression = request.expression,
                variableName = request.variableName,
                pointMode = request.pointMode,
                lineMode = request.lineMode,
                circleMode = request.circleMode,
                pointConstraintWidgetId = request.pointConstraintWidgetId,
                pointConstraintLineIndex = request.pointConstraintLineIndex,
                pointX = request.point?.x?.toString().orEmpty(),
                pointY = request.point?.y?.toString().orEmpty(),
                lineStartX = request.lineStart?.x?.toString().orEmpty(),
                lineStartY = request.lineStart?.y?.toString().orEmpty(),
                lineEndX = request.lineEnd?.x?.toString().orEmpty(),
                lineEndY = request.lineEnd?.y?.toString().orEmpty(),
                lineAngleDegrees = request.lineAngleDegrees?.toString().orEmpty(),
                lineLengthInput = request.lineLength?.toString().orEmpty(),
                circleCenterX = request.circleCenter?.x?.toString().orEmpty(),
                circleCenterY = request.circleCenter?.y?.toString().orEmpty(),
                circleRadius = request.circleRadius?.toString().orEmpty(),
                circleRadiusPointX = request.circleRadiusPoint?.x?.toString().orEmpty(),
                circleRadiusPointY = request.circleRadiusPoint?.y?.toString().orEmpty(),
                circlePoint1X = request.circlePoint1?.x?.toString().orEmpty(),
                circlePoint1Y = request.circlePoint1?.y?.toString().orEmpty(),
                circlePoint2X = request.circlePoint2?.x?.toString().orEmpty(),
                circlePoint2Y = request.circlePoint2?.y?.toString().orEmpty(),
                circlePoint3X = request.circlePoint3?.x?.toString().orEmpty(),
                circlePoint3Y = request.circlePoint3?.y?.toString().orEmpty(),
                guessX = request.guess?.x?.toString().orEmpty(),
                guessY = request.guess?.y?.toString().orEmpty(),
                searchStartValue = request.searchStartValue?.toString().orEmpty(),
                searchEndValue = request.searchEndValue?.toString().orEmpty(),
                searchSelectionMode = request.searchSelectionMode,
                searchRadius = request.searchRadius.toString(),
                frameWidth = request.frameWidthPx.toString(),
                frameHeight = request.frameHeightPx.toString(),
                nDivision = request.n.toString(),
                angleValue = request.angle.toString(),
                useRadians = request.useRadians,
                axisStartX = request.axisStart?.x?.toString().orEmpty(),
                axisStartY = request.axisStart?.y?.toString().orEmpty(),
                axisEndX = request.axisEnd?.x?.toString().orEmpty(),
                axisEndY = request.axisEnd?.y?.toString().orEmpty(),
                measurementDisplayMode = request.measurementDisplayMode,
                gridVisible = request.gridVisible,
                axisVisible = request.axisVisible,
            )
        }
    }
}

@Composable
fun MathEditorDialog(
    visible: Boolean,
    request: MathEditorRequest,
    widgets: List<MathWidget>,
    pageIndex: Int = 0,
    onDismiss: () -> Unit,
    onRequestChange: (MathEditorRequest) -> Unit,
    onCreateWidgets: (List<MathWidget>) -> Unit,
    onRenameSelectedWidget: ((String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
    retainedDraft: MathEditorDraft? = null,
    onDraftChange: (MathEditorDraft?) -> Unit = {},
) {
    if (!visible) {
        return
    }

    val initialDraft = retainedDraft ?: MathEditorDraft.fromRequest(request)
    var operation by remember { mutableStateOf(initialDraft.operation) }
    var isOperationMenuExpanded by remember { mutableStateOf(false) }
    var creationLabel by remember { mutableStateOf(initialDraft.creationLabel) }
    var expression by remember { mutableStateOf(initialDraft.expression) }
    var variableName by remember { mutableStateOf(initialDraft.variableName) }
    var pointMode by remember { mutableStateOf(initialDraft.pointMode) }
    var lineMode by remember { mutableStateOf(initialDraft.lineMode) }
    var circleMode by remember { mutableStateOf(initialDraft.circleMode) }
    var pointConstraintWidgetId by remember { mutableStateOf(initialDraft.pointConstraintWidgetId) }
    var pointConstraintLineIndex by remember { mutableStateOf(initialDraft.pointConstraintLineIndex) }
    var dependencyGroupId by remember(initialDraft.dependencyGroupId) {
        mutableStateOf(initialDraft.dependencyGroupId)
    }
    var pointX by remember { mutableStateOf(initialDraft.pointX) }
    var pointY by remember { mutableStateOf(initialDraft.pointY) }
    var lineStartX by remember { mutableStateOf(initialDraft.lineStartX) }
    var lineStartY by remember { mutableStateOf(initialDraft.lineStartY) }
    var lineEndX by remember { mutableStateOf(initialDraft.lineEndX) }
    var lineEndY by remember { mutableStateOf(initialDraft.lineEndY) }
    var lineAngleDegrees by remember { mutableStateOf(initialDraft.lineAngleDegrees) }
    var lineLengthInput by remember { mutableStateOf(initialDraft.lineLengthInput) }
    var circleCenterX by remember { mutableStateOf(initialDraft.circleCenterX) }
    var circleCenterY by remember { mutableStateOf(initialDraft.circleCenterY) }
    var circleRadius by remember { mutableStateOf(initialDraft.circleRadius) }
    var circleRadiusPointX by remember { mutableStateOf(initialDraft.circleRadiusPointX) }
    var circleRadiusPointY by remember { mutableStateOf(initialDraft.circleRadiusPointY) }
    var circlePoint1X by remember { mutableStateOf(initialDraft.circlePoint1X) }
    var circlePoint1Y by remember { mutableStateOf(initialDraft.circlePoint1Y) }
    var circlePoint2X by remember { mutableStateOf(initialDraft.circlePoint2X) }
    var circlePoint2Y by remember { mutableStateOf(initialDraft.circlePoint2Y) }
    var circlePoint3X by remember { mutableStateOf(initialDraft.circlePoint3X) }
    var circlePoint3Y by remember { mutableStateOf(initialDraft.circlePoint3Y) }
    var guessX by remember { mutableStateOf(initialDraft.guessX) }
    var guessY by remember { mutableStateOf(initialDraft.guessY) }
    var searchStartValue by remember { mutableStateOf(initialDraft.searchStartValue) }
    var searchEndValue by remember { mutableStateOf(initialDraft.searchEndValue) }
    var searchSelectionMode by remember { mutableStateOf(initialDraft.searchSelectionMode) }
    var searchRadius by remember { mutableStateOf(initialDraft.searchRadius) }
    var frameWidth by remember { mutableStateOf(initialDraft.frameWidth) }
    var frameHeight by remember { mutableStateOf(initialDraft.frameHeight) }
    var nDivision by remember { mutableStateOf(initialDraft.nDivision) }
    var angleValue by remember { mutableStateOf(initialDraft.angleValue) }
    var useRadians by remember { mutableStateOf(initialDraft.useRadians) }
    var axisStartX by remember { mutableStateOf(initialDraft.axisStartX) }
    var axisStartY by remember { mutableStateOf(initialDraft.axisStartY) }
    var axisEndX by remember { mutableStateOf(initialDraft.axisEndX) }
    var axisEndY by remember { mutableStateOf(initialDraft.axisEndY) }
    var measurementDisplayMode by remember { mutableStateOf(initialDraft.measurementDisplayMode) }
    var gridVisible by remember { mutableStateOf(initialDraft.gridVisible) }
    var axisVisible by remember { mutableStateOf(initialDraft.axisVisible) }

    fun buildRequest(): MathEditorRequest {
        val effectivePointMode = if (
            operation == MathEditorOperation.POINT &&
            pointMode !in setOf(
                MathPointDefinitionMode.COORDINATE,
                MathPointDefinitionMode.INTEGER,
                MathPointDefinitionMode.INTERSECTION
            )
        ) {
            MathPointDefinitionMode.COORDINATE
        } else {
            pointMode
        }
        return MathEditorRequest(
            operation = operation,
            center = request.center,
            dependencyGroupId = dependencyGroupId,
            pointMode = effectivePointMode,
            lineMode = lineMode,
            circleMode = circleMode,
            point = pointX.toFloatOrNull()?.let { x -> pointY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            pointConstraintWidgetId = pointConstraintWidgetId,
            pointConstraintLineIndex = pointConstraintLineIndex,
            lineStart = lineStartX.toFloatOrNull()?.let { x -> lineStartY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            lineEnd = lineEndX.toFloatOrNull()?.let { x -> lineEndY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            lineAngleDegrees = lineAngleDegrees.toFloatOrNull(),
            lineLength = lineLengthInput.toFloatOrNull()?.takeIf { it > 0f },
            circleCenter = circleCenterX.toFloatOrNull()?.let { x -> circleCenterY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            circleRadius = circleRadius.toFloatOrNull(),
            circleRadiusPoint = circleRadiusPointX.toFloatOrNull()?.let { x -> circleRadiusPointY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            circlePoint1 = circlePoint1X.toFloatOrNull()?.let { x -> circlePoint1Y.toFloatOrNull()?.let { y -> Offset(x, y) } },
            circlePoint2 = circlePoint2X.toFloatOrNull()?.let { x -> circlePoint2Y.toFloatOrNull()?.let { y -> Offset(x, y) } },
            circlePoint3 = circlePoint3X.toFloatOrNull()?.let { x -> circlePoint3Y.toFloatOrNull()?.let { y -> Offset(x, y) } },
            expression = expression,
            variableName = variableName.ifBlank { "x" },
            label = creationLabel.trim().ifBlank { null },
            frameWidthPx = frameWidth.toFloatOrNull() ?: 640f,
            frameHeightPx = frameHeight.toFloatOrNull() ?: 420f,
            guess = guessX.toFloatOrNull()?.let { x -> guessY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            searchStartValue = searchStartValue.toFloatOrNull(),
            searchEndValue = searchEndValue.toFloatOrNull(),
            searchSelectionMode = searchSelectionMode,
            searchRadius = searchRadius.toFloatOrNull() ?: 250f,
            n = nDivision.toIntOrNull()?.coerceAtLeast(2) ?: 2,
            angle = angleValue.toFloatOrNull() ?: 0f,
            useRadians = useRadians,
            axisStart = axisStartX.toFloatOrNull()?.let { x -> axisStartY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            axisEnd = axisEndX.toFloatOrNull()?.let { x -> axisEndY.toFloatOrNull()?.let { y -> Offset(x, y) } },
            selectedWidgetIndex = request.selectedWidgetIndex,
            selectedWidgetIds = request.selectedWidgetIds,
            measurementDisplayMode = measurementDisplayMode,
            gridVisible = gridVisible,
            axisVisible = axisVisible
        )
    }

    fun buildDraft(nextRequest: MathEditorRequest = buildRequest()): MathEditorDraft {
        return MathEditorDraft(
            request = nextRequest,
            operation = operation,
            dependencyGroupId = dependencyGroupId,
            creationLabel = creationLabel,
            expression = expression,
            variableName = variableName,
            pointMode = pointMode,
            lineMode = lineMode,
            circleMode = circleMode,
            pointConstraintWidgetId = pointConstraintWidgetId,
            pointConstraintLineIndex = pointConstraintLineIndex,
            pointX = pointX,
            pointY = pointY,
            lineStartX = lineStartX,
            lineStartY = lineStartY,
            lineEndX = lineEndX,
            lineEndY = lineEndY,
            lineAngleDegrees = lineAngleDegrees,
            lineLengthInput = lineLengthInput,
            circleCenterX = circleCenterX,
            circleCenterY = circleCenterY,
            circleRadius = circleRadius,
            circleRadiusPointX = circleRadiusPointX,
            circleRadiusPointY = circleRadiusPointY,
            circlePoint1X = circlePoint1X,
            circlePoint1Y = circlePoint1Y,
            circlePoint2X = circlePoint2X,
            circlePoint2Y = circlePoint2Y,
            circlePoint3X = circlePoint3X,
            circlePoint3Y = circlePoint3Y,
            guessX = guessX,
            guessY = guessY,
            searchStartValue = searchStartValue,
            searchEndValue = searchEndValue,
            searchSelectionMode = searchSelectionMode,
            searchRadius = searchRadius,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            nDivision = nDivision,
            angleValue = angleValue,
            useRadians = useRadians,
            axisStartX = axisStartX,
            axisStartY = axisStartY,
            axisEndX = axisEndX,
            axisEndY = axisEndY,
            measurementDisplayMode = measurementDisplayMode,
            gridVisible = gridVisible,
            axisVisible = axisVisible,
        )
    }

    fun applyDraft(draft: MathEditorDraft) {
        operation = draft.operation
        creationLabel = draft.creationLabel
        expression = draft.expression
        variableName = draft.variableName
        pointMode = draft.pointMode
        lineMode = draft.lineMode
        circleMode = draft.circleMode
        pointConstraintWidgetId = draft.pointConstraintWidgetId
        pointConstraintLineIndex = draft.pointConstraintLineIndex
        dependencyGroupId = draft.dependencyGroupId
        pointX = draft.pointX
        pointY = draft.pointY
        lineStartX = draft.lineStartX
        lineStartY = draft.lineStartY
        lineEndX = draft.lineEndX
        lineEndY = draft.lineEndY
        lineAngleDegrees = draft.lineAngleDegrees
        lineLengthInput = draft.lineLengthInput
        circleCenterX = draft.circleCenterX
        circleCenterY = draft.circleCenterY
        circleRadius = draft.circleRadius
        circleRadiusPointX = draft.circleRadiusPointX
        circleRadiusPointY = draft.circleRadiusPointY
        circlePoint1X = draft.circlePoint1X
        circlePoint1Y = draft.circlePoint1Y
        circlePoint2X = draft.circlePoint2X
        circlePoint2Y = draft.circlePoint2Y
        circlePoint3X = draft.circlePoint3X
        circlePoint3Y = draft.circlePoint3Y
        guessX = draft.guessX
        guessY = draft.guessY
        searchStartValue = draft.searchStartValue
        searchEndValue = draft.searchEndValue
        searchSelectionMode = draft.searchSelectionMode
        searchRadius = draft.searchRadius
        frameWidth = draft.frameWidth
        frameHeight = draft.frameHeight
        nDivision = draft.nDivision
        angleValue = draft.angleValue
        useRadians = draft.useRadians
        axisStartX = draft.axisStartX
        axisStartY = draft.axisStartY
        axisEndX = draft.axisEndX
        axisEndY = draft.axisEndY
        measurementDisplayMode = draft.measurementDisplayMode
        gridVisible = draft.gridVisible
        axisVisible = draft.axisVisible
    }

    fun emitRequest() {
        val nextRequest = buildRequest()
        onRequestChange(nextRequest)
        onDraftChange(buildDraft(nextRequest))
    }

    val currentRequest = buildRequest()
    val selectionHint = remember(currentRequest, widgets) { currentRequest.selectionHint(widgets) }
    val previewWidgets = remember(currentRequest, widgets, pageIndex) { buildMathWidgetsFromRequest(currentRequest, widgets, pageIndex = pageIndex) }
    val canPreview = previewWidgets.isNotEmpty()
    val canCreate = canPreview && !(
        currentRequest.operation == MathEditorOperation.POINT &&
            currentRequest.pointMode == MathPointDefinitionMode.INTERSECTION &&
            currentRequest.point == null
    )

    LaunchedEffect(request, retainedDraft) {
        if (retainedDraft != null) {
            if (retainedDraft != buildDraft()) {
                applyDraft(retainedDraft)
            }
        } else if (request != currentRequest) {
            val requestDraft = MathEditorDraft.fromRequest(request)
            applyDraft(
                requestDraft.copy(
                    request = request.copy(dependencyGroupId = dependencyGroupId),
                    dependencyGroupId = dependencyGroupId,
                )
            )
        }
    }
    val pointPlacementOperations = listOf(
        MathEditorOperation.POINT,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX,
        MathEditorOperation.MIDPOINT
    )
    val searchOperations = setOf(
        MathEditorOperation.INTERSECTION,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX
    )
    val menuOperations = pointPlacementOperations
    val selectedWidget = currentRequest.selectedWidgetIndex?.let { widgets.getOrNull(it) }
    val selectedLinePointWidgets = currentRequest.selectedWidgetIds.take(2).map { widgetId ->
        widgets.firstOrNull { it.id == widgetId }
    }
    val selectedLinePoints = selectedLinePointWidgets.mapNotNull { it.firstPointDocumentOrNull() }
    val selectedLineLength = if (currentRequest.lineMode == MathLineDefinitionMode.ANGLE) {
        currentRequest.lineStart?.let { start -> currentRequest.lineEnd?.let { end -> distance(start, end) } }
    } else {
        selectedLinePoints.takeIf { it.size == 2 }?.let { points ->
            distance(points[0], points[1])
        }
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 8.dp,
        shadowElevation = 14.dp,
        modifier = modifier
            .padding(12.dp)
            .widthIn(min = 260.dp, max = 380.dp)
            .heightIn(max = 560.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("显示", style = MaterialTheme.typography.labelLarge)
            ModeRow(
                current = measurementDisplayMode,
                labels = listOf(
                    MathMeasurementDisplayMode.ALWAYS_ON to "常驻",
                    MathMeasurementDisplayMode.HOVER_TAP_ONLY to "悬浮",
                    MathMeasurementDisplayMode.OFF to "隐藏"
                ),
                onSelect = {
                    measurementDisplayMode = it
                    emitRequest()
                }
            )
            Text(
                text = when (operation) {
                    MathEditorOperation.LINE -> "常驻显示长度；悬浮只在选中或预览时显示；隐藏永不显示长度。"
                    MathEditorOperation.CIRCLE -> "常驻显示半径；悬浮只在选中或预览时显示；隐藏永不显示半径。"
                    MathEditorOperation.FUNCTION -> "常驻显示函数方程；悬浮只在选中或预览时显示；隐藏永不显示方程。"
                    else -> "常驻显示点坐标括号；悬浮只在笔尖悬浮或点按预览时显示；隐藏永不显示坐标。"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(titleFor(operation), style = MaterialTheme.typography.titleMedium)
                Text(
                    text = selectionHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            if (operation != MathEditorOperation.LINE && operation != MathEditorOperation.CIRCLE && operation != MathEditorOperation.FUNCTION) {
                Text("工具", style = MaterialTheme.typography.labelLarge)
                BoxedOperationMenu(
                    operation = operation,
                    onOperationChange = {
                        operation = it
                        if (it in searchOperations) {
                            searchSelectionMode = MathSearchSelectionMode.START_BOUNDARY
                        }
                        emitRequest()
                    },
                    expanded = isOperationMenuExpanded,
                    onExpandedChange = { isOperationMenuExpanded = it },
                    operations = menuOperations
                )
            }

            if (selectedWidget != null && operation != MathEditorOperation.LINE && operation != MathEditorOperation.CIRCLE && operation != MathEditorOperation.FUNCTION) {
                HorizontalDivider()
                Text("已选对象", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = definitionSummary(selectedWidget),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = selectedWidget.label.orEmpty(),
                    onValueChange = { newValue -> onRenameSelectedWidget?.invoke(newValue.trim().ifBlank { null }) },
                    label = { Text("名称") },
                    singleLine = true,
                    enabled = onRenameSelectedWidget != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.POINT) {
                Text(
                    text = "点默认按坐标放置；整点会取整数坐标；交点会以笔尖位置为中心寻找最近交点。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (pointConstraintWidgetId != null) {
                    Text(
                        text = "当前点会继续约束在选中的直线上。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                ModeRow(
                    current = pointMode,
                    labels = listOf(
                        MathPointDefinitionMode.COORDINATE to "坐标",
                        MathPointDefinitionMode.INTEGER to "整点",
                        MathPointDefinitionMode.INTERSECTION to "交点"
                    ),
                    onSelect = {
                        pointMode = it
                        if (it == MathPointDefinitionMode.INTERSECTION) {
                            pointX = ""
                            pointY = ""
                            guessX = ""
                            guessY = ""
                            pointConstraintWidgetId = null
                            pointConstraintLineIndex = null
                        }
                        emitRequest()
                    }
                )
                OutlinedTextField(
                    value = pointX,
                    onValueChange = {
                        pointX = it
                        emitRequest()
                    },
                    label = { Text("X") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pointY,
                    onValueChange = {
                        pointY = it
                        emitRequest()
                    },
                    label = { Text("Y") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.LINE) {
                Text(
                    text = "依次点选两个已经放置的点。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ModeRow(
                    current = lineMode,
                    labels = listOf(
                        MathLineDefinitionMode.SEGMENT to "线段",
                        MathLineDefinitionMode.RAY to "射线",
                        MathLineDefinitionMode.LINE to "直线",
                        MathLineDefinitionMode.ANGLE to "角度"
                    ),
                    onSelect = {
                        lineMode = it
                        if (it != MathLineDefinitionMode.ANGLE) {
                            lineAngleDegrees = ""
                            lineLengthInput = ""
                        }
                        emitRequest()
                    }
                )
                Text(
                    text = "已选对象 1：${pointSelectionSummary(selectedLinePointWidgets.getOrNull(0))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "已选对象 2：${pointSelectionSummary(selectedLinePointWidgets.getOrNull(1))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "长度：${selectedLineLength?.let { formatLength(it) } ?: "选择两个点后显示"}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (lineMode == MathLineDefinitionMode.ANGLE) {
                    OutlinedTextField(
                        value = lineAngleDegrees,
                        onValueChange = {
                            lineAngleDegrees = it
                            emitRequest()
                        },
                        label = { Text("角度") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lineLengthInput,
                        onValueChange = {
                            lineLengthInput = it
                            emitRequest()
                        },
                        label = { Text("长度") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = creationLabel,
                    onValueChange = {
                        creationLabel = it
                        emitRequest()
                    },
                    label = { Text("名称") },
                    singleLine = true,
                    enabled = selectedLinePoints.size == 2 || (lineMode == MathLineDefinitionMode.ANGLE && lineEndX.isNotBlank() && lineEndY.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.CIRCLE) {
                Text(
                    text = "半径模式先点选已放置点作为圆心，再点空白处或其他点确定半径；三点模式依次点选三个圆上点。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ModeRow(
                    current = circleMode,
                    labels = listOf(
                        MathCircleDefinitionMode.RADIUS to "半径",
                        MathCircleDefinitionMode.THREE_POINT to "三点"
                    ),
                    onSelect = {
                        circleMode = it
                        emitRequest()
                    }
                )
                if (circleMode == MathCircleDefinitionMode.RADIUS) {
                    OutlinedTextField(
                        value = circleRadius,
                        onValueChange = {
                            circleRadius = it
                            circleRadiusPointX = ""
                            circleRadiusPointY = ""
                            emitRequest()
                        },
                        label = { Text("半径值") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (operation == MathEditorOperation.NEW_PAGE) {
                OutlinedTextField(
                    value = frameWidth,
                    onValueChange = {
                        frameWidth = it
                        emitRequest()
                    },
                    label = { Text("宽度") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = frameHeight,
                    onValueChange = {
                        frameHeight = it
                        emitRequest()
                    },
                    label = { Text("高度") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = gridVisible, onCheckedChange = {
                        gridVisible = it
                        emitRequest()
                    })
                    Text("网格")
                    Spacer(modifier = Modifier.width(12.dp))
                    Checkbox(checked = axisVisible, onCheckedChange = {
                        axisVisible = it
                        emitRequest()
                    })
                    Text("坐标轴")
                }
            }

            if (operation == MathEditorOperation.FUNCTION) {
                Text(
                    text = "函数直接绘制在坐标系上。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LatexFormulaPreview(expression)
                OutlinedTextField(
                    value = expression,
                    onValueChange = {
                        expression = it
                        emitRequest()
                    },
                    label = { Text("LaTeX / 方程") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = variableName,
                    onValueChange = {
                        variableName = it
                        emitRequest()
                    },
                    label = { Text("变量名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val isSequentialSearchOperation = operation in setOf(
                MathEditorOperation.ZERO,
                MathEditorOperation.EXTREMUM_MIN,
                MathEditorOperation.EXTREMUM_MAX
            )

            if (operation in setOf(
                    MathEditorOperation.INTERSECTION,
                    MathEditorOperation.ZERO,
                    MathEditorOperation.EXTREMUM_MIN,
                    MathEditorOperation.EXTREMUM_MAX,
                    MathEditorOperation.PARALLEL,
                    MathEditorOperation.PERPENDICULAR,
                    MathEditorOperation.PERPENDICULAR_BISECTOR,
                    MathEditorOperation.EXTEND_LINE,
                    MathEditorOperation.TANGENT,
                    MathEditorOperation.ANGLE_BISECTOR,
                    MathEditorOperation.ROTATE,
                    MathEditorOperation.MIRROR_CENTER,
                    MathEditorOperation.MIRROR_AXIS
                )) {
                Text(
                    text = if (isSequentialSearchOperation) {
                        "依次选择图元、左边界、右边界，再放猜测点。"
                    } else {
                        "先输入边界和猜测点，再在画布上确认。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isSequentialSearchOperation) {
                    ModeRow(
                        current = searchSelectionMode,
                        labels = listOf(
                            MathSearchSelectionMode.START_BOUNDARY to "左边界",
                            MathSearchSelectionMode.END_BOUNDARY to "右边界",
                            MathSearchSelectionMode.GUESS to "猜测点"
                        ),
                        onSelect = {
                            searchSelectionMode = it
                            emitRequest()
                        }
                    )
                }
                OutlinedTextField(
                    value = searchStartValue,
                    onValueChange = {
                        searchStartValue = it.filter { ch -> ch.isDigit() || ch == '.' || ch == '-' }
                        emitRequest()
                    },
                    label = { Text("左边界 / 起始值") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = searchEndValue,
                    onValueChange = {
                        searchEndValue = it.filter { ch -> ch.isDigit() || ch == '.' || ch == '-' }
                        emitRequest()
                    },
                    label = { Text("右边界 / 结束值") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = guessX,
                    onValueChange = {
                        guessX = it
                        emitRequest()
                    },
                    label = { Text("猜测 X") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = guessY,
                    onValueChange = {
                        guessY = it
                        emitRequest()
                    },
                    label = { Text("猜测 Y") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.ROTATE) {
                OutlinedTextField(
                    value = angleValue,
                    onValueChange = {
                        angleValue = it
                        emitRequest()
                    },
                    label = { Text("角度") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = useRadians, onCheckedChange = {
                        useRadians = it
                        emitRequest()
                    })
                    Text("弧度制")
                }
            }

            if (operation == MathEditorOperation.MIRROR_AXIS) {
                OutlinedTextField(
                    value = axisStartX,
                    onValueChange = {
                        axisStartX = it
                        emitRequest()
                    },
                    label = { Text("轴起点 X") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisStartY,
                    onValueChange = {
                        axisStartY = it
                        emitRequest()
                    },
                    label = { Text("轴起点 Y") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisEndX,
                    onValueChange = {
                        axisEndX = it
                        emitRequest()
                    },
                    label = { Text("轴终点 X") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisEndY,
                    onValueChange = {
                        axisEndY = it
                        emitRequest()
                    },
                    label = { Text("轴终点 Y") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (!canCreate) {
                Text(
                    text = "当前配置还不能生成图元。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelSmall
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = {
                    onDraftChange(null)
                    onDismiss()
                }) {
                    Text("取消")
                }
                Button(
                    onClick = {
                        if (canCreate) {
                            onCreateWidgets(previewWidgets)
                        }
                        onDraftChange(null)
                        onDismiss()
                    },
                    enabled = canCreate
                ) {
                    Text("放入页面")
                }
            }
        }
    }
}

data class MathFunctionSettingsDraft(
    val expressionText: String,
    val variableText: String,
    val displayMode: MathMeasurementDisplayMode,
) {
    companion object {
        fun fromWidget(widget: MathWidget, graph: GeoObject.FunctionGraph): MathFunctionSettingsDraft =
            MathFunctionSettingsDraft(
                widget.dependency?.expression ?: graph.expression,
                (widget.dependency?.variableName ?: graph.variableName).ifBlank { "x" },
                widget.measurementDisplayMode,
            )
    }
}

@Composable
fun MathFunctionSettingsDialog(
    visible: Boolean,
    widget: MathWidget?,
    onPreviewChange: (MathWidget?) -> Unit,
    onDraftChange: (MathWidget?) -> Unit = {},
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (MathWidget) -> Unit,
    modifier: Modifier = Modifier,
    retainedDraft: MathFunctionSettingsDraft? = null,
    onDraftStateChange: (MathFunctionSettingsDraft?) -> Unit = {},
) {
    if (!visible || widget == null) {
        LaunchedEffect(visible, widget) {
            onPreviewChange(null)
        }
        return
    }

    val graph = widget.firstFunctionGraphOrNull() ?: return
    val initialDraft = retainedDraft ?: MathFunctionSettingsDraft.fromWidget(widget, graph)
    var displayMode by remember(widget.id) { mutableStateOf(initialDraft.displayMode) }
    var expressionText by remember(widget.id) { mutableStateOf(initialDraft.expressionText) }
    var variableText by remember(widget.id) { mutableStateOf(initialDraft.variableText) }

    fun currentDraft() = MathFunctionSettingsDraft(expressionText, variableText, displayMode)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                expressionText = draft.expressionText
                variableText = draft.variableText
            }
        }
    }

    val parsedGraph = parseGraphInput(expressionText, variableText.ifBlank { "x" })
    val normalizedExpression = normalizeMathExpression(parsedGraph.expression, parsedGraph.variableName)
    val hasValidFunction = buildExpression(normalizedExpression, parsedGraph.variableName) != null
    val updatedGraph = graph.copy(
        expression = parsedGraph.expression,
        variableName = parsedGraph.variableName,
        orientation = parsedGraph.orientation
    )
    val updatedWidget = widget
        .withFunctionGraph(updatedGraph)
        .copy(
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                expression = expressionText,
                variableName = variableText.ifBlank { "x" },
                measurementDisplayMode = displayMode
            )
        )
    val isDirty = hasValidFunction && updatedWidget != widget

    LaunchedEffect(updatedWidget, isDirty) {
        onDraftChange(updatedWidget)
        onDraftStateChange(currentDraft())
        onPreviewChange(if (isDirty) updatedWidget.asPreview() else null)
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 8.dp,
        shadowElevation = 14.dp,
        modifier = modifier
            .padding(12.dp)
            .widthIn(min = 260.dp, max = 380.dp)
            .heightIn(max = 520.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("函数设置", style = MaterialTheme.typography.titleMedium)

            Text("显示标签", style = MaterialTheme.typography.labelLarge)
            ModeRow(
                current = displayMode,
                labels = listOf(
                    MathMeasurementDisplayMode.ALWAYS_ON to "常驻",
                    MathMeasurementDisplayMode.HOVER_TAP_ONLY to "悬浮",
                    MathMeasurementDisplayMode.OFF to "隐藏"
                ),
                onSelect = {
                    displayMode = it
                    onDraftStateChange(currentDraft())
                }
            )

            LatexFormulaPreview(expressionText)
            OutlinedTextField(
                value = expressionText,
                onValueChange = {
                    expressionText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("LaTeX / 方程") },
                singleLine = false,
                isError = !hasValidFunction,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = variableText,
                onValueChange = {
                    variableText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("变量名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = {
                    onDraftStateChange(null)
                    onDraftChange(null)
                    onPreviewChange(null)
                    onDelete()
                }) {
                    Text("删除")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        onDraftStateChange(null)
                        onDraftChange(null)
                        onPreviewChange(null)
                        onDismiss()
                    }) {
                        Text("取消")
                    }
                    Button(
                        enabled = isDirty,
                        onClick = {
                            onDraftStateChange(null)
                            onDraftChange(null)
                            onPreviewChange(null)
                            onConfirm(updatedWidget)
                        }
                    ) {
                        Text("确认修改")
                    }
                }
            }
        }
    }
}



@Composable
private fun <T> ModeRow(
    current: T,
    labels: List<Pair<T, String>>,
    onSelect: (T) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        labels.forEach { (value, label) ->
            TextButton(onClick = { onSelect(value) }) {
                Text(if (value == current) "[$label]" else label)
            }
        }
    }
}

@Composable
private fun BoxedOperationMenu(
    operation: MathEditorOperation,
    onOperationChange: (MathEditorOperation) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    operations: List<MathEditorOperation>
) {
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { onExpandedChange(true) }) {
            Text(operationLabel(operation))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            operations.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(operationLabel(entry)) },
                    onClick = {
                        onOperationChange(entry)
                        onExpandedChange(false)
                    }
                )
            }
        }
    }
}

private fun definitionSummary(widget: MathWidget): String {
    val dependency = widget.dependency ?: return "直接图元"
    return when (dependency.operation) {
        MathEditorOperation.POINT -> {
            when (dependency.pointMode) {
                MathPointDefinitionMode.COORDINATE -> if (dependency.pointConstraintWidgetId != null) {
                    "点: (${dependency.pointX ?: 0f}, ${dependency.pointY ?: 0f}), 约束于直线"
                } else {
                    "点: (${dependency.pointX ?: 0f}, ${dependency.pointY ?: 0f})"
                }
                MathPointDefinitionMode.INTEGER -> if (dependency.pointConstraintWidgetId != null) {
                    "整点: (${dependency.pointX ?: 0f}, ${dependency.pointY ?: 0f}), 约束于直线"
                } else {
                    "整点: (${dependency.pointX ?: 0f}, ${dependency.pointY ?: 0f})"
                }
                MathPointDefinitionMode.INTERSECTION -> "交点定义"
                MathPointDefinitionMode.EXTREMUM_MIN -> "极小值定义"
                MathPointDefinitionMode.EXTREMUM_MAX -> "极大值定义"
            }
        }
        MathEditorOperation.LINE -> {
            val kind = when (dependency.lineMode) {
                MathLineDefinitionMode.SEGMENT -> "线段"
                MathLineDefinitionMode.RAY -> "射线"
                MathLineDefinitionMode.LINE -> "直线"
                MathLineDefinitionMode.ANGLE -> "角度线段"
            }
            "$kind: (${dependency.lineStartX ?: 0f}, ${dependency.lineStartY ?: 0f}) -> (${dependency.lineEndX ?: 0f}, ${dependency.lineEndY ?: 0f})"
        }
        MathEditorOperation.CIRCLE -> {
            when (dependency.circleMode) {
                MathCircleDefinitionMode.RADIUS -> "圆: 圆心(${dependency.circleCenterX ?: 0f}, ${dependency.circleCenterY ?: 0f}), 半径${dependency.circleRadius ?: 0f}"
                MathCircleDefinitionMode.THREE_POINT -> "圆: 三点定义"
            }
        }
        MathEditorOperation.FUNCTION -> "函数: ${dependency.expression}"
        MathEditorOperation.INTERSECTION -> "交点: 计算定义"
        MathEditorOperation.ZERO -> "零点: 计算定义"
        MathEditorOperation.EXTREMUM_MIN -> "极小值: 计算定义"
        MathEditorOperation.EXTREMUM_MAX -> "极大值: 计算定义"
        MathEditorOperation.MIDPOINT -> "中点: 计算定义"
        MathEditorOperation.N_DIVISION -> "n 等分点: 计算定义"
        MathEditorOperation.PARALLEL -> "平行线: 计算定义"
        MathEditorOperation.PERPENDICULAR -> "垂线: 计算定义"
        MathEditorOperation.PERPENDICULAR_BISECTOR -> "中垂线: 计算定义"
        MathEditorOperation.EXTEND_LINE -> "延长线: 计算定义"
        MathEditorOperation.TANGENT -> "切线: 计算定义"
        MathEditorOperation.ANGLE_BISECTOR -> "角平分线: 计算定义"
        MathEditorOperation.ROTATE -> "旋转: 变换定义"
        MathEditorOperation.MIRROR_CENTER -> "中心对称: 变换定义"
        MathEditorOperation.MIRROR_AXIS -> "轴对称: 变换定义"
        MathEditorOperation.NEW_PAGE -> "新页面"
    }
}

private fun titleFor(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> "新页面"
        MathEditorOperation.POINT -> "添加点"
        MathEditorOperation.LINE -> "添加线段"
        MathEditorOperation.CIRCLE -> "添加圆"
        MathEditorOperation.FUNCTION -> "函数 / 方程"
        MathEditorOperation.INTERSECTION -> "交点"
        MathEditorOperation.ZERO -> "零点"
        MathEditorOperation.EXTREMUM_MIN -> "极小值"
        MathEditorOperation.EXTREMUM_MAX -> "极大值"
        MathEditorOperation.MIDPOINT -> "中点"
        MathEditorOperation.N_DIVISION -> "n 等分点"
        MathEditorOperation.PARALLEL -> "平行线"
        MathEditorOperation.PERPENDICULAR -> "垂线"
        MathEditorOperation.PERPENDICULAR_BISECTOR -> "中垂线"
        MathEditorOperation.EXTEND_LINE -> "延长线"
        MathEditorOperation.TANGENT -> "切线"
        MathEditorOperation.ANGLE_BISECTOR -> "角平分线"
        MathEditorOperation.ROTATE -> "旋转"
        MathEditorOperation.MIRROR_CENTER -> "中心对称"
        MathEditorOperation.MIRROR_AXIS -> "轴对称"
    }
}

private fun operationLabel(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> "新页面"
        MathEditorOperation.POINT -> "点"
        MathEditorOperation.LINE -> "线段"
        MathEditorOperation.CIRCLE -> "圆"
        MathEditorOperation.FUNCTION -> "函数 / 方程"
        MathEditorOperation.INTERSECTION -> "交点"
        MathEditorOperation.ZERO -> "零点"
        MathEditorOperation.EXTREMUM_MIN -> "极小值"
        MathEditorOperation.EXTREMUM_MAX -> "极大值"
        MathEditorOperation.MIDPOINT -> "中点"
        MathEditorOperation.N_DIVISION -> "n 等分点"
        MathEditorOperation.PARALLEL -> "平行线"
        MathEditorOperation.PERPENDICULAR -> "垂线"
        MathEditorOperation.PERPENDICULAR_BISECTOR -> "中垂线"
        MathEditorOperation.EXTEND_LINE -> "延长线"
        MathEditorOperation.TANGENT -> "切线"
        MathEditorOperation.ANGLE_BISECTOR -> "角平分线"
        MathEditorOperation.ROTATE -> "旋转"
        MathEditorOperation.MIRROR_CENTER -> "中心对称"
        MathEditorOperation.MIRROR_AXIS -> "轴对称"
    }
}

private fun pointSelectionSummary(widget: MathWidget?): String {
    val pointObject = widget?.geoObjects?.firstOrNull { it is GeoObject.Point } as? GeoObject.Point
    val point = widget.firstPointDocumentOrNull() ?: return "未选择"
    val label = widget?.label?.takeIf { it.isNotBlank() }
        ?: pointObject?.label?.takeIf { it.isNotBlank() }
        ?: "点"
    return "$label (${formatLength(point.x)}, ${formatLength(point.y)})"
}

private fun MathWidget?.firstPointDocumentOrNull(): Offset? {
    val point = this?.geoObjects?.firstOrNull { it is GeoObject.Point } as? GeoObject.Point ?: return null
    return contentToDocument(Offset(point.x, point.y))
}

private fun MathWidget.firstFunctionGraphOrNull(): GeoObject.FunctionGraph? {
    return geoObjects.firstOrNull { it is GeoObject.FunctionGraph } as? GeoObject.FunctionGraph
}

private fun MathWidget.withFunctionGraph(graph: GeoObject.FunctionGraph): MathWidget {
    val graphIndex = geoObjects.indexOfFirst { it is GeoObject.FunctionGraph }
    if (graphIndex < 0) {
        return this
    }
    val updatedObjects = geoObjects.toMutableList()
    updatedObjects[graphIndex] = graph
    return copy(geoObjects = updatedObjects)
}

private fun formatLength(value: Float): String {
    val normalized = if (kotlin.math.abs(value) < 0.0005f) 0f else value
    return "%1$.2f".format(normalized).trimEnd('0').trimEnd('.')
}
