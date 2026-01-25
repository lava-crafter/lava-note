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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor

// 导入项目自定义类
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.data.HistoryAction
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.manager.Stroke

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CanvasScreen(
    drawingData: DrawingData,
    strokeManager: StrokeManager
) {
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<Int>?>(null) }
    
    // 笔迹预测器，用于降低感官延迟
    val predictorRef = remember { mutableStateOf<MotionEventPredictor?>(null) }

    // 橡皮擦当前位置和在当前会话中删除的笔迹
    var eraserPosition by remember { mutableStateOf<android.graphics.PointF?>(null) }
    val erasedStrokesInSession = remember { mutableListOf<com.lavacrafter.lavanote.manager.Stroke>() }

    // 页面销毁时释放资源
    DisposableEffect(Unit) {
        onDispose {
            rendererRef.value?.release(true)
            rendererRef.value = null
            predictorRef.value = null
        }
    }

    // 工具栏状态
    var selectedTool by remember { mutableStateOf(Tool.PEN) }

    val tools = listOf(
        ToolItem("钢笔", Icons.Default.Edit, Tool.PEN),
        ToolItem("荧光笔", Icons.Default.Brush, Tool.HIGHLIGHTER),
        ToolItem("橡皮", Icons.Default.Backspace, Tool.ERASER),
        ToolItem("选择", Icons.Default.PanTool, Tool.SELECTOR),
        ToolItem("形状", Icons.Default.HistoryEdu, Tool.SHAPE)
    )

    // 创建画笔逻辑 - 针对不同工具优化参数
    val currentBrush = remember(selectedTool) {
        val color = when (selectedTool) {
            Tool.HIGHLIGHTER -> Color.argb(128, 255, 255, 0) // 半透明黄
            Tool.ERASER -> Color.TRANSPARENT // 笔画橡皮擦逻辑处理
            else -> Color.BLACK
        }
        val size = when (selectedTool) {
            Tool.PEN -> 5f
            Tool.HIGHLIGHTER -> 35f
            Tool.ERASER -> 40f // 橡皮擦圆圈半径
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
                    val predictor = predictorRef.value
                    
                    // 将事件记录到预测器
                    predictor?.record(event)

                    // 处理 S Pen 侧键：如果按住则临时切换为橡皮擦
                    val isStylusButtonDown = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                    val activeTool = if (isStylusButtonDown) Tool.ERASER else selectedTool
                    
                    val effectiveBrush = if (activeTool == Tool.ERASER) {
                        // 橡皮擦画笔参数（Size 用于检测半径）
                        com.lavacrafter.lavanote.model.Brush.createWithColorInt(Color.TRANSPARENT, 40f, 0.5f)
                    } else {
                        currentBrush
                    }

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            if (activeTool == Tool.ERASER) {
                                eraserPosition = android.graphics.PointF(event.x, event.y)
                                erasedStrokesInSession.clear()
                            }
                            
                            val id = strokeManager.startStroke(event.x, event.y, event.eventTime, effectiveBrush, event.pressure)
                            inProgressStrokeId = id
                            renderer.renderFrontBufferedLayer(id)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            inProgressStrokeId?.let { id ->
                                strokeManager.addToStroke(id, event)
                                
                                if (activeTool == Tool.ERASER) {
                                    eraserPosition = android.graphics.PointF(event.x, event.y)
                                    val toErase = strokeManager.pickStrokes(event.x, event.y, effectiveBrush.size, drawingData.strokes)
                                    if (toErase.isNotEmpty()) {
                                        synchronized(drawingData.lock) {
                                            toErase.forEach {
                                                drawingData.strokes.remove(it)
                                                if (!erasedStrokesInSession.any { s -> s.id == it.id }) {
                                                    erasedStrokesInSession.add(it)
                                                }
                                            }
                                        }
                                        renderer.renderMultiBufferedLayer(emptyList())
                                    }
                                }
                                
                                renderer.renderFrontBufferedLayer(id)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            inProgressStrokeId?.let { id ->
                                val finishedStroke = strokeManager.finishStroke(id, event)
                                
                                synchronized(drawingData.lock) {
                                    if (activeTool == Tool.ERASER) {
                                        if (erasedStrokesInSession.isNotEmpty()) {
                                            drawingData.undoStack.add(com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes(erasedStrokesInSession.toList()))
                                            drawingData.redoStack.clear()
                                        }
                                        eraserPosition = null
                                    } else if (finishedStroke != null) {
                                        drawingData.strokes.add(finishedStroke)
                                        drawingData.undoStack.add(com.lavacrafter.lavanote.data.HistoryAction.AddStroke(finishedStroke))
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
                            eraserPosition = null
                            renderer.renderMultiBufferedLayer(emptyList()) 
                            true
                        }
                        else -> false
                    }
                },
            factory = { context ->
                SurfaceView(context).apply {
                    // 初始化预测器
                    predictorRef.value = MotionEventPredictor.newInstance(this)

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
                            predictorRef.value = null
                        }
                    })

                    val callbacks = object : CanvasFrontBufferedRenderer.Callback<Int> {
                        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Int) {
                            // 这里 param 是 strokeId
                            val stroke = strokeManager.getInProgressStroke(param)
                            val predictor = predictorRef.value
                            if (stroke != null) {
                                // 绘制当前笔迹（增量通过 Path 已经预计算在 stroke 对象中，此处直接绘制 path）
                                strokeManager.drawInProgressStroke(canvas, stroke)
                                
                                // 绘制橡皮擦提示圆
                                eraserPosition?.let { pos ->
                                    strokeManager.drawEraserCircle(canvas, pos.x, pos.y, stroke.brush.size)
                                }

                                // 只有非橡皮擦模式绘制预测
                                if (predictor != null && stroke.brush.colorInt != Color.TRANSPARENT) {
                                    strokeManager.drawPrediction(canvas, param, predictor)
                                }
                            }
                        }

                        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Int>) {
                            // 背景色清屏
                            canvas.drawColor(Color.parseColor("#FCFCFC"))
                            
                            synchronized(drawingData.lock) {
                                // 绘制已保存的所有笔迹
                                drawingData.strokes.forEach { stroke ->
                                    strokeManager.drawStroke(canvas, stroke)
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
                                val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1)
                                drawingData.redoStack.add(action)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> {
                                        drawingData.strokes.remove(action.stroke)
                                    }
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                                        drawingData.strokes.addAll(action.strokes)
                                    }
                                }
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销", tint = ComposeColor.White)
                    }

                    IconButton(onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
                                drawingData.undoStack.add(action)
                                when (action) {
                                    is com.lavacrafter.lavanote.data.HistoryAction.AddStroke -> {
                                        drawingData.strokes.add(action.stroke)
                                    }
                                    is com.lavacrafter.lavanote.data.HistoryAction.RemoveStrokes -> {
                                        drawingData.strokes.removeAll(action.strokes)
                                    }
                                }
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

enum class Tool { PEN, HIGHLIGHTER, ERASER, SELECTOR, SHAPE }
data class ToolItem(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val type: Tool)