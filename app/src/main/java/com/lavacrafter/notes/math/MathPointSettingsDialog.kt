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

data class MathPointSettingsDraft(
    val xText: String,
    val yText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, point: GeoObject.Point): MathPointSettingsDraft =
            MathPointSettingsDraft(
                editableMathDouble(point.x),
                editableMathDouble(point.y),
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

    val parsedX = parseMathCoordinate(xText)
    val parsedY = parseMathCoordinate(yText)
    val updatedWidget = widget.applyPointSettingsDraft(currentDraft()) ?: widget
    val hasValidCoordinates = parsedX != null && parsedY != null
    val isDirty = hasValidCoordinates && updatedWidget != widget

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

            OutlinedTextField(
                value = xText,
                onValueChange = {
                    xText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_x)) },
                supportingText = { MathNumericSupportingText(xText, coordinate = true) },
                singleLine = true,
                isError = parseMathCoordinate(xText) == null,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = yText,
                onValueChange = {
                    yText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_y)) },
                supportingText = { MathNumericSupportingText(yText, coordinate = true) },
                singleLine = true,
                isError = parseMathCoordinate(yText) == null,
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
                        enabled = hasValidCoordinates && isDirty,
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
    updatedObjects[pointIndex] = point
    return copy(
        geoObjects = updatedObjects,
        contentViewport = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: contentViewport,
        bounds = calculateMathWidgetBounds(updatedObjects)?.expanded(48f) ?: bounds
    )
}

internal fun MathWidget.applyPointSettingsDraft(draft: MathPointSettingsDraft): MathWidget? {
    val point = firstPointOrNull() ?: return null
    val x = parseMathCoordinate(draft.xText)?.doubleValue ?: return null
    val y = parseMathCoordinate(draft.yText)?.doubleValue ?: return null
    val updatedPoint = point.copy(x = x, y = y, color = draft.colorArgb)
    return withPoint(updatedPoint).copy(
        measurementDisplayMode = draft.displayMode,
        dependency = dependency?.copy(
            pointX = x,
            pointY = y,
            colorArgb = draft.colorArgb,
            measurementDisplayMode = draft.displayMode,
        ),
    )
}
