// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.math.compute.MathNumericInputs
import com.lavacrafter.notes.math.compute.rememberMathNumericInputs

data class MathPointSettingsDraft(
    val xText: String,
    val yText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, point: GeoObject.Point): MathPointSettingsDraft =
            if (point.constraintLineOrNull() != null) {
                // A point on a line is edited through its guess, which is projected onto the line.
                val guess = widget.constrainedPointGuess(point)
                MathPointSettingsDraft(
                    widget.dependency?.scalarInputs?.get("pointX")?.rawFor(guess.x) ?: editableMathDouble(guess.x),
                    widget.dependency?.scalarInputs?.get("pointY")?.rawFor(guess.y) ?: editableMathDouble(guess.y),
                    widget.measurementDisplayMode,
                    point.color,
                )
            } else MathPointSettingsDraft(
                point.metadata?.scalarInputs?.get("x")?.rawFor(point.x) ?: widget.dependency?.scalarInputs?.get("pointX")?.rawFor(point.x) ?: editableMathDouble(point.x),
                point.metadata?.scalarInputs?.get("y")?.rawFor(point.y) ?: widget.dependency?.scalarInputs?.get("pointY")?.rawFor(point.y) ?: editableMathDouble(point.y),
                widget.measurementDisplayMode,
                point.color,
            )
    }
}

@Composable
fun MathPointSettingsDialog(
    visible: Boolean,
    widget: MathWidget?,
    onPreviewChange: (MathWidget?) -> Unit,
    onDraftChange: (MathWidget?) -> Unit = {},
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (MathWidget) -> Unit,
    modifier: Modifier = Modifier,
    retainedDraft: MathPointSettingsDraft? = null,
    onDraftStateChange: (MathPointSettingsDraft?) -> Unit = {},
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
) {
    if (!visible || widget == null) {
        LaunchedEffect(visible, widget) {
            onPreviewChange(null)
        }
        return
    }

    val point = widget.firstPointOrNull() ?: return
    val initialDraft = retainedDraft ?: MathPointSettingsDraft.fromWidget(widget, point)
    var xText by remember(widget.id) { mutableStateOf(initialDraft.xText) }
    var yText by remember(widget.id) { mutableStateOf(initialDraft.yText) }
    var displayMode by remember(widget.id) { mutableStateOf(initialDraft.displayMode) }
    var colorArgb by remember(widget.id) { mutableStateOf(initialDraft.colorArgb) }

    fun currentDraft() = MathPointSettingsDraft(xText, yText, displayMode, colorArgb)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                xText = draft.xText
                yText = draft.yText
                displayMode = draft.displayMode
                colorArgb = draft.colorArgb
            }
        }
    }

    val numbers = rememberMathNumericInputs(listOf(xText, yText), nativeNumericProjections(
        mapOf("x" to xText, "y" to yText), mapOf("x" to point.x, "y" to point.y)))
    val updatedWidget = widget.applyPointSettingsDraft(currentDraft(), numbers)
    val isDirty = updatedWidget != null && updatedWidget != widget

    LaunchedEffect(xText, yText, displayMode, colorArgb, updatedWidget) {
        onDraftStateChange(currentDraft())
        onDraftChange(updatedWidget)
        onPreviewChange(if (isDirty) updatedWidget?.asPreview() else null)
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 8.dp,
        shadowElevation = 14.dp,
        modifier = modifier
            .padding(12.dp)
            .widthIn(min = 260.dp, max = 360.dp)
            .heightIn(max = 460.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.math_point_settings_title), style = MaterialTheme.typography.titleMedium)
            // How a zero, extremum or crossing was solved comes first: the coordinate fields hold machine values.
            point.solutionInfo()?.let { info -> MathSolutionSummary(point, info) }

            MathElementColorPicker(colorArgb, { colorArgb = it }, colorPresets)

            Text(stringResource(R.string.math_point_coordinate_display), style = MaterialTheme.typography.labelLarge)
            PointSettingsModeRow(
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
                value = xText,
                onValueChange = {
                    xText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_x)) },
                supportingText = { MathNumericSupportingText(xText, numbers, coordinate = true) },
                singleLine = true,
                isError = numbers.ready && !numbers.unavailable && numbers.coordinate(xText) == null,
                modifier = Modifier.fillMaxWidth()
            )
            com.lavacrafter.notes.math.input.MathTextField(
                value = yText,
                onValueChange = {
                    yText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_y)) },
                supportingText = { MathNumericSupportingText(yText, numbers, coordinate = true) },
                singleLine = true,
                isError = numbers.ready && !numbers.unavailable && numbers.coordinate(yText) == null,
                modifier = Modifier.fillMaxWidth()
            )
            if (widget.firstPointOrNull()?.constraintLineOrNull() != null) {
                Text(stringResource(R.string.math_point_constrained_hint), style = MaterialTheme.typography.bodySmall)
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
                            val latest = widget.applyPointSettingsDraft(currentDraft(), numbers)
                            if (latest != null && latest == updatedWidget) {
                                onDraftStateChange(null)
                                onDraftChange(null)
                                onPreviewChange(null)
                                onConfirm(latest)
                            }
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
private fun <T> PointSettingsModeRow(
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
                Text(
                    if (value == current) {
                        stringResource(R.string.math_selected_option, label)
                    } else {
                        label
                    }
                )
            }
        }
    }
}

private fun MathWidget.firstPointOrNull(): GeoObject.Point? {
    return geoObjects.firstOrNull { it is GeoObject.Point } as? GeoObject.Point
}

