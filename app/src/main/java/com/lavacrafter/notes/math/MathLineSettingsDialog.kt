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
import androidx.compose.ui.unit.dp

data class MathLineSettingsDraft(
    val nameText: String,
    val displayMode: MathMeasurementDisplayMode,
) {
    companion object {
        fun fromWidget(widget: MathWidget, line: GeoObject.LineSegment): MathLineSettingsDraft =
            MathLineSettingsDraft(line.label ?: widget.label.orEmpty(), widget.measurementDisplayMode)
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

    fun currentDraft() = MathLineSettingsDraft(nameText, displayMode)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                nameText = draft.nameText
            }
        }
    }

    val cleanName = nameText.trim().ifBlank { null }
    val updatedWidget = widget
        .withLineSegment(line.copy(label = cleanName))
        .copy(
            label = cleanName,
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                label = cleanName,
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
            Text(lineSettingsTitle(line.representation), style = MaterialTheme.typography.titleMedium)

            Text("显示标签", style = MaterialTheme.typography.labelLarge)
            LineSettingsModeRow(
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

            OutlinedTextField(
                value = nameText,
                onValueChange = {
                    nameText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("名称") },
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
                Text(if (value == current) "[$label]" else label)
            }
        }
    }
}

private fun lineSettingsTitle(representation: LineRepresentation): String {
    return when (representation) {
        LineRepresentation.SEGMENT -> "线段设置"
        LineRepresentation.RAY -> "射线设置"
        LineRepresentation.LINE -> "直线设置"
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
