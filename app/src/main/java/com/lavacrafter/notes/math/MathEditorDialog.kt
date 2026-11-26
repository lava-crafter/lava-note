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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.math.compute.MathNumericInputs
import com.lavacrafter.notes.math.compute.rememberMathNumericInputs
import com.lavacrafter.notes.math.compute.MathFunctionInput
import com.lavacrafter.notes.math.compute.coordinateText
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import com.lavacrafter.notes.math.compute.rememberMathFunctionInput
import com.lavacrafter.notes.data.math.MathCalculationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Math fields ask the IME for plain ASCII: a Chinese-mode keyboard otherwise turns letters into pinyin
 * candidates and brackets into full-width ones, which Core does not read. Name fields keep the default.
 */
internal val MathInputKeyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
    keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii,
    autoCorrectEnabled = false,
    // Some keyboards (Gboard) keep a pinyin layout for the ASCII flag alone; the hint switches them.
    hintLocales = androidx.compose.ui.text.intl.LocaleList("en"),
)

@Composable
internal fun MathNumericSupportingText(text: String, numbers: MathNumericInputs, positive: Boolean = false, coordinate: Boolean = false) {
    if (text.isBlank()) return
    if (!numbers.ready) { Text(stringResource(R.string.math_calculating)); return }
    if (numbers.unavailable) { Text(stringResource(R.string.math_compute_unavailable)); return }
    val result = numbers.calculations[text]
    val statusLabel = when (result?.status) {
        MathCalculationStatus.EXACT -> R.string.math_result_exact
        MathCalculationStatus.APPROXIMATE -> R.string.math_result_approximate
        MathCalculationStatus.UNDEFINED -> R.string.math_result_undefined
        MathCalculationStatus.UNSUPPORTED -> R.string.math_result_unsupported
        MathCalculationStatus.TIMEOUT -> R.string.math_result_timeout
        MathCalculationStatus.UNEVALUATED -> R.string.math_result_unevaluated
        null -> R.string.math_invalid_numeric_expression
    }
    val value = when {
        coordinate -> numbers.coordinate(text)
        positive -> numbers.scalar(text, 0.0..MAX_MATH_DOCUMENT_COORDINATE)
        else -> numbers.scalar(text)
    }
    if (value == null || (positive && value.doubleValue <= 0.0)) {
        Text(stringResource(if (result != null && result.value == null) statusLabel else R.string.math_invalid_numeric_expression))
    } else {
        Text(if (result != null) "${stringResource(statusLabel)} ${result.value!!.plainText()}" else
            stringResource(R.string.math_native_projection, MathNumberFormatter.format(value.doubleValue, MAX_MATH_DECIMAL_PLACES)))
    }
}

/** P6-3: "Domain: x ≠ 1" and "Holes: (1, 2)" for the saved function. */
@Composable
internal fun MathFunctionAnalysisText(analysis: com.lavacrafter.notes.math.compute.MathFunctionAnalysis, xOfY: Boolean) {
    val conditions = analysis.conditionsText()
    val domain = when {
        conditions.isNotEmpty() && analysis.complete -> stringResource(R.string.math_function_domain, conditions)
        conditions.isNotEmpty() -> stringResource(R.string.math_function_domain_partial, conditions)
        !analysis.complete -> stringResource(R.string.math_function_domain_unknown)
        else -> null
    }
    domain?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (analysis.holes.isNotEmpty()) {
        Text(stringResource(R.string.math_function_holes, analysis.holes.joinToString(", ") { it.coordinateText(xOfY) }),
            style = MaterialTheme.typography.bodySmall)
    }
}