private fun MathWidget.withPoint(point: GeoObject.Point): MathWidget {
    val pointIndex = geoObjects.indexOfFirst { it is GeoObject.Point }
    if (pointIndex < 0) {
        return this
    }
    val updatedObjects = geoObjects.toMutableList()
    val previous = updatedObjects[pointIndex] as GeoObject.Point
    updatedObjects[pointIndex] = point
    if (previous.x.toBits() == point.x.toBits() && previous.y.toBits() == point.y.toBits()) return copy(geoObjects = updatedObjects)
    return copy(
        geoObjects = updatedObjects,
        contentViewport = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: contentViewport,
        bounds = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: bounds
    )
}

/** The guess a point constrained to a line was placed from (its own position when none is known). */
internal fun MathWidget.constrainedPointGuess(point: GeoObject.Point): MathPoint =
    MathPoint(dependency?.pointX ?: point.x, dependency?.pointY ?: point.y)

internal fun MathWidget.applyPointSettingsDraft(draft: MathPointSettingsDraft, numbers: MathNumericInputs): MathWidget? {
    val point = firstPointOrNull() ?: return null
    val original = MathPointSettingsDraft.fromWidget(this, point)
    val changedX = draft.xText != original.xText
    val changedY = draft.yText != original.yText
    if (point.constraintLineOrNull() != null) {
        // Typed coordinates are the guess; the point stays on its line at the guess's projection.
        // An unchanged component keeps its previous guess and typed input, so it stays exact.
        val previous = constrainedPointGuess(point)
        val x = if (!changedX) previous.x else numbers.coordinate(draft.xText)?.doubleValue ?: return null
        val y = if (!changedY) previous.y else numbers.coordinate(draft.yText)?.doubleValue ?: return null
        val inputs = linkedMapOf<String, MathScalarInput?>()
        if (changedX) inputs["pointX"] = numbers.source(draft.xText) ?: return null
        if (changedY) inputs["pointY"] = numbers.source(draft.yText) ?: return null
        val guided = if (!changedX && !changedY) this else withConstrainedPointGuess(geoObjects.indexOf(point), MathPoint(x, y), inputs)
        val moved = guided.firstPointOrNull()!!.copy(color = draft.colorArgb)
        return guided.withPoint(moved).copy(
            measurementDisplayMode = draft.displayMode,
            dependency = guided.dependency?.copy(colorArgb = draft.colorArgb, measurementDisplayMode = draft.displayMode),
        )
    }
    val x = if (!changedX) point.x else numbers.coordinate(draft.xText)?.doubleValue ?: return null
    val y = if (!changedY) point.y else numbers.coordinate(draft.yText)?.doubleValue ?: return null
    val inputs = point.metadata?.scalarInputs.orEmpty().toMutableMap()
    if (changedX) inputs["x"] = numbers.source(draft.xText) ?: return null
    if (changedY) inputs["y"] = numbers.source(draft.yText) ?: return null
    val metadata = if (!changedX && !changedY) point.metadata else
        (point.metadata ?: MathObjectMetadata(java.util.UUID.nameUUIDFromBytes("$id/point".toByteArray()).toString())).copy(scalarInputs = inputs)
    val updatedPoint = point.copy(x = x, y = y, color = draft.colorArgb, metadata = metadata)
    val definitionInputs = dependency?.scalarInputs.orEmpty().toMutableMap()
    if (changedX) definitionInputs["pointX"] = inputs.getValue("x")
    if (changedY) definitionInputs["pointY"] = inputs.getValue("y")
    return withPoint(updatedPoint).copy(
        measurementDisplayMode = draft.displayMode,
        dependency = dependency?.copy(pointX = if (changedX) x else dependency.pointX,
            pointY = if (changedY) y else dependency.pointY, colorArgb = draft.colorArgb,
            measurementDisplayMode = draft.displayMode, scalarInputs = definitionInputs),
    )
}

/** P7-C3: how a zero, extremum or crossing point was solved: the set's status, exact value, residual and exclusions. */
@Composable
private fun MathSolutionSummary(point: GeoObject.Point, info: MathSolutionInfo) {
    val x = point.exactValue("x"); val y = point.exactValue("y")
    val exact = x?.status == com.lavacrafter.notes.data.math.MathCalculationStatus.EXACT && y?.status == com.lavacrafter.notes.data.math.MathCalculationStatus.EXACT
    Column(Modifier.testTag("math_point_solution"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(when (info.status) {
            MathSolutionStatus.COMPLETE -> if (exact) stringResource(R.string.math_solution_complete_exact, info.count)
                else stringResource(R.string.math_solution_complete_approximate, info.count)
            MathSolutionStatus.PARTIAL -> stringResource(R.string.math_solution_partial, info.count)
            MathSolutionStatus.NUMERIC -> stringResource(R.string.math_solution_numeric)
        }, style = MaterialTheme.typography.bodySmall)
        if (exact) Text(stringResource(R.string.math_solution_exact_point, x!!.value!!.displayText(), y!!.value!!.displayText()),
            style = MaterialTheme.typography.bodySmall)
        info.residual?.let { Text(stringResource(R.string.math_solution_residual, String.format(java.util.Locale.ROOT, "%.1e", it)),
            style = MaterialTheme.typography.bodySmall) }
        val excluded = info.excluded.mapNotNull { calculation ->
            (calculation.value?.takeIf { calculation.status == com.lavacrafter.notes.data.math.MathCalculationStatus.EXACT }?.displayText()
                ?: calculation.approximation)?.let { "${info.variable} ≠ $it" }
        }
        if (excluded.isNotEmpty()) Text(stringResource(R.string.math_solution_conditions, excluded.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
    }
}
