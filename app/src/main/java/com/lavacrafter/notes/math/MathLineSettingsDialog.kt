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

data class MathLineSettingsDraft(
    val nameText: String,
    val displayMode: MathMeasurementDisplayMode,
    val colorArgb: Int = android.graphics.Color.BLACK,
) {
    companion object {
        fun fromWidget(widget: MathWidget, line: GeoObject.LineSegment): MathLineSettingsDraft =
            MathLineSettingsDraft(line.label ?: widget.label.orEmpty(), widget.measurementDisplayMode, line.color)
    }
}

@Composable
fun MathLineSettingsDialog(
    visible: Boolean,
    widget: MathWidget?,
    onPreviewChange: (MathWidget?) -> Unit,
    onDraftChange: (MathWidget?) -> Unit = {},
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (MathWidget) -> Unit,
    modifier: Modifier = Modifier,
    retainedDraft: MathLineSettingsDraft? = null,
    onDraftStateChange: (MathLineSettingsDraft?) -> Unit = {},
    colorPresets: List<Int> = QuickColorSettingsSnapshot.DefaultPenColors,
) {
    if (!visible || widget == null) {
        LaunchedEffect(visible, widget) {
            onPreviewChange(null)
        }
        return
    }

    val line = widget.firstLineSegmentOrNull() ?: return
    val initialDraft = retainedDraft ?: MathLineSettingsDraft.fromWidget(widget, line)
    var displayMode by remember(widget.id) { mutableStateOf(initialDraft.displayMode) }
    var nameText by remember(widget.id) { mutableStateOf(initialDraft.nameText) }
    var colorArgb by remember(widget.id) { mutableStateOf(initialDraft.colorArgb) }

    fun currentDraft() = MathLineSettingsDraft(nameText, displayMode, colorArgb)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                nameText = draft.nameText
                colorArgb = draft.colorArgb
            }
        }
    }

    val cleanName = nameText.trim().ifBlank { null }
    val updatedWidget = widget
        .withLineSegment(line.copy(label = cleanName, color = colorArgb))
        .copy(
            label = cleanName,
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                label = cleanName,
                colorArgb = colorArgb,
                measurementDisplayMode = displayMode
            )
        )
    val isDirty = updatedWidget != widget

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
            .heightIn(max = 420.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                stringResource(
                    R.string.math_line_settings_title,
                    stringResource(lineSettingsRepresentationResId(line.representation)),
                ),
                style = MaterialTheme.typography.titleMedium,
            )

            MathElementColorPicker(colorArgb, { colorArgb = it }, colorPresets)

            Text(stringResource(R.string.math_display_labels), style = MaterialTheme.typography.labelLarge)
            LineSettingsModeRow(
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
                value = nameText,
                onValueChange = {
                    nameText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text(stringResource(R.string.math_name)) },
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
private fun <T> LineSettingsModeRow(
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

private fun lineSettingsRepresentationResId(representation: LineRepresentation): Int {
    return when (representation) {
        LineRepresentation.SEGMENT -> R.string.math_line_mode_segment
        LineRepresentation.RAY -> R.string.math_line_mode_ray
        LineRepresentation.LINE -> R.string.math_line_mode_line
    }
}

private fun MathWidget.withLineSegment(line: GeoObject.LineSegment): MathWidget {
    val lineIndex = geoObjects.indexOfFirst { it is GeoObject.LineSegment }
    if (lineIndex < 0) {
        return this
    }
    val updatedObjects = geoObjects.toMutableList()
    updatedObjects[lineIndex] = line
    return copy(geoObjects = updatedObjects)
}
