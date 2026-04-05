package com.lavacrafter.lavanote.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.window.Dialog

@Composable
fun MathEditorDialog(
    visible: Boolean,
    widgets: List<MathWidget>,
    selectedWidgetIndex: Int?,
    workspaceOrigin: Offset,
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
    val dependencyGroupId = remember(operation) { nextMathDependencyGroupId() }
    var pointX by remember { mutableStateOf(workspaceOrigin.x.toString()) }
    var pointY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var lineStartX by remember { mutableStateOf((workspaceOrigin.x - 120f).toString()) }
    var lineStartY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var lineEndX by remember { mutableStateOf((workspaceOrigin.x + 120f).toString()) }
    var lineEndY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var circleCenterX by remember { mutableStateOf(workspaceOrigin.x.toString()) }
    var circleCenterY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var circleRadius by remember { mutableStateOf("90") }
    var guessX by remember { mutableStateOf(workspaceOrigin.x.toString()) }
    var guessY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var searchRadius by remember { mutableStateOf("250") }
    var frameWidth by remember { mutableStateOf("640") }
    var frameHeight by remember { mutableStateOf("420") }
    var nDivision by remember { mutableStateOf("2") }
    var angleValue by remember { mutableStateOf("30") }
    var useRadians by remember { mutableStateOf(false) }
    var axisStartX by remember { mutableStateOf((workspaceOrigin.x - 120f).toString()) }
    var axisStartY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var axisEndX by remember { mutableStateOf((workspaceOrigin.x + 120f).toString()) }
    var axisEndY by remember { mutableStateOf(workspaceOrigin.y.toString()) }
    var gridVisible by remember { mutableStateOf(true) }
    var axisVisible by remember { mutableStateOf(true) }

    val request = MathEditorRequest(
        operation = operation,
        center = workspaceOrigin,
        dependencyGroupId = dependencyGroupId,
        point = pointX.toFloatOrNull()?.let { x -> pointY.toFloatOrNull()?.let { y -> Offset(x, y) } },
        lineStart = lineStartX.toFloatOrNull()?.let { x -> lineStartY.toFloatOrNull()?.let { y -> Offset(x, y) } },
        lineEnd = lineEndX.toFloatOrNull()?.let { x -> lineEndY.toFloatOrNull()?.let { y -> Offset(x, y) } },
        circleCenter = circleCenterX.toFloatOrNull()?.let { x -> circleCenterY.toFloatOrNull()?.let { y -> Offset(x, y) } },
        circleRadius = circleRadius.toFloatOrNull() ?: 90f,
        expression = expression,
        variableName = variableName,
        label = label.trim().ifBlank { null },
        frameWidthPx = frameWidth.toFloatOrNull() ?: 640f,
        frameHeightPx = frameHeight.toFloatOrNull() ?: 420f,
        guess = guessX.toFloatOrNull()?.let { x ->
            guessY.toFloatOrNull()?.let { y -> Offset(x, y) }
        },
        searchRadius = searchRadius.toFloatOrNull() ?: 250f,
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
    val hiddenToolbarOperations = setOf(
        MathEditorOperation.NEW_PAGE,
        MathEditorOperation.POINT,
        MathEditorOperation.LINE,
        MathEditorOperation.CIRCLE,
        MathEditorOperation.FUNCTION
    )
    val menuOperations = MathEditorOperation.entries.filterNot { it in hiddenToolbarOperations }

    Dialog(
        onDismissRequest = onDismiss,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            modifier = androidx.compose.ui.Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .heightIn(max = 820.dp)
                .padding(16.dp)
        ) {
            Column(
                modifier = androidx.compose.ui.Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(titleFor(operation), style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "配置后再放入页面。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("关闭")
                    }
                }

                HorizontalDivider()

                Text("工具", style = MaterialTheme.typography.labelLarge)
                BoxedOperationMenu(
                    operation = operation,
                    onOperationChange = { operation = it },
                    expanded = isOperationMenuExpanded,
                    onExpandedChange = { isOperationMenuExpanded = it },
                    operations = menuOperations
                )

                if (operation == MathEditorOperation.POINT) {
                    Text(
                        text = "点使用工作区坐标定义，不依赖屏幕位置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pointX,
                        onValueChange = { pointX = it },
                        label = { Text("坐标 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pointY,
                        onValueChange = { pointY = it },
                        label = { Text("坐标 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.LINE) {
                    Text(
                        text = "线由两个工作区坐标点定义。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = lineStartX,
                        onValueChange = { lineStartX = it },
                        label = { Text("起点 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lineStartY,
                        onValueChange = { lineStartY = it },
                        label = { Text("起点 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lineEndX,
                        onValueChange = { lineEndX = it },
                        label = { Text("终点 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lineEndY,
                        onValueChange = { lineEndY = it },
                        label = { Text("终点 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.CIRCLE) {
                    Text(
                        text = "圆由圆心坐标和半径定义。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = circleCenterX,
                        onValueChange = { circleCenterX = it },
                        label = { Text("圆心 X") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = circleCenterY,
                        onValueChange = { circleCenterY = it },
                        label = { Text("圆心 Y") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = circleRadius,
                        onValueChange = { circleRadius = it },
                        label = { Text("半径") },
                        singleLine = true,
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth()
                    )
                }

                if (operation == MathEditorOperation.NEW_PAGE) {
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
                    Text(
                        text = "函数会直接绘制在当前坐标系上，形状由解析式决定，不需要单独设置宽高。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    OutlinedTextField(
                        value = searchRadius,
                        onValueChange = { searchRadius = it.filter { ch -> ch.isDigit() || ch == '.' } },
                        label = { Text("搜索范围") },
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

                if (operation == MathEditorOperation.NEW_PAGE) {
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

                Row(
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            if (previewWidgets.isNotEmpty()) {
                                onCreateWidgets(previewWidgets)
                            }
                            onDismiss()
                        },
                        enabled = canPreview
                    ) {
                        Text("放入页面")
                    }
                }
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