/** P7-B4: a parametric (t) or polar (θ) curve's range: two number fields read by the plugin. */
@Composable
internal fun MathCurveRangeFields(kind: MathCurveKind, start: String, end: String, numbers: MathNumericInputs,
    onStart: (String) -> Unit, onEnd: (String) -> Unit) {
    val first = numbers.scalar(start)?.doubleValue
    val last = numbers.scalar(end)?.doubleValue
    val ordered = first == null || last == null || validCurveRange(first, last)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        com.lavacrafter.notes.math.input.MathTextField(value = start, onValueChange = onStart, required = true, label = { Text(stringResource(R.string.math_curve_range_start, kind.parameter)) },
            singleLine = true, isError = !ordered || (numbers.ready && first == null),
            supportingText = { MathNumericSupportingText(start, numbers) }, modifier = Modifier.weight(1f).testTag("math_curve_range_start"))
        com.lavacrafter.notes.math.input.MathTextField(value = end, onValueChange = onEnd, required = true, label = { Text(stringResource(R.string.math_curve_range_end, kind.parameter)) },
            singleLine = true, isError = !ordered || (numbers.ready && last == null),
            supportingText = { MathNumericSupportingText(end, numbers) }, modifier = Modifier.weight(1f).testTag("math_curve_range_end"))
    }
    if (!ordered) Text(stringResource(R.string.math_curve_range_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun MathFunctionSupportingText(input: MathFunctionInput) {
    if (input.status == MathFunctionStatus.UNSUPPORTED && !input.curvesUnavailable && !input.pluginOutdated) {
        Text(mathFunctionProblemText(input.input.orEmpty()))
        return
    }
    val text = when (input.status) {
        MathFunctionStatus.PENDING -> R.string.math_calculating
        MathFunctionStatus.READY -> when (input.curve) {
            MathCurveKind.PARAMETRIC -> R.string.math_curve_validated_parametric
            MathCurveKind.POLAR -> R.string.math_curve_validated_polar
            MathCurveKind.IMPLICIT -> R.string.math_curve_validated_implicit
            null -> if (input.fromSource) R.string.math_function_existing else R.string.math_function_validated
        }
        MathFunctionStatus.UNSUPPORTED -> when {
            input.pluginOutdated -> R.string.math_function_needs_plugin_update
            input.curvesUnavailable -> R.string.math_curve_needs_plugin_update
            else -> R.string.math_result_unsupported
        }
        MathFunctionStatus.TIMEOUT -> R.string.math_result_timeout
        MathFunctionStatus.UNAVAILABLE -> R.string.math_compute_unavailable
    }
    Text(stringResource(text))
}

/**
 * A new function's variable: not typed by the user (user feedback). The plugin reads y = f(x) and, from
 * the text, x = f(y); an existing function keeps the variable it was saved with.
 */
internal const val FUNCTION_VARIABLE = "x"

/** Why the function text cannot be drawn (user feedback: a reason, not just "unsupported"). */
@Composable
internal fun mathFunctionProblemText(text: String): String = when (val problem = com.lavacrafter.notes.math.input.MathFunctionProblem.of(text)) {
    com.lavacrafter.notes.math.input.MathFunctionProblem.Missing -> stringResource(R.string.math_reason_missing)
    is com.lavacrafter.notes.math.input.MathFunctionProblem.ImplicitLetters -> stringResource(R.string.math_reason_implicit_xy, problem.letters.joinToString(", "))
    is com.lavacrafter.notes.math.input.MathFunctionProblem.UnknownLetters -> stringResource(R.string.math_reason_unknown_letters, problem.letters.joinToString(", "))
    com.lavacrafter.notes.math.input.MathFunctionProblem.Unreadable -> stringResource(R.string.math_reason_unreadable)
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
    /** P7-B4: a parametric or polar curve's parameter range as typed. */
    val curveStart: String = DefaultCurveStart.raw,
    val curveEnd: String = DefaultCurveEnd.raw,
) {
    companion object {
        fun fromRequest(source: MathEditorRequest): MathEditorDraft {
            val dependencyGroupId = source.dependencyGroupId ?: nextMathDependencyGroupId()
            val request = source.copy(dependencyGroupId = dependencyGroupId)
            val draft = MathEditorDraft(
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
                curveStart = request.scalarInputs[CURVE_START_FIELD]?.raw ?: DefaultCurveStart.raw,
                curveEnd = request.scalarInputs[CURVE_END_FIELD]?.raw ?: DefaultCurveEnd.raw,
            )
            val projections = request.scalarProjections()
            fun raw(key: String, fallback: String) = projections[key]?.let { request.scalarInputs[key]?.rawFor(it) } ?: fallback
            return draft.copy(
                pointX = raw("pointX", draft.pointX),
                pointY = raw("pointY", draft.pointY),
                lineStartX = raw("lineStartX", draft.lineStartX),
                lineStartY = raw("lineStartY", draft.lineStartY),
                lineEndX = raw("lineEndX", draft.lineEndX),
                lineEndY = raw("lineEndY", draft.lineEndY),
                lineAngleDegrees = raw("lineAngleDegrees", draft.lineAngleDegrees),
                lineLengthInput = raw("lineLengthInput", draft.lineLengthInput),
                circleCenterX = raw("circleCenterX", draft.circleCenterX),
                circleCenterY = raw("circleCenterY", draft.circleCenterY),
                circleRadius = raw("circleRadius", draft.circleRadius),
                circleRadiusPointX = raw("circleRadiusPointX", draft.circleRadiusPointX),
                circleRadiusPointY = raw("circleRadiusPointY", draft.circleRadiusPointY),
                circlePoint1X = raw("circlePoint1X", draft.circlePoint1X),
                circlePoint1Y = raw("circlePoint1Y", draft.circlePoint1Y),
                circlePoint2X = raw("circlePoint2X", draft.circlePoint2X),
                circlePoint2Y = raw("circlePoint2Y", draft.circlePoint2Y),
                circlePoint3X = raw("circlePoint3X", draft.circlePoint3X),
                circlePoint3Y = raw("circlePoint3Y", draft.circlePoint3Y),
                guessX = raw("guessX", draft.guessX),
                guessY = raw("guessY", draft.guessY),
                searchStartValue = raw("searchStartValue", draft.searchStartValue),
                searchEndValue = raw("searchEndValue", draft.searchEndValue),
                searchRadius = raw("searchRadius", draft.searchRadius),
                frameWidth = raw("frameWidth", draft.frameWidth),
                frameHeight = raw("frameHeight", draft.frameHeight),
                nDivision = raw("nDivision", draft.nDivision),
                angleValue = raw("angleValue", draft.angleValue),
                axisStartX = raw("axisStartX", draft.axisStartX),
                axisStartY = raw("axisStartY", draft.axisStartY),
                axisEndX = raw("axisEndX", draft.axisEndX),
                axisEndY = raw("axisEndY", draft.axisEndY),
            )
        }
    }
}

/** Same editor fields; the request derived from them (readiness, selection) is not compared. */
internal fun MathEditorDraft.hasSameFieldsAs(other: MathEditorDraft): Boolean = copy(request = other.request) == other

internal fun MathEditorDraft.hasValidNumericInputs(numbers: com.lavacrafter.notes.math.compute.MathNumericInputs): Boolean {
    fun optionalCoordinate(value: String) = value.isBlank() || numbers.coordinate(value) != null
    fun optionalScalar(value: String) = value.isBlank() || numbers.scalar(value) != null
    fun optionalPositive(value: String) = value.isBlank() ||
        (numbers.scalar(value, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) > 0.0
    fun requiredPositive(value: String) = value.isNotBlank() && optionalPositive(value)
    fun optionalPoint(x: String, y: String) = if (x.isBlank() && y.isBlank()) {
        true
    } else {
        x.isNotBlank() && y.isNotBlank() && numbers.coordinate(x) != null && numbers.coordinate(y) != null
    }
    fun requiredPoint(x: String, y: String) =
        x.isNotBlank() && y.isNotBlank() && numbers.coordinate(x) != null && numbers.coordinate(y) != null
    fun optionalRange(start: String, end: String) = if (start.isBlank() && end.isBlank()) {
        true
    } else {
        start.isNotBlank() && end.isNotBlank() && numbers.coordinate(start) != null && numbers.coordinate(end) != null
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
        MathEditorOperation.N_DIVISION -> numbers.integer(nDivision, minimum = 2) != null
        MathEditorOperation.ROTATE -> searchInputs() && optionalScalar(angleValue)
        MathEditorOperation.DERIVATIVE -> true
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
    var curveStart by remember { mutableStateOf(initialDraft.curveStart) }
    var curveEnd by remember { mutableStateOf(initialDraft.curveEnd) }
    val functionInput = rememberMathFunctionInput(expression.takeIf { operation == MathEditorOperation.FUNCTION }, FUNCTION_VARIABLE)
    val curveKind = functionInput.curveFor(expression).takeIf { operation == MathEditorOperation.FUNCTION }
    val curveRanged = curveKind == MathCurveKind.PARAMETRIC || curveKind == MathCurveKind.POLAR

    fun activeTexts(): Map<String, String> = mapOf(
        "pointX" to pointX,
        "pointY" to pointY,
        "lineStartX" to lineStartX,
        "lineStartY" to lineStartY,
        "lineEndX" to lineEndX,
        "lineEndY" to lineEndY,
        "lineAngleDegrees" to lineAngleDegrees,
        "lineLengthInput" to lineLengthInput,
        "circleCenterX" to circleCenterX,
        "circleCenterY" to circleCenterY,
        "circleRadius" to circleRadius,
        "circleRadiusPointX" to circleRadiusPointX,
        "circleRadiusPointY" to circleRadiusPointY,
        "circlePoint1X" to circlePoint1X,
        "circlePoint1Y" to circlePoint1Y,
        "circlePoint2X" to circlePoint2X,
        "circlePoint2Y" to circlePoint2Y,
        "circlePoint3X" to circlePoint3X,
        "circlePoint3Y" to circlePoint3Y,
        "guessX" to guessX,
        "guessY" to guessY,
        "searchStartValue" to searchStartValue,
        "searchEndValue" to searchEndValue,
        "searchRadius" to searchRadius,
        "frameWidth" to frameWidth,
        "frameHeight" to frameHeight,
        "nDivision" to nDivision,
        "angleValue" to angleValue,
        "axisStartX" to axisStartX,
        "axisStartY" to axisStartY,
        "axisEndX" to axisEndX,
        "axisEndY" to axisEndY,
        CURVE_START_FIELD to curveStart,
        CURVE_END_FIELD to curveEnd,
    ).filterKeys { it in numericFieldNames(operation, pointMode, lineMode, circleMode, curveRanged) }
    val numbers = rememberMathNumericInputs(activeTexts().values, nativeNumericProjections(activeTexts(), request.scalarProjections()))
    // P7-B4: the curve's range, read by the plugin like any other number field.
    val curveRange = if (!curveRanged) null else numbers.scalar(curveStart)?.doubleValue?.let { start ->
        numbers.scalar(curveEnd)?.doubleValue?.takeIf { validCurveRange(start, it) }?.let { start to it } }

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
            point = numbers.point(pointX, pointY),
            pointConstraintWidgetId = pointConstraintWidgetId,
            pointConstraintLineIndex = pointConstraintLineIndex,
            lineStart = numbers.point(lineStartX, lineStartY),
            lineEnd = numbers.point(lineEndX, lineEndY),
            lineAngleDegrees = numbers.scalar(lineAngleDegrees)?.doubleValue,
            lineLength = numbers.scalar(lineLengthInput, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 },
            circleCenter = numbers.point(circleCenterX, circleCenterY),
            circleRadius = numbers.scalar(circleRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 },
            circleRadiusPoint = numbers.point(circleRadiusPointX, circleRadiusPointY),
            circlePoint1 = numbers.point(circlePoint1X, circlePoint1Y),
            circlePoint2 = numbers.point(circlePoint2X, circlePoint2Y),
            circlePoint3 = numbers.point(circlePoint3X, circlePoint3Y),
            expression = expression,
            variableName = FUNCTION_VARIABLE,
            label = creationLabel.trim().ifBlank { null },
            frameWidthPx = numbers.scalar(frameWidth, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 640.0,
            frameHeightPx = numbers.scalar(frameHeight, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 420.0,
            guess = numbers.point(guessX, guessY),
            searchStartValue = numbers.coordinate(searchStartValue)?.doubleValue,
            searchEndValue = numbers.coordinate(searchEndValue)?.doubleValue,
            searchSelectionMode = searchSelectionMode,
            searchRadius = numbers.scalar(searchRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: 250.0,
            n = numbers.integer(nDivision, minimum = 2) ?: 2,
            angle = numbers.scalar(angleValue)?.doubleValue ?: 0.0,
            useRadians = useRadians,
            axisStart = numbers.point(axisStartX, axisStartY),
            axisEnd = numbers.point(axisEndX, axisEndY),
            selectedWidgetIndex = request.selectedWidgetIndex,
            selectedWidgetIds = request.selectedWidgetIds,
            measurementDisplayMode = measurementDisplayMode,
            gridVisible = gridVisible,
            axisVisible = axisVisible,
            colorArgb = colorArgb,
            scalarInputs = activeTexts().mapNotNull { (key, raw) -> numbers.source(raw)?.let { key to it } }.toMap(),
            numericInputsReady = numbers.ready && !numbers.unavailable && numbers.inputs == activeTexts().values.filter(String::isNotBlank).toSet() &&
                (operation != MathEditorOperation.FUNCTION || functionInput.graphFor(expression, FUNCTION_VARIABLE) != null ||
                    (curveKind != null && (!curveRanged || curveRange != null))),
            preparedGraph = functionInput.graphFor(expression, FUNCTION_VARIABLE)?.let { PreparedGraphInput(expression, FUNCTION_VARIABLE, it) },
            preparedCurve = curveKind?.let { PreparedCurveInput(expression, it) },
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
            curveStart = curveStart,
            curveEnd = curveEnd,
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
        curveStart = draft.curveStart
        curveEnd = draft.curveEnd
    }

    fun emitRequest() {
        val draft = buildDraft()
        val next = draft.request.copy(numericInputsReady = draft.request.numericInputsReady && draft.hasValidNumericInputs(numbers))
        onRequestChange(next)
        onDraftChange(draft.copy(request = next))
    }

    val currentDraft = buildDraft()
    val currentRequest = currentDraft.request.copy(numericInputsReady = currentDraft.request.numericInputsReady && currentDraft.hasValidNumericInputs(numbers))
    val selectionHint = selectionHintFor(currentRequest, widgets)
    var previewWidgets by remember(currentRequest, widgets, pageIndex) { mutableStateOf(emptyList<MathWidget>()) }
    val solverContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val constructionSolver = remember(solverContext) { com.lavacrafter.notes.math.compute.MathConstructionSolver.from(solverContext) }
    val constructionLabels = androidx.compose.ui.platform.LocalContext.current.let { remember(it) { MathConstructionLabels.of(it) } }
    LaunchedEffect(currentRequest, widgets, pageIndex) {
        // Function zeros/extrema/crossings come from the math plugin; creation stays disabled until
        // the preview for exactly this request has been built.
        if (currentRequest.numericInputsReady) previewWidgets = withContext(Dispatchers.Default) {
            constructionSolver.build(debounceMillis = 120) { solver ->
                buildMathWidgetsFromRequest(currentRequest, widgets, pageIndex = pageIndex, solver = solver, labels = constructionLabels)
            }
        }
    }
    LaunchedEffect(currentRequest) {
        // A draft from the page (a canvas selection) that this editor has not applied yet wins: the
        // effect below applies it, and this effect emits on the next composition. Emitting the
        // editor's older fields now would undo it, and the two would keep overwriting each other.
        val pendingFromPage = retainedDraft != null && !retainedDraft.hasSameFieldsAs(buildDraft())
        if (currentRequest != request && !pendingFromPage) emitRequest()
    }
    // Set by a tap on Add that could not create: empty boxes and required fields are then marked red.
    var markMissing by remember { mutableStateOf(false) }
    val canCreate = previewWidgets.isNotEmpty() && currentRequest.numericInputsReady && !(
        currentRequest.operation == MathEditorOperation.POINT &&
            currentRequest.pointMode == MathPointDefinitionMode.INTERSECTION && currentRequest.point == null)

    LaunchedEffect(request, retainedDraft) {
        if (retainedDraft != null) {
            if (!retainedDraft.hasSameFieldsAs(buildDraft())) {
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
    ) { androidx.compose.runtime.CompositionLocalProvider(com.lavacrafter.notes.math.input.LocalMathMarkMissing provides markMissing) {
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
                com.lavacrafter.notes.math.input.MathTextField(
                    value = pointX,
                    required = true,
                    onValueChange = {
                        pointX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_x)) },
                    supportingText = { MathNumericSupportingText(pointX, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (pointX.isNotBlank() && numbers.coordinate(pointX) == null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = pointY,
                    required = true,
                    onValueChange = {
                        pointY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_y)) },
                    supportingText = { MathNumericSupportingText(pointY, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (pointY.isNotBlank() && numbers.coordinate(pointY) == null),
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
                    com.lavacrafter.notes.math.input.MathTextField(
                        value = lineAngleDegrees,
                        onValueChange = {
                            lineAngleDegrees = it
                            emitRequest()
                        },
                        label = { Text(stringResource(R.string.math_angle)) },
                        supportingText = { MathNumericSupportingText(lineAngleDegrees, numbers) },
                        isError = numbers.ready && !numbers.unavailable && (lineAngleDegrees.isNotBlank() && numbers.scalar(lineAngleDegrees) == null),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    com.lavacrafter.notes.math.input.MathTextField(
                        value = lineLengthInput,
                        onValueChange = {
                            lineLengthInput = it
                            emitRequest()
                        },
                        label = { Text(stringResource(R.string.math_length)) },
                        supportingText = { MathNumericSupportingText(lineLengthInput, numbers, positive = true) },
                        isError = numbers.ready && !numbers.unavailable && (lineLengthInput.isNotBlank() &&
                            (numbers.scalar(lineLengthInput, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0),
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
                    com.lavacrafter.notes.math.input.MathTextField(
                        value = circleRadius,
                        onValueChange = {
                            circleRadius = it
                            circleRadiusPointX = ""
                            circleRadiusPointY = ""
                            emitRequest()
                        },
                        label = { Text(stringResource(R.string.math_radius_value)) },
                        supportingText = { MathNumericSupportingText(circleRadius, numbers, positive = true) },
                        isError = numbers.ready && !numbers.unavailable && (circleRadius.isNotBlank() &&
                            (numbers.scalar(circleRadius, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (operation == MathEditorOperation.NEW_PAGE) {
                com.lavacrafter.notes.math.input.MathTextField(
                    value = frameWidth,
                    onValueChange = {
                        frameWidth = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_width)) },
                    supportingText = { MathNumericSupportingText(frameWidth, numbers, positive = true) },
                    isError = numbers.ready && !numbers.unavailable && ((numbers.scalar(frameWidth, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = frameHeight,
                    onValueChange = {
                        frameHeight = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_height)) },
                    supportingText = { MathNumericSupportingText(frameHeight, numbers, positive = true) },
                    isError = numbers.ready && !numbers.unavailable && ((numbers.scalar(frameHeight, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue ?: -1.0) <= 0.0),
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
                com.lavacrafter.notes.math.input.MathTextField(
                    value = expression,
                    required = true,
                    preview = true,
                    onValueChange = {
                        expression = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_latex_equation)) },
                    singleLine = false,
                    supportingText = { MathFunctionSupportingText(functionInput) },
                    // Empty boxes are marked in the field itself (red after a tap on Add), not by a red field.
                    isError = functionInput.status in setOf(MathFunctionStatus.UNSUPPORTED, MathFunctionStatus.TIMEOUT, MathFunctionStatus.UNAVAILABLE) &&
                        com.lavacrafter.notes.math.input.MathFunctionProblem.of(expression) != com.lavacrafter.notes.math.input.MathFunctionProblem.Missing,
                    modifier = Modifier.fillMaxWidth()
                )
                if (curveRanged && curveKind != null) {
                    MathCurveRangeFields(curveKind, curveStart, curveEnd, numbers, onStart = { curveStart = it; emitRequest() },
                        onEnd = { curveEnd = it; emitRequest() })
                }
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
                com.lavacrafter.notes.math.input.MathTextField(
                    value = searchStartValue,
                    onValueChange = {
                        searchStartValue = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_search_start_value)) },
                    supportingText = { MathNumericSupportingText(searchStartValue, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (searchStartValue.isNotBlank() && numbers.coordinate(searchStartValue) == null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = searchEndValue,
                    onValueChange = {
                        searchEndValue = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_search_end_value)) },
                    supportingText = { MathNumericSupportingText(searchEndValue, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (searchEndValue.isNotBlank() && numbers.coordinate(searchEndValue) == null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = guessX,
                    onValueChange = {
                        guessX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_guess_x)) },
                    supportingText = { MathNumericSupportingText(guessX, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (guessX.isNotBlank() && numbers.coordinate(guessX) == null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = guessY,
                    onValueChange = {
                        guessY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_guess_y)) },
                    supportingText = { MathNumericSupportingText(guessY, numbers, coordinate = true) },
                    isError = numbers.ready && !numbers.unavailable && (guessY.isNotBlank() && numbers.coordinate(guessY) == null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (operation == MathEditorOperation.ROTATE) {
                com.lavacrafter.notes.math.input.MathTextField(
                    value = angleValue,
                    required = true,
                    onValueChange = {
                        angleValue = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_angle)) },
                    supportingText = { MathNumericSupportingText(angleValue, numbers) },
                    isError = numbers.ready && !numbers.unavailable && (angleValue.isNotBlank() && numbers.scalar(angleValue) == null),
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
                com.lavacrafter.notes.math.input.MathTextField(
                    value = axisStartX,
                    required = true,
                    onValueChange = {
                        axisStartX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_start_x)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = axisStartY,
                    required = true,
                    onValueChange = {
                        axisStartY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_start_y)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = axisEndX,
                    required = true,
                    onValueChange = {
                        axisEndX = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_end_x)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                com.lavacrafter.notes.math.input.MathTextField(
                    value = axisEndY,
                    required = true,
                    onValueChange = {
                        axisEndY = it
                        emitRequest()
                    },
                    label = { Text(stringResource(R.string.math_axis_end_y)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Why it cannot be created yet. A function the plugin cannot read already says why under its field.
            val functionUnreadable = operation == MathEditorOperation.FUNCTION && curveKind == null &&
                functionInput.input == expression && functionInput.status == MathFunctionStatus.UNSUPPORTED && !functionInput.curvesUnavailable && !functionInput.pluginOutdated
            if (!canCreate && !functionUnreadable) {
                Text(
                    text = when {
                        !numbers.ready -> stringResource(R.string.math_calculating)
                        numbers.unavailable -> stringResource(R.string.math_compute_unavailable)
                        markMissing -> stringResource(R.string.math_reason_missing)
                        else -> stringResource(R.string.math_cannot_create)
                    },
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("math_cannot_create_reason")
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
                // Enabled unless still calculating: a tap that cannot create marks what is missing in red (user
                // feedback). Whether it would create is its state description ("ready"/"incomplete").
                Button(
                    onClick = {
                        val latest = buildDraft()
                        if (canCreate && latest.request == currentDraft.request) {
                            onCreateWidgets(previewWidgets)
                            onDraftChange(null)
                            onDismiss()
                        } else if (!canCreate) markMissing = true
                    },
                    enabled = canCreate || (numbers.ready && functionInput.status != MathFunctionStatus.PENDING),
                    modifier = Modifier.testTag("math_create").semantics { stateDescription = if (canCreate) "ready" else "incomplete" }
                ) {
                    Text(stringResource(R.string.math_add_to_page))
                }
            }
        }
    } }
}

data class MathFunctionSettingsDraft(
    val expressionText: String,
    val variableText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
    /** P7-B4: a parametric or polar curve's range as typed. */
    val curveStart: String = DefaultCurveStart.raw,
    val curveEnd: String = DefaultCurveEnd.raw,
) {
    companion object {
        /** The settings of [shape]: the widget's function graph or curve. */
        fun fromWidget(widget: MathWidget, shape: GeoObject): MathFunctionSettingsDraft = when (shape) {
            is GeoObject.Curve -> MathFunctionSettingsDraft(shape.rawInput, (widget.dependency?.variableName ?: "x").ifBlank { "x" },
                widget.measurementDisplayMode, shape.color, shape.parameterStart.raw, shape.parameterEnd.raw)
            is GeoObject.FunctionGraph -> MathFunctionSettingsDraft(
                shape.rawInput ?: widget.dependency?.expression ?: shape.expression,
                (widget.dependency?.variableName ?: shape.variableName).ifBlank { "x" },
                widget.measurementDisplayMode,
                shape.color,
            )
            else -> MathFunctionSettingsDraft(widget.dependency?.expression.orEmpty(), "x", widget.measurementDisplayMode)
        }
    }
}

@Composable
internal fun MathFunctionSettingsDialog(
    visible: Boolean,
    widget: MathWidget?,
    /** P6-3: conditions and holes of the saved function, when the plugin offers them. */
    analysis: com.lavacrafter.notes.math.compute.MathFunctionAnalysis? = null,
    onPreviewChange: (MathWidget?) -> Unit,
    onDraftChange: (MathWidget?) -> Unit = {},
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (MathWidget) -> Unit,
    modifier: Modifier = Modifier,
    retainedDraft: MathFunctionSettingsDraft? = null,
    onDraftStateChange: (MathFunctionSettingsDraft?) -> Unit = {},
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
    /** P7-C2: creates the derivative of the saved function (null hides the action). */
    onDerivative: (() -> Unit)? = null,
    /** Why the last derivative could not be created, if it could not. */
    derivativeMessage: String? = null,
    /** P7-C2: for a derivative, the name of the function it follows (its text is not edited). */
    derivativeOf: String? = null,
    /** P7-C2: draws the tangent to the saved function at the typed position (null hides the action). */
    onTangent: ((MathScalarInput) -> Unit)? = null,
    /** Why the last tangent could not be drawn, if it could not. */
    tangentMessage: String? = null,
) {
    if (!visible || widget == null) {
        LaunchedEffect(visible, widget) {
            onPreviewChange(null)
        }
        return
    }

    val shape = widget.geoObjects.firstOrNull { it.isPlotted() } ?: return
    val isDerivative = widget.dependency?.operation == MathEditorOperation.DERIVATIVE
    val graph = shape as? GeoObject.FunctionGraph
    val savedCurve = shape as? GeoObject.Curve
    val initialDraft = retainedDraft ?: MathFunctionSettingsDraft.fromWidget(widget, shape)
    var displayMode by remember(widget.id) { mutableStateOf(initialDraft.displayMode) }
    var expressionText by remember(widget.id) { mutableStateOf(initialDraft.expressionText) }
    var variableText by remember(widget.id) { mutableStateOf(initialDraft.variableText) }
    var colorArgb by remember(widget.id) { mutableStateOf(initialDraft.colorArgb) }
    var curveStart by remember(widget.id) { mutableStateOf(initialDraft.curveStart) }
    var curveEnd by remember(widget.id) { mutableStateOf(initialDraft.curveEnd) }

    fun currentDraft() = MathFunctionSettingsDraft(expressionText, variableText, displayMode, colorArgb, curveStart, curveEnd)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                expressionText = draft.expressionText
                variableText = draft.variableText
                colorArgb = draft.colorArgb
                curveStart = draft.curveStart
                curveEnd = draft.curveEnd
            }
        }
    }

    // P7-C2: where to draw a tangent, read by the plugin like any typed number (1/3 stays exact).
    var tangentAt by remember(widget.id) { mutableStateOf("") }
    val tangentNumbers = rememberMathNumericInputs(if (graph != null && onTangent != null) listOf(tangentAt) else emptyList())
    val tangentInput = tangentAt.takeIf { it.isNotBlank() }?.let { tangentNumbers.source(it) }?.takeIf { it.projection.isFinite() }

    val sourceDraft = MathFunctionSettingsDraft.fromWidget(widget, shape)
    val knownGraph = if (graph != null && expressionText == sourceDraft.expressionText && variableText == sourceDraft.variableText)
        ParsedGraphInput(graph.expression, graph.variableName, graph.orientation) else null
    val knownCurve = savedCurve?.kind?.takeIf { expressionText == sourceDraft.expressionText }
    val functionInput = rememberMathFunctionInput(expressionText, variableText.ifBlank { "x" }, knownGraph, knownCurve)
    // P7-B4: a parametric or polar curve's range, read by the plugin (the saved values are known).
    val curveKind = functionInput.curveFor(expressionText)
    val curveRanged = curveKind == MathCurveKind.PARAMETRIC || curveKind == MathCurveKind.POLAR
    val savedRange = listOfNotNull(savedCurve?.parameterStart, savedCurve?.parameterEnd, DefaultCurveStart, DefaultCurveEnd)
    val curveNumbers = rememberMathNumericInputs(if (curveRanged) listOf(curveStart, curveEnd) else emptyList(),
        savedRange.associate { it.raw to it.projection })
    // A saved bound keeps its stored reading, so an unchanged curve is not a change.
    fun rangeInput(raw: String) = savedRange.firstOrNull { it.raw == raw } ?: curveNumbers.source(raw)
    val curveRange = if (!curveRanged) null else rangeInput(curveStart)?.let { start -> rangeInput(curveEnd)
        ?.takeIf { validCurveRange(start.projection, it.projection) }?.let { start to it } }
    val renderedDraft = currentDraft()
    val updatedWidget = updateMathFunctionSettings(widget, renderedDraft, functionInput.graphFor(expressionText, variableText.ifBlank { "x" }),
        curveKind, curveRange)
    val hasValidFunction = updatedWidget != null
    val isDirty = hasValidFunction && updatedWidget != widget

    LaunchedEffect(updatedWidget, isDirty) {
        onDraftChange(updatedWidget)
        onDraftStateChange(currentDraft())
        onPreviewChange(if (isDirty) updatedWidget?.asPreview() else null)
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
            Text(stringResource(if (curveKind != null) R.string.math_curve_settings else R.string.math_function_settings), style = MaterialTheme.typography.titleMedium)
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

            com.lavacrafter.notes.math.input.MathTextField(
                value = expressionText,
                    preview = true,
                onValueChange = {
                    expressionText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_latex_equation)) },
                singleLine = false,
                // A derivative's text is the plugin's and follows its source.
                readOnly = isDerivative,
                isError = !hasValidFunction && com.lavacrafter.notes.math.input.MathFunctionProblem.of(expressionText) != com.lavacrafter.notes.math.input.MathFunctionProblem.Missing,
                supportingText = {
                    if (isDerivative) Text(stringResource(R.string.math_derivative_of, derivativeOf ?: "f"))
                    else MathFunctionSupportingText(functionInput)
                },
                modifier = Modifier.fillMaxWidth().testTag("math_function_expression")
            )
            if (graph != null) analysis?.let { MathFunctionAnalysisText(it, graph.orientation == GraphOrientation.X_OF_Y) }
            if (graph != null && onDerivative != null) {
                TextButton(onClick = onDerivative, enabled = !isDirty, modifier = Modifier.testTag("math_function_derivative")) {
                    Text(stringResource(R.string.math_derivative_create))
                }
                derivativeMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            if (graph != null && onTangent != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    com.lavacrafter.notes.math.input.MathTextField(value = tangentAt, onValueChange = { tangentAt = it },
                        label = { Text(stringResource(R.string.math_tangent_at, graph.variableName)) },
                        singleLine = true,
                        isError = tangentAt.isNotBlank() && tangentNumbers.ready && tangentInput == null,
                        supportingText = { MathNumericSupportingText(tangentAt, tangentNumbers) },
                        modifier = Modifier.weight(1f).testTag("math_function_tangent_at"))
                    TextButton(onClick = { tangentInput?.let(onTangent) }, enabled = tangentInput != null && !isDirty,
                        modifier = Modifier.testTag("math_function_tangent")) {
                        Text(stringResource(R.string.math_tangent_create))
                    }
                }
                tangentMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            if (curveRanged && curveKind != null) {
                MathCurveRangeFields(curveKind, curveStart, curveEnd, curveNumbers,
                    onStart = { curveStart = it; onDraftStateChange(currentDraft()) }, onEnd = { curveEnd = it; onDraftStateChange(currentDraft()) })
            }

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
                            if (currentDraft() != renderedDraft || updatedWidget == null) return@Button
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
        MathEditorOperation.DERIVATIVE -> stringResource(R.string.math_hint_derivative)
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
                        widget.definitionText("pointX", dependency.pointX, "x"),
                        widget.definitionText("pointY", dependency.pointY, "y")
                    )
                } else {
                    stringResource(
                        R.string.math_definition_point,
                        stringResource(R.string.math_operation_point),
                        widget.definitionText("pointX", dependency.pointX, "x"),
                        widget.definitionText("pointY", dependency.pointY, "y")
                    )
                }
                MathPointDefinitionMode.INTEGER -> if (dependency.pointConstraintWidgetId != null) {
                    stringResource(
                        R.string.math_definition_point_constrained,
                        stringResource(R.string.math_point_mode_integer),
                        widget.definitionText("pointX", dependency.pointX, "x"),
                        widget.definitionText("pointY", dependency.pointY, "y")
                    )
                } else {
                    stringResource(
                        R.string.math_definition_point,
                        stringResource(R.string.math_point_mode_integer),
                        widget.definitionText("pointX", dependency.pointX, "x"),
                        widget.definitionText("pointY", dependency.pointY, "y")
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
                widget.definitionText("lineStartX", dependency.lineStartX, "startX"),
                widget.definitionText("lineStartY", dependency.lineStartY, "startY"),
                widget.definitionText("lineEndX", dependency.lineEndX, "endX"),
                widget.definitionText("lineEndY", dependency.lineEndY, "endY")
            )
        }
        MathEditorOperation.CIRCLE -> {
            when (dependency.circleMode) {
                MathCircleDefinitionMode.RADIUS -> stringResource(
                    R.string.math_definition_circle_radius,
                    widget.definitionText("circleCenterX", dependency.circleCenterX, "centerX"),
                    widget.definitionText("circleCenterY", dependency.circleCenterY, "centerY"),
                    widget.definitionText("circleRadius", dependency.circleRadius, "radius")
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
        MathEditorOperation.DERIVATIVE -> stringResource(R.string.math_definition_derivative)
        MathEditorOperation.NEW_PAGE -> stringResource(R.string.math_title_new_page)
    }
}

/**
 * A definition value as the user typed it while it still holds, else the object's exact value for
 * that field, else the decimal (marked ≈ when rounded), never a raw Double.toString().
 */
private fun MathWidget.definitionText(inputKey: String, value: Double?, shapeKey: String): String {
    val current = value ?: 0.0
    dependency?.scalarInputs?.get(inputKey)?.takeIf { it.projection.toBits() == current.toBits() }?.let { return it.raw }
    val shape = geoObjects.singleOrNull()
    if (shape != null && shape.exactFieldValue(shapeKey)?.toBits() == current.toBits()) {
        return shape.fieldLabelText(shapeKey, current, MAX_MATH_DECIMAL_PLACES)
    }
    return approximateLabelText(current, MAX_MATH_DECIMAL_PLACES)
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
        MathEditorOperation.DERIVATIVE -> stringResource(R.string.math_title_derivative)
    }
}

@Composable
internal fun operationLabel(operation: MathEditorOperation): String {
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
        MathEditorOperation.DERIVATIVE -> stringResource(R.string.math_operation_derivative)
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
        pointObject?.takeIf { widget.geoObjects.size == 1 }?.fieldLabelText("x", pointObject.x, MAX_MATH_DECIMAL_PLACES) ?: approximateLabelText(point.x, MAX_MATH_DECIMAL_PLACES),
        pointObject?.takeIf { widget.geoObjects.size == 1 }?.fieldLabelText("y", pointObject.y, MAX_MATH_DECIMAL_PLACES) ?: approximateLabelText(point.y, MAX_MATH_DECIMAL_PLACES)
    )
}

/** The editor preview is not computed exactly (only placed objects are): a rounded decimal is marked ≈. */
private fun formatLength(value: Double): String = approximateLabelText(value, MAX_MATH_DECIMAL_PLACES)
