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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot

@Composable
internal fun MathNumericSupportingText(text: String, positive: Boolean = false, coordinate: Boolean = false) {
    if (text.isBlank()) return
    val value = when {
        coordinate -> parseMathCoordinate(text)
        positive -> parseMathNumericValue(text, 0.0..MAX_MATH_DOCUMENT_COORDINATE)
        else -> parseMathNumericValue(text)
    }
    if (value == null || (positive && value.doubleValue <= 0.0)) {
        Text(stringResource(R.string.math_invalid_numeric_expression))
    } else {
        Text(stringResource(R.string.math_value_result, MathNumberFormatter.format(value.doubleValue, MAX_MATH_DECIMAL_PLACES)))
    }
}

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
    val colorArgb: Int = android.graphics.Color.BLACK,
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
                pointX = request.point?.x?.let(::editableMathDouble).orEmpty(),
                pointY = request.point?.y?.let(::editableMathDouble).orEmpty(),
                lineStartX = request.lineStart?.x?.let(::editableMathDouble).orEmpty(),
                lineStartY = request.lineStart?.y?.let(::editableMathDouble).orEmpty(),
                lineEndX = request.lineEnd?.x?.let(::editableMathDouble).orEmpty(),
                lineEndY = request.lineEnd?.y?.let(::editableMathDouble).orEmpty(),
                lineAngleDegrees = request.lineAngleDegrees?.let(::editableMathDouble).orEmpty(),
                lineLengthInput = request.lineLength?.let(::editableMathDouble).orEmpty(),
                circleCenterX = request.circleCenter?.x?.let(::editableMathDouble).orEmpty(),
                circleCenterY = request.circleCenter?.y?.let(::editableMathDouble).orEmpty(),
                circleRadius = request.circleRadius?.let(::editableMathDouble).orEmpty(),
                circleRadiusPointX = request.circleRadiusPoint?.x?.let(::editableMathDouble).orEmpty(),
                circleRadiusPointY = request.circleRadiusPoint?.y?.let(::editableMathDouble).orEmpty(),
                circlePoint1X = request.circlePoint1?.x?.let(::editableMathDouble).orEmpty(),
                circlePoint1Y = request.circlePoint1?.y?.let(::editableMathDouble).orEmpty(),
                circlePoint2X = request.circlePoint2?.x?.let(::editableMathDouble).orEmpty(),
                circlePoint2Y = request.circlePoint2?.y?.let(::editableMathDouble).orEmpty(),
                circlePoint3X = request.circlePoint3?.x?.let(::editableMathDouble).orEmpty(),
                circlePoint3Y = request.circlePoint3?.y?.let(::editableMathDouble).orEmpty(),
                guessX = request.guess?.x?.let(::editableMathDouble).orEmpty(),
                guessY = request.guess?.y?.let(::editableMathDouble).orEmpty(),
                searchStartValue = request.searchStartValue?.let(::editableMathDouble).orEmpty(),
                searchEndValue = request.searchEndValue?.let(::editableMathDouble).orEmpty(),
                searchSelectionMode = request.searchSelectionMode,
                searchRadius = editableMathDouble(request.searchRadius),
                frameWidth = editableMathDouble(request.frameWidthPx),
                frameHeight = editableMathDouble(request.frameHeightPx),
                nDivision = request.n.toString(),
                angleValue = editableMathDouble(request.angle),
                useRadians = request.useRadians,
                axisStartX = request.axisStart?.x?.let(::editableMathDouble).orEmpty(),
                axisStartY = request.axisStart?.y?.let(::editableMathDouble).orEmpty(),
                axisEndX = request.axisEnd?.x?.let(::editableMathDouble).orEmpty(),
                axisEndY = request.axisEnd?.y?.let(::editableMathDouble).orEmpty(),
                measurementDisplayMode = request.measurementDisplayMode,
                gridVisible = request.gridVisible,
                axisVisible = request.axisVisible,
                colorArgb = request.colorArgb,
            )
        }
    }
}

