package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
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

// 导入项目自定义类
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.StrokeManager

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CanvasScreen(
    drawingData: DrawingData,
    strokeManager: StrokeManager
) {
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<Int>?>(null) }

    // 页面销毁时释放渲染器资源
    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            rendererRef.value = null
        }
    }

    // 工具栏状态
    var selectedTool by remember { mutableStateOf(Tool.PEN) }

    val tools = listOf(
        ToolItem("钢笔", Icons.Default.Edit, Tool.PEN),
        ToolItem("画笔", Icons.Default.Brush, Tool.BRUSH),
        ToolItem("橡皮", Icons.Default.Backspace, Tool.ERASER),
        ToolItem("选择", Icons.Default.PanTool, Tool.SELECTOR),
        ToolItem("形状", Icons.Default.HistoryEdu, Tool.SHAPE)
    )

    // 创建画笔逻辑 - 确保 epsilon 足够大以避免细微抖动造成的性能开销
    val currentBrush = remember(selectedTool) {
        val color = if (selectedTool == Tool.ERASER) Color.WHITE else Color.BLACK
        val size = when (selectedTool) {
            Tool.PEN -> 5f
            Tool.BRUSH -> 15f
            Tool.ERASER -> 80f // 增加橡皮擦大小
            else -> 10f
        }
        
        com.lavacrafter.lavanote.model.Brush.createWithColorInt(
            colorInt = color,
            size = size,
            epsilon = 0.5f
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    val renderer = rendererRef.value ?: return@pointerInteropFilter false

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            val id = strokeManager.startStroke(event.x, event.y, event.eventTime, currentBrush)
                            inProgressStrokeId = id
                            renderer.renderFrontBufferedLayer(id)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            inProgressStrokeId?.let { id ->
                                strokeManager.addToStroke(id, event)
                                renderer.renderFrontBufferedLayer(id)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            inProgressStrokeId?.let { id ->
                                val finishedStroke = strokeManager.finishStroke(id, event)
                                if (finishedStroke != null) {
                                    synchronized(drawingData.lock) {
                                        drawingData.undoStack.add(finishedStroke)
                                        drawingData.redoStack.clear()
                                    }
                                }
                                renderer.commit()
                            }
                            inProgressStrokeId = null
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            inProgressStrokeId?.let { id -> strokeManager.cancelStroke(id) }
                            inProgressStrokeId = null
                            renderer.renderMultiBufferedLayer(emptyList()) 
                            true
                        }
                        else -> false
                    }
                },
            factory = { context ->
                SurfaceView(context).apply {
                    setZOrderOnTop(false) 
                    holder.setFormat(PixelFormat.TRANSLUCENT)
                    
                    // 针对手写笔优化，如果支持低延迟分发
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        this.requestUnbufferedDispatch(InputDevice.SOURCE_STYLUS)
                    }

                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                try {
                                    holder.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                                } catch (e: Exception) {}
                            }
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
                            }
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            rendererRef.value?.release(true)
                            rendererRef.value = null
                        }
                    })

                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Int) {
                            val stroke = strokeManager.getInProgressStroke(param)
                            if (stroke != null) {
                                strokeManager.drawStroke(canvas, stroke, currentBrush)
                            }
                        }

                        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Int>) {
                            // 背景色清屏
                            canvas.drawColor(Color.parseColor("#FCFCFC"))
                            
                            synchronized(drawingData.lock) {
                                // 绘制已保存的所有笔迹
                                drawingData.undoStack.forEach { stroke ->
                                    // 注意：理想情况下 stroke 应该携带自己的 brush 信息
                                    // 这里暂时沿用 currentBrush 渲染，但建议后续给 Stroke 增加 brush 属性
                                    strokeManager.drawStroke(canvas, stroke, currentBrush)
                                }
                            }
                        }
                    }
                    rendererRef.value = CanvasFrontBufferedRenderer(this, callbacks)
                }
            }
        )

        // 工具栏
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(ComposeColor(0xFF333333).copy(alpha = 0.9f))
                .padding(vertical = 4.dp, horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧工具图标
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    tools.forEach { toolItem ->
                        IconButton(onClick = { selectedTool = toolItem.type }) {
                            Icon(
                                imageVector = toolItem.icon,
                                contentDescription = toolItem.name,
                                tint = if (selectedTool == toolItem.type) ComposeColor.Yellow else ComposeColor.White
                            )
                        }
                    }
                }

                // 右侧 撤销/重做
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销", tint = ComposeColor.White)
                    }

                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做", tint = ComposeColor.White)
                    }
                }
            }
        }
    }
}

enum class Tool { PEN, BRUSH, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)