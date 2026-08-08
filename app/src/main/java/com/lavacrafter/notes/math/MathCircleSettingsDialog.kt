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

data class MathCircleSettingsDraft(
    val radiusText: String,
    val displayMode: MathMeasurementDisplayMode,
) {
    companion object {
        fun fromWidget(widget: MathWidget, circle: GeoObject.Circle): MathCircleSettingsDraft =
            MathCircleSettingsDraft(circle.radius.toString(), widget.measurementDisplayMode)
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

    fun currentDraft() = MathCircleSettingsDraft(radiusText, displayMode)

    LaunchedEffect(retainedDraft, widget.id) {
        retainedDraft?.let { draft ->
            if (draft != currentDraft()) {
                displayMode = draft.displayMode
                radiusText = draft.radiusText
            }
        }
    }

    val radiusValue = radiusText.toFloatOrNull()
    val hasValidRadius = radiusValue != null && radiusValue > 0f
    val updatedCircle = if (isRadiusCircle && hasValidRadius) {
        circle.copy(radius = radiusValue)
    } else {
        circle
    }
    val updatedWidget = widget
        .withCircle(updatedCircle)
        .copy(
            measurementDisplayMode = displayMode,
            dependency = widget.dependency?.copy(
                circleRadius = if (isRadiusCircle && hasValidRadius) radiusValue else widget.dependency.circleRadius,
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
            Text("圆设置", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "当前模式：${if (isRadiusCircle) "半径圆" else "三点圆"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text("显示标签", style = MaterialTheme.typography.labelLarge)
            CircleSettingsModeRow(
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
                value = radiusText,
                onValueChange = {
                    radiusText = it
                    onDraftStateChange(currentDraft())
                },
                label = { Text("半径值") },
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
                        enabled = canConfirm,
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
                Text(if (value == current) "[$label]" else label)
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