internal fun MathEditorDraft.hasValidNumericInputs(): Boolean {
    fun optionalCoordinate(value: String) = value.isBlank() || parseMathCoordinate(value) != null
    fun optionalScalar(value: String) = value.isBlank() || parseMathNumericValue(value) != null
    fun optionalPositive(value: String) = value.isBlank() ||
        (parseMathNumericValue(value, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) > 0.0
    fun requiredPositive(value: String) = value.isNotBlank() && optionalPositive(value)
    fun optionalPoint(x: String, y: String) = if (x.isBlank() && y.isBlank()) {
        true
    } else {
        x.isNotBlank() && y.isNotBlank() && parseMathCoordinate(x) != null && parseMathCoordinate(y) != null
    }
    fun requiredPoint(x: String, y: String) =
        x.isNotBlank() && y.isNotBlank() && parseMathCoordinate(x) != null && parseMathCoordinate(y) != null
    fun optionalRange(start: String, end: String) = if (start.isBlank() && end.isBlank()) {
        true
    } else {
        start.isNotBlank() && end.isNotBlank() && parseMathCoordinate(start) != null && parseMathCoordinate(end) != null
    }
    fun searchInputs() = optionalPoint(guessX, guessY) && optionalRange(searchStartValue, searchEndValue)

    return when (operation) {
        MathEditorOperation.NEW_PAGE -> requiredPositive(frameWidth) && requiredPositive(frameHeight)
        MathEditorOperation.POINT -> when (pointMode) {
            MathPointDefinitionMode.COORDINATE,
            MathPointDefinitionMode.INTEGER -> requiredPoint(pointX, pointY)
            MathPointDefinitionMode.INTERSECTION,
            MathPointDefinitionMode.EXTREMUM_MIN,
            MathPointDefinitionMode.EXTREMUM_MAX -> searchInputs()
        }
        MathEditorOperation.LINE -> optionalPoint(lineStartX, lineStartY) &&
            optionalPoint(lineEndX, lineEndY) &&
            (lineMode != MathLineDefinitionMode.ANGLE ||
                (optionalScalar(lineAngleDegrees) && optionalPositive(lineLengthInput)))
        MathEditorOperation.CIRCLE -> when (circleMode) {
            MathCircleDefinitionMode.RADIUS -> optionalPoint(circleCenterX, circleCenterY) &&
                optionalPoint(circleRadiusPointX, circleRadiusPointY) && optionalPositive(circleRadius)
            MathCircleDefinitionMode.THREE_POINT -> optionalPoint(circlePoint1X, circlePoint1Y) &&
                optionalPoint(circlePoint2X, circlePoint2Y) && optionalPoint(circlePoint3X, circlePoint3Y)
        }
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
        MathEditorOperation.MIRROR_CENTER -> searchInputs()
        MathEditorOperation.N_DIVISION -> evaluateMathInteger(nDivision, minimum = 2) != null
        MathEditorOperation.ROTATE -> searchInputs() && optionalScalar(angleValue)
        MathEditorOperation.MIRROR_AXIS -> searchInputs() && optionalPoint(axisStartX, axisStartY) &&
            optionalPoint(axisEndX, axisEndY)
        MathEditorOperation.FUNCTION,
        MathEditorOperation.MIDPOINT -> true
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
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
    onColorSelected: (Int) -> Unit = {},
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
    var colorArgb by remember { mutableStateOf(initialDraft.colorArgb) }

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
            point = parseMathPoint(pointX, pointY),
            pointConstraintWidgetId = pointConstraintWidgetId,
            pointConstraintLineIndex = pointConstraintLineIndex,
            lineStart = parseMathPoint(lineStartX, lineStartY),
            lineEnd = parseMathPoint(lineEndX, lineEndY),
            lineAngleDegrees = parseMathNumericValue(lineAngleDegrees)?.doubleValue,
            lineLength = parseMathNumericValue(lineLengthInput, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 },
            circleCenter = parseMathPoint(circleCenterX, circleCenterY),
            circleRadius = parseMathNumericValue(circleRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 },
            circleRadiusPoint = parseMathPoint(circleRadiusPointX, circleRadiusPointY),
            circlePoint1 = parseMathPoint(circlePoint1X, circlePoint1Y),
            circlePoint2 = parseMathPoint(circlePoint2X, circlePoint2Y),
            circlePoint3 = parseMathPoint(circlePoint3X, circlePoint3Y),
            expression = expression,
            variableName = variableName.ifBlank { "x" },
            label = creationLabel.trim().ifBlank { null },
            frameWidthPx = parseMathNumericValue(frameWidth, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 640.0,
            frameHeightPx = parseMathNumericValue(frameHeight, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 420.0,
            guess = parseMathPoint(guessX, guessY),
            searchStartValue = parseMathCoordinate(searchStartValue)?.doubleValue,
            searchEndValue = parseMathCoordinate(searchEndValue)?.doubleValue,
            searchSelectionMode = searchSelectionMode,
            searchRadius = parseMathNumericValue(searchRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 250.0,
            n = evaluateMathInteger(nDivision, minimum = 2) ?: 2,
            angle = parseMathNumericValue(angleValue)?.doubleValue ?: 0.0,
            useRadians = useRadians,
            axisStart = parseMathPoint(axisStartX, axisStartY),
            axisEnd = parseMathPoint(axisEndX, axisEndY),
            selectedWidgetIndex = request.selectedWidgetIndex,
            selectedWidgetIds = request.selectedWidgetIds,
            measurementDisplayMode = measurementDisplayMode,
            gridVisible = gridVisible,
            axisVisible = axisVisible,
            colorArgb = colorArgb,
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
            colorArgb = colorArgb,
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
        colorArgb = draft.colorArgb
    }

    fun emitRequest() {
        val nextRequest = buildRequest()
        onRequestChange(nextRequest)
        onDraftChange(buildDraft(nextRequest))
    }

    val currentRequest = buildRequest()
    val allNumericExpressionsValid = buildDraft(currentRequest).hasValidNumericInputs()
    val selectionHint = selectionHintFor(currentRequest, widgets)
    val previewWidgets = remember(currentRequest, widgets, pageIndex) { buildMathWidgetsFromRequest(currentRequest, widgets, pageIndex = pageIndex) }
    val canPreview = previewWidgets.isNotEmpty()
    val canCreate = canPreview && allNumericExpressionsValid && !(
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
    val selectedLinePoints = selectedLinePointWidgets.mapNotNull { it?.firstPointDocumentMathPointOrNull() }
    val selectedLineLength = if (currentRequest.lineMode == MathLineDefinitionMode.ANGLE) {
        currentRequest.lineStart?.let { start -> currentRequest.lineEnd?.let(start::distanceTo) }
    } else {
        selectedLinePoints.takeIf { it.size == 2 }?.let { points ->
            points[0].distanceTo(points[1])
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
            Text(stringResource(R.string.math_display), style = MaterialTheme.typography.labelLarge)
            ModeRow(
                current = measurementDisplayMode,
                labels = listOf(
                    MathMeasurementDisplayMode.ALWAYS_ON to stringResource(R.string.math_display_always_on),
                    MathMeasurementDisplayMode.HOVER_TAP_ONLY to stringResource(R.string.math_display_hover_tap),
                    MathMeasurementDisplayMode.OFF to stringResource(R.string.math_display_off)
                ),
                onSelect = {
                    measurementDisplayMode = it
                    emitRequest()
                }
            )
            Text(
                text = when (operation) {
                    MathEditorOperation.LINE -> stringResource(R.string.math_display_line_description)
                    MathEditorOperation.CIRCLE -> stringResource(R.string.math_display_circle_description)
                    MathEditorOperation.FUNCTION -> stringResource(R.string.math_display_function_description)
                    else -> stringResource(R.string.math_display_point_description)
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

            if (operation != MathEditorOperation.NEW_PAGE) {
                MathElementColorPicker(
                    colorArgb = colorArgb,
                    onColorChange = {
                        colorArgb = it
                        onColorSelected(it)
                        emitRequest()
                    },
                    presets = colorPresets,
                )
                HorizontalDivider()
            }

            if (operation != MathEditorOperation.LINE && operation != MathEditorOperation.CIRCLE && operation != MathEditorOperation.FUNCTION) {
                Text(stringResource(R.string.math_tools), style = MaterialTheme.typography.labelLarge)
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
                Text(stringResource(R.string.math_selected_object), style = MaterialTheme.typography.labelLarge)
                Text(
                    text = definitionSummary(selectedWidget),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = selectedWidget.label.orEmpty(),
                    onValueChange = { newValue -> onRenameSelectedWidget?.invoke(newValue.trim().ifBlank { null }) },
                    label = { Text(stringResource(R.string.math_name)) },
                    singleLine = true,
                    enabled = onRenameSelectedWidget != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.POINT) {
                Text(
                    text = stringResource(R.string.math_point_instruction),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (pointConstraintWidgetId != null) {
                    Text(
                        text = stringResource(R.string.math_point_constraint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                ModeRow(
                    current = pointMode,
                    labels = listOf(
                        MathPointDefinitionMode.COORDINATE to stringResource(R.string.math_point_mode_coordinate),
                        MathPointDefinitionMode.INTEGER to stringResource(R.string.math_point_mode_integer),
                        MathPointDefinitionMode.INTERSECTION to stringResource(R.string.math_point_mode_intersection)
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
                    label = { Text(stringResource(R.string.math_x)) },
                    supportingText = { MathNumericSupportingText(pointX, coordinate = true) },
                    isError = pointX.isNotBlank() && parseMathCoordinate(pointX) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pointY,
                    onValueChange = {
                        pointY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_y)) },
                    supportingText = { MathNumericSupportingText(pointY, coordinate = true) },
                    isError = pointY.isNotBlank() && parseMathCoordinate(pointY) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.LINE) {
                Text(
                    text = stringResource(R.string.math_line_instruction),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ModeRow(
                    current = lineMode,
                    labels = listOf(
                        MathLineDefinitionMode.SEGMENT to stringResource(R.string.math_line_mode_segment),
                        MathLineDefinitionMode.RAY to stringResource(R.string.math_line_mode_ray),
                        MathLineDefinitionMode.LINE to stringResource(R.string.math_line_mode_line),
                        MathLineDefinitionMode.ANGLE to stringResource(R.string.math_line_mode_angle)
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
                    text = stringResource(
                        R.string.math_selected_object_slot,
                        1,
                        pointSelectionSummary(selectedLinePointWidgets.getOrNull(0))
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.math_selected_object_slot,
                        2,
                        pointSelectionSummary(selectedLinePointWidgets.getOrNull(1))
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.math_length_value,
                        selectedLineLength?.let(::formatLength)
                            ?: stringResource(R.string.math_length_requires_two_points)
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (lineMode == MathLineDefinitionMode.ANGLE) {
                    OutlinedTextField(
                        value = lineAngleDegrees,
                        onValueChange = {
                            lineAngleDegrees = it
                            emitRequest()
                        },
                        label = { Text(stringResource(R.string.math_angle)) },
                        supportingText = { MathNumericSupportingText(lineAngleDegrees) },
                        isError = lineAngleDegrees.isNotBlank() && parseMathNumericValue(lineAngleDegrees) == null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lineLengthInput,
                        onValueChange = {
                            lineLengthInput = it
                            emitRequest()
                        },
                        label = { Text(stringResource(R.string.math_length)) },
                        supportingText = { MathNumericSupportingText(lineLengthInput, positive = true) },
                        isError = lineLengthInput.isNotBlank() &&
                            (parseMathNumericValue(lineLengthInput, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0,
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
                    label = { Text(stringResource(R.string.math_name)) },
                    singleLine = true,
                    enabled = selectedLinePoints.size == 2 || (lineMode == MathLineDefinitionMode.ANGLE && lineEndX.isNotBlank() && lineEndY.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.CIRCLE) {
                Text(
                    text = stringResource(R.string.math_circle_instruction),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ModeRow(
                    current = circleMode,
                    labels = listOf(
                        MathCircleDefinitionMode.RADIUS to stringResource(R.string.math_circle_mode_radius),
                        MathCircleDefinitionMode.THREE_POINT to stringResource(R.string.math_circle_mode_three_point)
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
                        label = { Text(stringResource(R.string.math_radius_value)) },
                        supportingText = { MathNumericSupportingText(circleRadius, positive = true) },
                        isError = circleRadius.isNotBlank() &&
                            (parseMathNumericValue(circleRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0,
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
                    label = { Text(stringResource(R.string.math_width)) },
                    supportingText = { MathNumericSupportingText(frameWidth, positive = true) },
                    isError = (parseMathNumericValue(frameWidth, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = frameHeight,
                    onValueChange = {
                        frameHeight = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_height)) },
                    supportingText = { MathNumericSupportingText(frameHeight, positive = true) },
                    isError = (parseMathNumericValue(frameHeight, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = gridVisible, onCheckedChange = {
                        gridVisible = it
                        emitRequest()
                    })
                    Text(stringResource(R.string.math_grid))
                    Spacer(modifier = Modifier.width(12.dp))
                    Checkbox(checked = axisVisible, onCheckedChange = {
                        axisVisible = it
                        emitRequest()
                    })
                    Text(stringResource(R.string.math_axes))
                }
            }

            if (operation == MathEditorOperation.FUNCTION) {
                Text(
                    text = stringResource(R.string.math_function_instruction),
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
                    label = { Text(stringResource(R.string.math_latex_equation)) },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = variableName,
                    onValueChange = {
                        variableName = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_variable_name)) },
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
                        stringResource(R.string.math_search_sequential_instruction)
                    } else {
                        stringResource(R.string.math_search_instruction)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isSequentialSearchOperation) {
                    ModeRow(
                        current = searchSelectionMode,
                        labels = listOf(
                            MathSearchSelectionMode.START_BOUNDARY to stringResource(R.string.math_search_start_boundary),
                            MathSearchSelectionMode.END_BOUNDARY to stringResource(R.string.math_search_end_boundary),
                            MathSearchSelectionMode.GUESS to stringResource(R.string.math_search_guess)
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
                        searchStartValue = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_search_start_value)) },
                    supportingText = { MathNumericSupportingText(searchStartValue, coordinate = true) },
                    isError = searchStartValue.isNotBlank() && parseMathCoordinate(searchStartValue) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = searchEndValue,
                    onValueChange = {
                        searchEndValue = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_search_end_value)) },
                    supportingText = { MathNumericSupportingText(searchEndValue, coordinate = true) },
                    isError = searchEndValue.isNotBlank() && parseMathCoordinate(searchEndValue) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = guessX,
                    onValueChange = {
                        guessX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_guess_x)) },
                    supportingText = { MathNumericSupportingText(guessX, coordinate = true) },
                    isError = guessX.isNotBlank() && parseMathCoordinate(guessX) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = guessY,
                    onValueChange = {
                        guessY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_guess_y)) },
                    supportingText = { MathNumericSupportingText(guessY, coordinate = true) },
                    isError = guessY.isNotBlank() && parseMathCoordinate(guessY) == null,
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
                    label = { Text(stringResource(R.string.math_angle)) },
                    supportingText = { MathNumericSupportingText(angleValue) },
                    isError = angleValue.isNotBlank() && parseMathNumericValue(angleValue) == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = useRadians, onCheckedChange = {
                        useRadians = it
                        emitRequest()
                    })
                    Text(stringResource(R.string.math_use_radians))
                }
            }

            if (operation == MathEditorOperation.MIRROR_AXIS) {
                OutlinedTextField(
                    value = axisStartX,
                    onValueChange = {
                        axisStartX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_start_x)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisStartY,
                    onValueChange = {
                        axisStartY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_start_y)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisEndX,
                    onValueChange = {
                        axisEndX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_end_x)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = axisEndY,
                    onValueChange = {
                        axisEndY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_end_y)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (!canCreate) {
                Text(
                    text = stringResource(R.string.math_cannot_create),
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
                    Text(stringResource(R.string.math_cancel))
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
                    Text(stringResource(R.string.math_add_to_page))
                }
            }
        }
    }
}

data class MathFunctionSettingsDraft(
    val expressionText: String,
    val variableText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, graph: GeoObject.FunctionGraph): MathFunctionSettingsDraft =
            MathFunctionSettingsDraft(
                graph.rawInput ?: widget.dependency?.expression ?: graph.expression,
                (widget.dependency?.variableName ?: graph.variableName).ifBlank { "x" },
                widget.measurementDisplayMode,
                graph.color,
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
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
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
    var colorArgb by remember(widget.id) { mutableStateOf(initialDraft.colorArgb) }

    fun currentDraft() = MathFunctionSettingsDraft(expressionText, variableText, displayMode, colorArgb)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                expressionText = draft.expressionText
                variableText = draft.variableText
                colorArgb = draft.colorArgb
            }
        }
    }

    val parsedGraph = parseGraphInput(expressionText, variableText.ifBlank { "x" })
    val normalizedExpression = normalizeMathExpression(parsedGraph.expression, parsedGraph.variableName)
    val hasValidFunction = buildExpression(normalizedExpression, parsedGraph.variableName) != null
    val updatedGraph = graph.copy(
        rawInput = expressionText,
        expression = parsedGraph.expression,
        variableName = parsedGraph.variableName,
        orientation = parsedGraph.orientation,
        color = colorArgb,
    )
    val updatedWidget = widget
        .withFunctionGraph(updatedGraph)
        .copy(
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                expression = expressionText,
                variableName = variableText.ifBlank { "x" },
                measurementDisplayMode = displayMode,
                colorArgb = colorArgb,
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
            Text(stringResource(R.string.math_function_settings), style = MaterialTheme.typography.titleMedium)
            MathElementColorPicker(colorArgb, { colorArgb = it }, colorPresets)

            Text(stringResource(R.string.math_display_labels), style = MaterialTheme.typography.labelLarge)
            ModeRow(
                current = displayMode,
                labels = listOf(
                    MathMeasurementDisplayMode.ALWAYS_ON to stringResource(R.string.math_display_always_on),
                    MathMeasurementDisplayMode.HOVER_TAP_ONLY to stringResource(R.string.math_display_hover_tap),
                    MathMeasurementDisplayMode.OFF to stringResource(R.string.math_display_off)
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
                label = { Text(stringResource(R.string.math_latex_equation)) },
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
                label = { Text(stringResource(R.string.math_variable_name)) },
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
                    Text(stringResource(R.string.math_delete))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        onDraftStateChange(null)
                        onDraftChange(null)
                        onPreviewChange(null)
                        onDismiss()
                    }) {
                        Text(stringResource(R.string.math_cancel))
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
                        Text(stringResource(R.string.math_confirm_changes))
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

@Composable
private fun selectionHintFor(request: MathEditorRequest, widgets: List<MathWidget>): String {
    val selectedWidgets = request.selectedWidgetIds.mapNotNull { widgetId ->
        widgets.firstOrNull { it.id == widgetId }
    }
    val selectedLine = selectedWidgets.mapNotNull { it.firstLineSegmentOrNull() }.firstOrNull()
    val selectedSearchWidget = selectedWidgets.firstOrNull { widget ->
        widget.geoObjects.any {
            it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
        }
    }
    val searchStageHint = when {
        selectedSearchWidget == null -> stringResource(R.string.math_hint_search_no_object)
        request.searchSelectionMode == MathSearchSelectionMode.START_BOUNDARY -> stringResource(R.string.math_hint_search_start)
        request.searchSelectionMode == MathSearchSelectionMode.END_BOUNDARY -> stringResource(R.string.math_hint_search_end)
        request.guess == null -> stringResource(R.string.math_hint_search_guess)
        else -> stringResource(R.string.math_hint_search_ready)
    }

    return when (request.operation) {
        MathEditorOperation.NEW_PAGE -> stringResource(R.string.math_hint_new_page)
        MathEditorOperation.POINT -> when (request.pointMode) {
            MathPointDefinitionMode.COORDINATE -> stringResource(R.string.math_hint_point_coordinate)
            MathPointDefinitionMode.INTEGER -> stringResource(R.string.math_hint_point_integer)
            MathPointDefinitionMode.INTERSECTION -> if (request.point == null) {
                stringResource(R.string.math_hint_point_intersection_empty)
            } else {
                stringResource(R.string.math_hint_point_intersection_ready)
            }
            MathPointDefinitionMode.EXTREMUM_MIN,
            MathPointDefinitionMode.EXTREMUM_MAX -> if (selectedWidgets.isEmpty()) {
                stringResource(R.string.math_hint_function_missing)
            } else {
                stringResource(R.string.math_hint_function_ready)
            }
        }
        MathEditorOperation.LINE -> when (request.selectedWidgetIds.size) {
            0 -> stringResource(R.string.math_hint_line_first)
            1 -> stringResource(R.string.math_hint_line_second)
            else -> stringResource(R.string.math_hint_line_ready)
        }
        MathEditorOperation.CIRCLE -> when (request.circleMode) {
            MathCircleDefinitionMode.RADIUS -> when {
                request.circleCenter == null -> stringResource(R.string.math_hint_circle_center)
                request.circleRadiusPoint == null -> stringResource(R.string.math_hint_circle_radius_point)
                else -> stringResource(R.string.math_hint_circle_radius_ready)
            }
            MathCircleDefinitionMode.THREE_POINT -> when {
                request.circlePoint1 == null -> stringResource(R.string.math_hint_circle_three_point_first)
                request.circlePoint2 == null -> stringResource(R.string.math_hint_circle_three_point_second)
                request.circlePoint3 == null -> stringResource(R.string.math_hint_circle_three_point_third)
                else -> stringResource(R.string.math_hint_circle_three_point_ready)
            }
        }
        MathEditorOperation.FUNCTION -> stringResource(R.string.math_hint_function)
        MathEditorOperation.INTERSECTION,
        MathEditorOperation.ZERO,
        MathEditorOperation.EXTREMUM_MIN,
        MathEditorOperation.EXTREMUM_MAX -> searchStageHint
        MathEditorOperation.MIDPOINT -> stringResource(R.string.math_hint_midpoint)
        MathEditorOperation.N_DIVISION -> stringResource(R.string.math_hint_n_division)
        MathEditorOperation.PARALLEL,
        MathEditorOperation.PERPENDICULAR -> if (selectedLine == null) {
            stringResource(R.string.math_hint_reference_line_missing)
        } else {
            stringResource(R.string.math_hint_reference_line_through_point)
        }
        MathEditorOperation.PERPENDICULAR_BISECTOR -> if (selectedLine == null) {
            stringResource(R.string.math_hint_reference_line_missing)
        } else {
            stringResource(R.string.math_hint_reference_line_confirm)
        }
        MathEditorOperation.EXTEND_LINE -> if (selectedLine == null) {
            stringResource(R.string.math_hint_reference_line_missing)
        } else {
            stringResource(R.string.math_hint_reference_line_ready)
        }
        MathEditorOperation.TANGENT -> if (request.selectedWidgetIds.isEmpty()) {
            stringResource(R.string.math_hint_tangent_first)
        } else {
            stringResource(R.string.math_hint_tangent_second)
        }
        MathEditorOperation.ANGLE_BISECTOR -> stringResource(R.string.math_hint_angle_bisector)
        MathEditorOperation.ROTATE -> when {
            request.selectedWidgetIds.isEmpty() -> stringResource(R.string.math_hint_rotate_first)
            request.guess == null -> stringResource(R.string.math_hint_rotate_second)
            else -> stringResource(R.string.math_hint_rotate_ready)
        }
        MathEditorOperation.MIRROR_CENTER -> when {
            request.selectedWidgetIds.isEmpty() -> stringResource(R.string.math_hint_mirror_center_first)
            request.guess == null -> stringResource(R.string.math_hint_mirror_center_second)
            else -> stringResource(R.string.math_hint_mirror_center_ready)
        }
        MathEditorOperation.MIRROR_AXIS -> when {
            request.selectedWidgetIds.isEmpty() -> stringResource(R.string.math_hint_mirror_axis_first)
            request.axisStart == null -> stringResource(R.string.math_hint_mirror_axis_second)
            request.axisEnd == null -> stringResource(R.string.math_hint_mirror_axis_third)
            else -> stringResource(R.string.math_hint_mirror_axis_ready)
        }
    }
}

@Composable
private fun definitionSummary(widget: MathWidget): String {
    val dependency = widget.dependency ?: return stringResource(R.string.math_definition_direct)
    return when (dependency.operation) {
        MathEditorOperation.POINT -> {
            when (dependency.pointMode) {
                MathPointDefinitionMode.COORDINATE -> if (dependency.pointConstraintWidgetId != null) {
                    stringResource(
                        R.string.math_definition_point_constrained,
                        stringResource(R.string.math_operation_point),
                        (dependency.pointX ?: 0f).toString(),
                        (dependency.pointY ?: 0f).toString()
                    )
                } else {
                    stringResource(
                        R.string.math_definition_point,
                        stringResource(R.string.math_operation_point),
                        (dependency.pointX ?: 0f).toString(),
                        (dependency.pointY ?: 0f).toString()
                    )
                }
                MathPointDefinitionMode.INTEGER -> if (dependency.pointConstraintWidgetId != null) {
                    stringResource(
                        R.string.math_definition_point_constrained,
                        stringResource(R.string.math_point_mode_integer),
                        (dependency.pointX ?: 0f).toString(),
                        (dependency.pointY ?: 0f).toString()
                    )
                } else {
                    stringResource(
                        R.string.math_definition_point,
                        stringResource(R.string.math_point_mode_integer),
                        (dependency.pointX ?: 0f).toString(),
                        (dependency.pointY ?: 0f).toString()
                    )
                }
                MathPointDefinitionMode.INTERSECTION -> stringResource(R.string.math_definition_intersection)
                MathPointDefinitionMode.EXTREMUM_MIN -> stringResource(R.string.math_definition_minimum)
                MathPointDefinitionMode.EXTREMUM_MAX -> stringResource(R.string.math_definition_maximum)
            }
        }
        MathEditorOperation.LINE -> {
            val kind = when (dependency.lineMode) {
                MathLineDefinitionMode.SEGMENT -> stringResource(R.string.math_line_mode_segment)
                MathLineDefinitionMode.RAY -> stringResource(R.string.math_line_mode_ray)
                MathLineDefinitionMode.LINE -> stringResource(R.string.math_line_mode_line)
                MathLineDefinitionMode.ANGLE -> stringResource(R.string.math_line_definition_angle)
            }
            stringResource(
                R.string.math_definition_line,
                kind,
                (dependency.lineStartX ?: 0f).toString(),
                (dependency.lineStartY ?: 0f).toString(),
                (dependency.lineEndX ?: 0f).toString(),
                (dependency.lineEndY ?: 0f).toString()
            )
        }
        MathEditorOperation.CIRCLE -> {
            when (dependency.circleMode) {
                MathCircleDefinitionMode.RADIUS -> stringResource(
                    R.string.math_definition_circle_radius,
                    (dependency.circleCenterX ?: 0f).toString(),
                    (dependency.circleCenterY ?: 0f).toString(),
                    (dependency.circleRadius ?: 0f).toString()
                )
                MathCircleDefinitionMode.THREE_POINT -> stringResource(R.string.math_definition_circle_three_point)
            }
        }
        MathEditorOperation.FUNCTION -> stringResource(R.string.math_definition_function, dependency.expression)
        MathEditorOperation.INTERSECTION -> stringResource(R.string.math_definition_intersection_calculated)
        MathEditorOperation.ZERO -> stringResource(R.string.math_definition_zero_calculated)
        MathEditorOperation.EXTREMUM_MIN -> stringResource(R.string.math_definition_minimum_calculated)
        MathEditorOperation.EXTREMUM_MAX -> stringResource(R.string.math_definition_maximum_calculated)
        MathEditorOperation.MIDPOINT -> stringResource(R.string.math_definition_midpoint_calculated)
        MathEditorOperation.N_DIVISION -> stringResource(R.string.math_definition_n_division_calculated)
        MathEditorOperation.PARALLEL -> stringResource(R.string.math_definition_parallel_calculated)
        MathEditorOperation.PERPENDICULAR -> stringResource(R.string.math_definition_perpendicular_calculated)
        MathEditorOperation.PERPENDICULAR_BISECTOR -> stringResource(R.string.math_definition_perpendicular_bisector_calculated)
        MathEditorOperation.EXTEND_LINE -> stringResource(R.string.math_definition_extend_line_calculated)
        MathEditorOperation.TANGENT -> stringResource(R.string.math_definition_tangent_calculated)
        MathEditorOperation.ANGLE_BISECTOR -> stringResource(R.string.math_definition_angle_bisector_calculated)
        MathEditorOperation.ROTATE -> stringResource(R.string.math_definition_rotate)
        MathEditorOperation.MIRROR_CENTER -> stringResource(R.string.math_definition_mirror_center)
        MathEditorOperation.MIRROR_AXIS -> stringResource(R.string.math_definition_mirror_axis)
        MathEditorOperation.NEW_PAGE -> stringResource(R.string.math_title_new_page)
    }
}

@Composable
private fun titleFor(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> stringResource(R.string.math_title_new_page)
        MathEditorOperation.POINT -> stringResource(R.string.math_title_add_point)
        MathEditorOperation.LINE -> stringResource(R.string.math_title_add_line)
        MathEditorOperation.CIRCLE -> stringResource(R.string.math_title_add_circle)
        MathEditorOperation.FUNCTION -> stringResource(R.string.math_title_function)
        MathEditorOperation.INTERSECTION -> stringResource(R.string.math_title_intersection)
        MathEditorOperation.ZERO -> stringResource(R.string.math_title_zero)
        MathEditorOperation.EXTREMUM_MIN -> stringResource(R.string.math_title_minimum)
        MathEditorOperation.EXTREMUM_MAX -> stringResource(R.string.math_title_maximum)
        MathEditorOperation.MIDPOINT -> stringResource(R.string.math_title_midpoint)
        MathEditorOperation.N_DIVISION -> stringResource(R.string.math_title_n_division)
        MathEditorOperation.PARALLEL -> stringResource(R.string.math_title_parallel)
        MathEditorOperation.PERPENDICULAR -> stringResource(R.string.math_title_perpendicular)
        MathEditorOperation.PERPENDICULAR_BISECTOR -> stringResource(R.string.math_title_perpendicular_bisector)
        MathEditorOperation.EXTEND_LINE -> stringResource(R.string.math_title_extend_line)
        MathEditorOperation.TANGENT -> stringResource(R.string.math_title_tangent)
        MathEditorOperation.ANGLE_BISECTOR -> stringResource(R.string.math_title_angle_bisector)
        MathEditorOperation.ROTATE -> stringResource(R.string.math_title_rotate)
        MathEditorOperation.MIRROR_CENTER -> stringResource(R.string.math_title_mirror_center)
        MathEditorOperation.MIRROR_AXIS -> stringResource(R.string.math_title_mirror_axis)
    }
}

@Composable
private fun operationLabel(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> stringResource(R.string.math_operation_new_page)
        MathEditorOperation.POINT -> stringResource(R.string.math_operation_point)
        MathEditorOperation.LINE -> stringResource(R.string.math_operation_line)
        MathEditorOperation.CIRCLE -> stringResource(R.string.math_operation_circle)
        MathEditorOperation.FUNCTION -> stringResource(R.string.math_operation_function)
        MathEditorOperation.INTERSECTION -> stringResource(R.string.math_operation_intersection)
        MathEditorOperation.ZERO -> stringResource(R.string.math_operation_zero)
        MathEditorOperation.EXTREMUM_MIN -> stringResource(R.string.math_operation_minimum)
        MathEditorOperation.EXTREMUM_MAX -> stringResource(R.string.math_operation_maximum)
        MathEditorOperation.MIDPOINT -> stringResource(R.string.math_operation_midpoint)
        MathEditorOperation.N_DIVISION -> stringResource(R.string.math_operation_n_division)
        MathEditorOperation.PARALLEL -> stringResource(R.string.math_operation_parallel)
        MathEditorOperation.PERPENDICULAR -> stringResource(R.string.math_operation_perpendicular)
        MathEditorOperation.PERPENDICULAR_BISECTOR -> stringResource(R.string.math_operation_perpendicular_bisector)
        MathEditorOperation.EXTEND_LINE -> stringResource(R.string.math_operation_extend_line)
        MathEditorOperation.TANGENT -> stringResource(R.string.math_operation_tangent)
        MathEditorOperation.ANGLE_BISECTOR -> stringResource(R.string.math_operation_angle_bisector)
        MathEditorOperation.ROTATE -> stringResource(R.string.math_operation_rotate)
        MathEditorOperation.MIRROR_CENTER -> stringResource(R.string.math_operation_mirror_center)
        MathEditorOperation.MIRROR_AXIS -> stringResource(R.string.math_operation_mirror_axis)
    }
}

@Composable
private fun pointSelectionSummary(widget: MathWidget?): String {
    val pointObject = widget?.geoObjects?.firstOrNull { it is GeoObject.Point } as? GeoObject.Point
    val point = widget?.firstPointDocumentMathPointOrNull() ?: return stringResource(R.string.math_not_selected)
    val label = widget.label?.takeIf { it.isNotBlank() }
        ?: pointObject?.label?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.math_operation_point)
    return stringResource(
        R.string.math_point_selection_summary,
        label,
        formatLength(point.x),
        formatLength(point.y)
    )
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
    return MathNumberFormatter.format(value.toDouble(), MAX_MATH_DECIMAL_PLACES)
}

private fun formatLength(value: Double): String {
    return MathNumberFormatter.format(value, MAX_MATH_DECIMAL_PLACES)
}
