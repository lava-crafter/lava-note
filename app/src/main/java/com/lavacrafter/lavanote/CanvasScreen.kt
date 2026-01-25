package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HistoryEdu
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.model.Brush

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CanvasScreen(
    drawingData: DrawingData,
    strokeManager: StrokeManager
) {
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    
    // 使用 ref 来持有 renderer，避免在 Compose 重组时丢失引用
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<Int>?>(null) }

    // 工具栏状态
    var selectedTool by remember { mutableStateOf(Tool.PEN) }
    var showTooltip by remember { mutableStateOf(false) }
    var hoveredToolName by remember { mutableStateOf<String?>(null) }

    // 简单的工具枚举
    val tools = listOf(
        ToolItem("Pen", Icons.Default.Edit, Tool.PEN),
        ToolItem("Brush", Icons.Default.Brush, Tool.BRUSH),
        ToolItem("Eraser", Icons.Default.Backspace, Tool.ERASER),
        ToolItem("Selector", Icons.Default.PanTool, Tool.SELECTOR),
        ToolItem("Shape", Icons.Default.HistoryEdu, Tool.SHAPE) // 示例图标
    )

    // 创建画笔（确保颜色不是透明的，否则看不见）
    val itemBrush = remember {
        androidx.graphics.opengl.egl.EGLConfigAttributes.Builder().build() // Dummy call if needed
        Brush.createWithColorInt(
            colorInt = Color.BLACK, // 确保这里是可见颜色
            size = 10f,
            epsilon = 0.1f
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    // 获取当前渲染器引用
                    val renderer = rendererRef.value ?: return@pointerInteropFilter false

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            val id = strokeManager.startStroke(event.x, event.y, event.eventTime, itemBrush)
                            inProgressStrokeId = id
                            // 立即渲染前台层，传入 id 作为参数
                            renderer.renderFrontBufferedLayer(id)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            // 安全获取当前 ID
                            inProgressStrokeId?.let { id ->
                                strokeManager.addToStroke(id, event)
                                renderer.renderFrontBufferedLayer(id)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            inProgressStrokeId?.let { id ->
                                val stroke = strokeManager.finishStroke(id, event)
                                if (stroke != null) {
                                    synchronized(drawingData.lock) {
                                        drawingData.undoStack.add(stroke)
                                        drawingData.redoStack.clear()
                                    }
                                    // 关键修复：提交当前笔迹到持久层
                                    renderer.commit()
                                }
                            }
                            // 安全置空
                            inProgressStrokeId = null
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            inProgressStrokeId?.let { id ->
                                strokeManager.cancelStroke(id)
                            }
                            inProgressStrokeId = null
                            // 如果取消，可能需要刷新一下界面去掉残留
                            renderer.renderMultiBufferedLayer(emptyList()) 
                            true
                        }
                        else -> false
                    }
                },
            factory = { context ->
                SurfaceView(context).apply {
                    // 关键修复：设置透明背景和层级，否则可能被遮挡
                    setZOrderOnTop(true)
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    
                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            param: Int // 这里的 param 就是我们在 renderFrontBufferedLayer 传入的 ID
                        ) {
                            // 关键修复：不要使用外部的 inProgressStrokeId!!
                            // 使用传入的 param (ID) 来获取笔迹，这是线程安全的
                            val stroke = strokeManager.getInProgressStroke(param)
                            if (stroke != null) {
                                strokeManager.drawStroke(canvas, stroke, itemBrush)
                            }
                        }

                        override fun onDrawMultiBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            params: Collection<Int> // commit() 时这里通常为空，或者包含需要重绘的 ID
                        ) {
                            // 关键修复：先清空画布，防止重影
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            
                            // 绘制所有历史笔迹
                            synchronized(drawingData.lock) {
                                for (stroke in drawingData.undoStack) {
                                    strokeManager.drawStroke(canvas, stroke, null)
                                }
                            }
                        }
                    }

                    // 初始化渲染器
                    rendererRef.value = CanvasFrontBufferedRenderer(this, callbacks)
                }
            }
        )

        // --- 底部工具栏 UI (保持原有逻辑，稍作优化) ---
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .background(ComposeColor(0xFF333333), shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Tools
                tools.forEach { toolItem ->
                    IconButton(
                        modifier = Modifier.toolHover(toolItem.name),
                        onClick = { selectedTool = toolItem.type }
                    ) {
                        Icon(
                            imageVector = toolItem.icon,
                            contentDescription = toolItem.name,
                            tint = if (selectedTool == toolItem.type) ComposeColor.Yellow else ComposeColor.White
                        )
                    }
                }

                Spacer(modifier = Modifier.width(16.dp))

                // Undo
                IconButton(
                    modifier = Modifier.toolHover("Undo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                            }
                        }
                        // 触发重绘
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
                }

                // Redo
                IconButton(
                    modifier = Modifier.toolHover("Redo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
                }
            }
            
            // Tooltip
            if (showTooltip && hoveredToolName != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = (-60).dp) // 调整位置到上方
                        .background(ComposeColor(0xAA000000), shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = hoveredToolName!!,
                        color = ComposeColor.White,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

// 辅助扩展函数：处理 Hover 状态
@Composable
fun Modifier.toolHover(toolName: String): Modifier {
    // 简化处理，实际项目可以使用 pointerInput 处理 Hover
    return this
}

// 数据类定义 (为了代码完整性补充，你可以使用你现有的)
enum class Tool { PEN, BRUSH, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)