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

data class MathPointSettingsDraft(
    val xText: String,
    val yText: String,
    val displayMode: MathMeasurementDisplayMode,
) {
    companion object {
        fun fromWidget(widget: MathWidget, point: GeoObject.Point): MathPointSettingsDraft =
            MathPointSettingsDraft(point.x.toString(), point.y.toString(), widget.measurementDisplayMode)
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

    fun currentDraft() = MathPointSettingsDraft(xText, yText, displayMode)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                xText = draft.xText
                yText = draft.yText
                displayMode = draft.displayMode
            }
        }
    }

    val updatedPoint = point.copy(
        x = xText.toFloatOrNull() ?: point.x,
        y = yText.toFloatOrNull() ?: point.y
    )
    val updatedWidget = widget.withPoint(updatedPoint).copy(measurementDisplayMode = displayMode)
    val hasValidCoordinates = xText.toFloatOrNull() != null && yText.toFloatOrNull() != null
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
            Text("点设置", style = MaterialTheme.typography.titleMedium)

            Text("坐标显示", style = MaterialTheme.typography.labelLarge)
            PointSettingsModeRow(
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
                value = xText,
                onValueChange = {
                    xText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("X") },
                singleLine = true,
                isError = xText.toFloatOrNull() == null,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = yText,
                onValueChange = {
                    yText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("Y") },
                singleLine = true,
                isError = yText.toFloatOrNull() == null,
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
                        enabled = hasValidCoordinates && isDirty,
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
                Text(if (value == current) "[$label]" else label)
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
