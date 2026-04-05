package com.lavacrafter.lavanote.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

@Composable
fun MathEditorDialog(
    visible: Boolean,
    widgets: List<MathWidget>,
    selectedWidgetIndex: Int?,
    viewportCenter: Offset,
    initialOperation: MathEditorOperation,
    onDismiss: () -> Unit,
    onCreateWidgets: (List<MathWidget>) -> Unit
) {
    if (!visible) {
        return
    }

    var operation by remember(initialOperation) { mutableStateOf(initialOperation) }
    var isOperationMenuExpanded by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var expression by remember { mutableStateOf("sin(x)") }
    var variableName by remember { mutableStateOf("x") }
    var guessX by remember { mutableStateOf(viewportCenter.x.toString()) }
    var guessY by remember { mutableStateOf(viewportCenter.y.toString()) }
    var frameWidth by remember { mutableStateOf("640") }
    var frameHeight by remember { mutableStateOf("420") }
    var nDivision by remember { mutableStateOf("2") }
    var angleValue by remember { mutableStateOf("30") }
    var useRadians by remember { mutableStateOf(false) }
    var axisStartX by remember { mutableStateOf((viewportCenter.x - 120f).toString()) }
    var axisStartY by remember { mutableStateOf(viewportCenter.y.toString()) }
    var axisEndX by remember { mutableStateOf((viewportCenter.x + 120f).toString()) }
    var axisEndY by remember { mutableStateOf(viewportCenter.y.toString()) }
    var gridVisible by remember { mutableStateOf(true) }
    var axisVisible by remember { mutableStateOf(true) }

    val request = MathEditorRequest(
        operation = operation,
        center = viewportCenter,
        expression = expression,
        variableName = variableName,
        label = label.trim().ifBlank { null },
        frameWidthPx = frameWidth.toFloatOrNull() ?: 640f,
        frameHeightPx = frameHeight.toFloatOrNull() ?: 420f,
        guess = guessX.toFloatOrNull()?.let { x ->
            guessY.toFloatOrNull()?.let { y -> Offset(x, y) }
        },
        n = nDivision.toIntOrNull()?.coerceAtLeast(2) ?: 2,
        angle = angleValue.toFloatOrNull() ?: 0f,
        useRadians = useRadians,
        axisStart = axisStartX.toFloatOrNull()?.let { x ->
            axisStartY.toFloatOrNull()?.let { y -> Offset(x, y) }
        },
        axisEnd = axisEndX.toFloatOrNull()?.let { x ->
            axisEndY.toFloatOrNull()?.let { y -> Offset(x, y) }
        },
        selectedWidgetIndex = selectedWidgetIndex,
        gridVisible = gridVisible,
        axisVisible = axisVisible
    )

    val previewWidgets = buildMathWidgetsFromRequest(request, widgets)
    val canPreview = previewWidgets.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleFor(operation)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("在子画布中创建或计算数学对象。", style = MaterialTheme.typography.bodyMedium)

                BoxedOperationMenu(
                    operation = operation,
                    onOperationChange = { operation = it },
                    expanded = isOperationMenuExpanded,
                    onExpandedChange = { isOperationMenuExpanded = it }
                )

                if (operation in setOf(MathEditorOperation.NEW_PAGE, MathEditorOperation.FUNCTION)) {
                    OutlinedTextField(
                        value = frameWidth,
                        onValueChange = { frameWidth = it },
                        label = { Text("宽度") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = frameHeight,
                        onValueChange = { frameHeight = it },
                        label = { Text("高度") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.FUNCTION) {
                    OutlinedTextField(
                        value = expression,
                        onValueChange = { expression = it },
                        label = { Text("LaTeX / 方程") },
                        singleLine = false,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = variableName,
                        onValueChange = { variableName = it.ifBlank { "x" } },
                        label = { Text("变量名") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation in setOf(
                        MathEditorOperation.INTERSECTION,
                        MathEditorOperation.ZERO,
                        MathEditorOperation.EXTREMUM_MIN,
                        MathEditorOperation.EXTREMUM_MAX,
                        MathEditorOperation.MIDPOINT,
                        MathEditorOperation.N_DIVISION,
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
                    OutlinedTextField(
                        value = guessX,
                        onValueChange = { guessX = it },
                        label = { Text("猜测 X / 参考 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = guessY,
                        onValueChange = { guessY = it },
                        label = { Text("猜测 Y / 参考 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.N_DIVISION) {
                    OutlinedTextField(
                        value = nDivision,
                        onValueChange = { nDivision = it.filter { ch -> ch.isDigit() } },
                        label = { Text("n 等分") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.ROTATE) {
                    OutlinedTextField(
                        value = angleValue,
                        onValueChange = { angleValue = it },
                        label = { Text("角度") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useRadians, onCheckedChange = { useRadians = it })
                        Text("使用弧度制")
                    }
                }

                if (operation == MathEditorOperation.MIRROR_AXIS) {
                    OutlinedTextField(
                        value = axisStartX,
                        onValueChange = { axisStartX = it },
                        label = { Text("轴起点 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = axisStartY,
                        onValueChange = { axisStartY = it },
                        label = { Text("轴起点 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = axisEndX,
                        onValueChange = { axisEndX = it },
                        label = { Text("轴终点 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = axisEndY,
                        onValueChange = { axisEndY = it },
                        label = { Text("轴终点 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation in setOf(MathEditorOperation.NEW_PAGE, MathEditorOperation.FUNCTION)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = gridVisible, onCheckedChange = { gridVisible = it })
                        Text("显示网格")
                        Spacer(modifier = androidx.compose.ui.Modifier.padding(start = 12.dp))
                        Checkbox(checked = axisVisible, onCheckedChange = { axisVisible = it })
                        Text("显示坐标轴")
                    }
                }

                if (!canPreview) {
                    Text(
                        text = "当前操作需要至少一个已有图元。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (previewWidgets.isNotEmpty()) {
                        onCreateWidgets(previewWidgets)
                    }
                    onDismiss()
                },
                enabled = canPreview
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun BoxedOperationMenu(
    operation: MathEditorOperation,
    onOperationChange: (MathEditorOperation) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
) {
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { onExpandedChange(true) }) {
            Text(operationLabel(operation))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            MathEditorOperation.entries.forEach { entry ->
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

private fun titleFor(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> "新页面"
        MathEditorOperation.POINT -> "添加点"
        MathEditorOperation.LINE -> "添加线段"
        MathEditorOperation.CIRCLE -> "添加圆"
        MathEditorOperation.FUNCTION -> "函数 / 方程"
        MathEditorOperation.INTERSECTION -> "交点"
        MathEditorOperation.ZERO -> "零点"
        MathEditorOperation.EXTREMUM_MIN -> "极小值"
        MathEditorOperation.EXTREMUM_MAX -> "极大值"
        MathEditorOperation.MIDPOINT -> "中点"
        MathEditorOperation.N_DIVISION -> "n 等分点"
        MathEditorOperation.PARALLEL -> "平行线"
        MathEditorOperation.PERPENDICULAR -> "垂线"
        MathEditorOperation.PERPENDICULAR_BISECTOR -> "中垂线"
        MathEditorOperation.EXTEND_LINE -> "延长线"
        MathEditorOperation.TANGENT -> "切线"
        MathEditorOperation.ANGLE_BISECTOR -> "角平分线"
        MathEditorOperation.ROTATE -> "旋转"
        MathEditorOperation.MIRROR_CENTER -> "中心对称"
        MathEditorOperation.MIRROR_AXIS -> "轴对称"
    }
}

private fun operationLabel(operation: MathEditorOperation): String {
    return when (operation) {
        MathEditorOperation.NEW_PAGE -> "新页面"
        MathEditorOperation.POINT -> "点"
        MathEditorOperation.LINE -> "线段"
        MathEditorOperation.CIRCLE -> "圆"
        MathEditorOperation.FUNCTION -> "函数 / 方程"
        MathEditorOperation.INTERSECTION -> "交点"
        MathEditorOperation.ZERO -> "零点"
        MathEditorOperation.EXTREMUM_MIN -> "极小值"
        MathEditorOperation.EXTREMUM_MAX -> "极大值"
        MathEditorOperation.MIDPOINT -> "中点"
        MathEditorOperation.N_DIVISION -> "n 等分点"
        MathEditorOperation.PARALLEL -> "平行线"
        MathEditorOperation.PERPENDICULAR -> "垂线"
        MathEditorOperation.PERPENDICULAR_BISECTOR -> "中垂线"
        MathEditorOperation.EXTEND_LINE -> "延长线"
        MathEditorOperation.TANGENT -> "切线"
        MathEditorOperation.ANGLE_BISECTOR -> "角平分线"
        MathEditorOperation.ROTATE -> "旋转"
        MathEditorOperation.MIRROR_CENTER -> "中心对称"
        MathEditorOperation.MIRROR_AXIS -> "轴对称"
    }
}
