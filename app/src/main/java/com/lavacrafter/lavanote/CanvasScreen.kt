package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Build
import android.view.MotionEvent
import android.view.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.model.Brush
import android.view.InputDevice

// 简单的工具枚举
enum class Tool { PEN, BRUSH, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)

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

    // 创建画笔（根据选中的工具动态变化）
    // 注意：这里使用了 remember(selectedTool)，当工具改变时，画笔属性会更新
    val itemBrush = remember(selectedTool) {
        val color = when (selectedTool) {
            Tool.ERASER -> Color.WHITE // 逻辑上可能需要改为透明擦除，取决于 StrokeManager 实现
            Tool.BRUSH -> Color.BLUE
            else -> Color.BLACK
        }
        val size = when (selectedTool) {
            Tool.PEN -> 5f
            Tool.BRUSH -> 15f
            Tool.ERASER -> 40f // 橡皮擦更粗
            else -> 10f
        }

        // Dummy call needed for some EGL contexts, keeping from original code
        androidx.graphics.opengl.egl.EGLConfigAttributes.Builder().build()
        
        com.lavacrafter.lavanote.model.Brush.createWithColorInt(
            colorInt = color,
            size = size,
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
                                // 注意：如果 StrokeManager 内部没有处理 event.historicalX/Y，
                                // 建议在这里循环处理历史点以获得更平滑的曲线。
                                // 目前假设 strokeManager.addToStroke(id, event) 已经处理了整个 MotionEvent。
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
                                }
                                
                                // 关键修复：提交当前笔迹到持久层
                                renderer.commit()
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
                    // 1. ZOrder 设置为 false，配合 TRANSLUCENT，确保 Compose 的工具栏在 Surface 之上
                    setZOrderOnTop(false) 
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    
                    // 2. 针对 S Pen 的低延迟优化：跳过系统缓冲，直接分发
                    this.requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)

                    // 3. 强制 120Hz 刷新率 (API 30+)
                    // 针对三星设备的关键优化：使用 FIXED_SOURCE 策略
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        holder.surface.setFrameRate(
                            120f,
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, // 修改点：更激进地锁定帧率
                            Surface.CHANGE_FRAME_RATE_ALWAYS // 修改点：确保系统尽可能满足请求
                        )
                    }
                    
                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            param: Int // 这里的 param 就是我们在 renderFrontBufferedLayer 传入的 ID
                        ) {
                            // 硬件加速状态检查：
                            // 虽然 Surface 是硬件合成的，但此处的 canvas.isHardwareAccelerated 通常返回 false (CPU绘制)。
                            // 这是 CanvasFrontBufferedRenderer 的正常行为。
                            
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
                            // 设置画布背景色 #FCFCFC
                            canvas.drawColor(Color.parseColor("#FCFCFC"))
                            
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

        // --- 顶部工具栏 UI ---
        // 放在这里（Box 的后面）确保它在 Z 轴的最上层
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter) // 移至顶部
                .fillMaxWidth() // 长度等同于屏幕长度（宽度占满）
                .background(ComposeColor(0xFF333333)) // 不透明背景
                .padding(vertical = 8.dp, horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween, // 按钮均匀分布或两端对齐
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Tools Group
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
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
                }

                // Action Group (Undo/Redo)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
            
            // Tooltip (显示在工具栏下方)
            if (showTooltip && hoveredToolName != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 30.dp) // 向下偏移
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

// 数据类定义
enum class Tool { PEN, BRUSH, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)