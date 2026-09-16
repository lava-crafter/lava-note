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

data class MathCircleSettingsDraft(
    val radiusText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, circle: GeoObject.Circle): MathCircleSettingsDraft =
            MathCircleSettingsDraft(
                MathNumberFormatter.format(circle.preciseRadius, MAX_MATH_DECIMAL_PLACES),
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

    val preciseRadiusValue = evaluateMathConstant(radiusText)
    val radiusValue = preciseRadiusValue?.toFloat()
    val hasValidRadius = preciseRadiusValue != null && preciseRadiusValue > 0.0
    val updatedCircle = if (isRadiusCircle && hasValidRadius) {
        circle.copy(radius = radiusValue!!, color = colorArgb, preciseRadius = preciseRadiusValue)
    } else {
        circle.copy(color = colorArgb)
    }
    val updatedWidget = widget
        .withCircle(updatedCircle)
        .copy(
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                circleRadius = if (isRadiusCircle && hasValidRadius) preciseRadiusValue else widget.dependency.circleRadius,
                colorArgb = colorArgb,
                circleRadiusPointX = if (isRadiusCircle && hasValidRadius) null else widget.dependency.circleRadiusPointX,
                circleRadiusPointY = if (isRadiusCircle && hasValidRadius) null else widget.dependency.circleRadiusPointY,
                measurementDisplayMode = displayMode
            )
        )
    val isDirty = updatedWidget != widget
    val canConfirm = if (isRadiusCircle) hasValidRadius && isDirty else isDirty

    LaunchedEffect(updatedWidget, canConfirm, isDirty) {
        onDraftChange(updatedWidget)
        onDraftStateChange(currentDraft())
        onPreviewChange(if (canConfirm && isDirty) updatedWidget.asPreview() else null)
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

            OutlinedTextField(
                value = radiusText,
                onValueChange = {
                    radiusText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_radius_value)) },
                supportingText = { MathNumericSupportingText(radiusText, positive = true) },
                singleLine = true,
                enabled = isRadiusCircle,
                isError = isRadiusCircle && !hasValidRadius,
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
    updatedObjects[circleIndex] = circle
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
