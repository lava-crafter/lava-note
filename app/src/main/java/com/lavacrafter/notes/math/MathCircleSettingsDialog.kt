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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot
import com.lavacrafter.notes.math.compute.MathNumericInputs
import com.lavacrafter.notes.math.compute.rememberMathNumericInputs

data class MathCircleSettingsDraft(
    val radiusText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, circle: GeoObject.Circle): MathCircleSettingsDraft =
            MathCircleSettingsDraft(
                circle.metadata?.scalarInputs?.get("radius")?.rawFor(circle.radius) ?: widget.dependency?.scalarInputs?.get("circleRadius")?.rawFor(circle.radius) ?: editableMathDouble(circle.radius),
                widget.measurementDisplayMode,
                circle.color,
            )
    }
}

@Composable
fun MathCircleSettingsDialog(
    visible: Boolean,
    widget: MathWidget?,
    onPreviewChange: (MathWidget?) -> Unit,
    onDraftChange: (MathWidget?) -> Unit = {},
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (MathWidget) -> Unit,
    modifier: Modifier = Modifier,
    retainedDraft: MathCircleSettingsDraft? = null,
    onDraftStateChange: (MathCircleSettingsDraft?) -> Unit = {},
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
) {
    if (!visible || widget == null) {
        LaunchedEffect(visible, widget) {
            onPreviewChange(null)
        }
        return
    }

    val circle = widget.firstCircleOrNull() ?: return
    val circleMode = widget.dependency
        ?.takeIf { it.operation == MathEditorOperation.CIRCLE }
        ?.circleMode
        ?: MathCircleDefinitionMode.RADIUS
    val isRadiusCircle = circleMode == MathCircleDefinitionMode.RADIUS

    val initialDraft = retainedDraft ?: MathCircleSettingsDraft.fromWidget(widget, circle)
    var displayMode by remember(widget.id) { mutableStateOf(initialDraft.displayMode) }
    var radiusText by remember(widget.id) { mutableStateOf(initialDraft.radiusText) }
    var colorArgb by remember(widget.id) { mutableStateOf(initialDraft.colorArgb) }

    fun currentDraft() = MathCircleSettingsDraft(radiusText, displayMode, colorArgb)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                radiusText = draft.radiusText
                colorArgb = draft.colorArgb
            }
        }
    }

    val numbers = rememberMathNumericInputs(if (isRadiusCircle) listOf(radiusText) else emptyList(),
        nativeNumericProjections(mapOf("radius" to radiusText), mapOf("radius" to circle.radius)))
    val updatedWidget = widget.applyCircleSettingsDraft(currentDraft(), numbers)
    val isDirty = updatedWidget != null && updatedWidget != widget
    val canConfirm = isDirty

    LaunchedEffect(radiusText, displayMode, colorArgb, updatedWidget) {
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
            .widthIn(min = 260.dp, max = 360.dp)
            .heightIn(max = 440.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.math_circle_settings_title), style = MaterialTheme.typography.titleMedium)
            MathElementColorPicker(colorArgb, { colorArgb = it }, colorPresets)
            Text(
                text = stringResource(
                    if (isRadiusCircle) {
                        R.string.math_circle_current_mode_radius
                    } else {
                        R.string.math_circle_current_mode_three_point
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(stringResource(R.string.math_display_labels), style = MaterialTheme.typography.labelLarge)
            CircleSettingsModeRow(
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
                value = radiusText,
                onValueChange = {
                    radiusText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_radius_value)) },
                supportingText = { MathNumericSupportingText(radiusText, numbers, positive = true) },
                singleLine = true,
                enabled = isRadiusCircle,
                isError = isRadiusCircle && numbers.ready && !numbers.unavailable && (numbers.scalar(radiusText)?.doubleValue ?: -1.0) <= 0.0,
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
                        enabled = canConfirm,
                        onClick = {
                            val latest = widget.applyCircleSettingsDraft(currentDraft(), numbers)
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
private fun <T> CircleSettingsModeRow(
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

private fun MathWidget.withCircle(circle: GeoObject.Circle): MathWidget {
    val circleIndex = geoObjects.indexOfFirst { it is GeoObject.Circle }
    if (circleIndex < 0) {
        return this
    }
    val updatedObjects = geoObjects.toMutableList()
    val previous = updatedObjects[circleIndex] as GeoObject.Circle
    updatedObjects[circleIndex] = circle
    if (previous.radius.toBits() == circle.radius.toBits()) return copy(geoObjects = updatedObjects)
    val updatedBounds = calculateMathWidgetBounds(updatedObjects)?.expanded(48f)
    return copy(
        geoObjects = updatedObjects,
        contentViewport = updatedBounds ?: contentViewport,
        bounds = updatedBounds ?: bounds
    )
}

private fun MathWidget.firstCircleOrNull(): GeoObject.Circle? {
    return geoObjects.firstOrNull { it is GeoObject.Circle } as? GeoObject.Circle
}

internal fun MathWidget.applyCircleSettingsDraft(draft: MathCircleSettingsDraft, numbers: MathNumericInputs): MathWidget? {
    val circle = firstCircleOrNull() ?: return null
    val isRadius = dependency?.takeIf { it.operation == MathEditorOperation.CIRCLE }?.circleMode != MathCircleDefinitionMode.THREE_POINT
    val changed = isRadius && draft.radiusText != MathCircleSettingsDraft.fromWidget(this, circle).radiusText
    val radius = if (!changed) circle.radius else numbers.scalar(draft.radiusText, 0.0..MAX_MATH_DOCUMENT_COORDINATE)?.doubleValue?.takeIf { it > 0.0 } ?: return null
    val input = if (changed) numbers.source(draft.radiusText) ?: return null else null
    val metadata = if (!changed) circle.metadata else
        (circle.metadata ?: MathObjectMetadata(java.util.UUID.nameUUIDFromBytes("$id/circle".toByteArray()).toString())).copy(
            scalarInputs = circle.metadata?.scalarInputs.orEmpty() + ("radius" to input!!))
    return withCircle(circle.copy(radius = radius, color = draft.colorArgb, metadata = metadata)).copy(
        measurementDisplayMode = draft.displayMode,
        dependency = dependency?.copy(circleRadius = if (changed) radius else dependency.circleRadius,
            colorArgb = draft.colorArgb, measurementDisplayMode = draft.displayMode,
            circleRadiusPointX = if (changed) null else dependency.circleRadiusPointX,
            circleRadiusPointY = if (changed) null else dependency.circleRadiusPointY,
            scalarInputs = dependency.scalarInputs + if (input == null) emptyMap() else mapOf("circleRadius" to input)),
    )
}
