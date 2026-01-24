package com.lavacrafter.lavanote

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Build
import android.util.Log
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer

private const val TAG = "LavaCanvas"

// --- 数据模型 ---

data class DrawingPoint(val x: Float, val y: Float)

class Stroke(val points: List<DrawingPoint>, val color: Int, val width: Float)

// 简单的参数类，用于传递给 Renderer
data class RenderParams(val x: Float, val y: Float)

enum class Tool { PEN, STROKE_ERASER }

class DrawingData {
    val lock = Any()

    // 历史堆栈
    val undoStack = mutableListOf<Stroke>()
    val redoStack = mutableListOf<Stroke>()

    // 当前这一笔的点（用于结束后生成 Stroke 对象存入 undoStack）
    val currentStrokePoints = mutableListOf<DrawingPoint>()

    // ✅ 增量渲染核心：分层缓存
    // 1. 历史层：存已抬手的笔迹
    var historyBitmap: Bitmap? = null
    var historyCanvas: Canvas? = null

    // 2. 活跃层：存当前正在画的这一笔
    var activeBitmap: Bitmap? = null
    var activeCanvas: Canvas? = null

    // 辅助变量：记录上一个点的位置和路径段
    var lastX = 0f
    var lastY = 0f
    private val segmentPath = Path()

    fun clearInProgressStroke() {
        synchronized(lock) {
            currentStrokePoints.clear()
            activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        }
    }

    // 确保 Bitmap 尺寸正确并进行初始化
    fun ensureBitmaps(width: Int, height: Int, paint: Paint) {
        if (width <= 0 || height <= 0) return
        synchronized(lock) {
            if (historyBitmap == null || historyBitmap?.width != width || historyBitmap?.height != height) {
                historyBitmap?.recycle()
                historyBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                historyCanvas = Canvas(historyBitmap!!)
                redrawAllToHistory(paint)
            }
            if (activeBitmap == null || activeBitmap?.width != width || activeBitmap?.height != height) {
                activeBitmap?.recycle()
                activeBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                activeCanvas = Canvas(activeBitmap!!)
            }
        }
    }

    // 增量绘制一个线段到活跃层
    fun drawIncrementalSegment(x: Float, y: Float, paint: Paint) {
        val canvas = activeCanvas ?: return
        segmentPath.reset()
        segmentPath.moveTo(lastX, lastY)
        segmentPath.lineTo(x, y)
        canvas.drawPath(segmentPath, paint)

        lastX = x
        lastY = y
        currentStrokePoints.add(DrawingPoint(x, y))
    }

    // 将活跃层合并到历史层（在 ACTION_UP 时调用）
    fun commitActiveToHistory() {
        val hCanvas = historyCanvas ?: return
        val aBitmap = activeBitmap ?: return
        hCanvas.drawBitmap(aBitmap, 0f, 0f, null)
    }

    // 重新绘制所有历史到 historyBitmap (用于撤销/重做/尺寸变化)
    fun redrawAllToHistory(paint: Paint) {
        val canvas = historyCanvas ?: return
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val tempPath = Path()
        val p = Paint(paint)
        for (stroke in undoStack) {
            if (stroke.points.isEmpty()) continue
            tempPath.reset()
            tempPath.moveTo(stroke.points[0].x, stroke.points[0].y)
            for (i in 1 until stroke.points.size) {
                tempPath.lineTo(stroke.points[i].x, stroke.points[i].y)
            }
            p.color = stroke.color
            p.strokeWidth = stroke.width
            canvas.drawPath(tempPath, p)
        }
    }
}

// --- Composable ---

@Composable
fun CanvasScreen() {
    // 状态管理
    val drawingData = remember { DrawingData() }
    val currentTool = remember { mutableStateOf(Tool.PEN) }
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    
    // 画笔设置
    val strokePaint = remember {
        Paint().apply {
            color = Color.parseColor("#001052") // 默认颜色
            strokeWidth = 5f
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
    }

    // 用于在 Compose 中引用 SurfaceView 的 Renderer
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<RenderParams>?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFFE7E7E9))
    ) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    setZOrderOnTop(true)
                    setBackgroundColor(Color.WHITE)
                    holder.setFormat(PixelFormat.TRANSPARENT)

                    // 定义渲染回调
                    val callback = object : CanvasFrontBufferedRenderer.Callback<RenderParams> {
                        
                        // --- 前台层 (Front Buffer) ---
                        // 负责绘制：活跃图层（当前正在画的这一笔）
                        override fun onDrawFrontBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            param: RenderParams
                        ) {
                            // 1. 必须先清空前台层（透明纸）
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

                            synchronized(drawingData.lock) {
                                // 2. ✅ 真正 O(1) 优化：直接绘制缓存的 activeBitmap
                                drawingData.activeBitmap?.let {
                                    canvas.drawBitmap(it, 0f, 0f, null)
                                }
                            }
                        }

                        // --- 后台层 (Multi Buffer) ---
                        // 负责绘制：所有已完成的历史笔迹
                        override fun onDrawMultiBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            params: Collection<RenderParams>
                        ) {
                            // 绘制缓存好的历史层 Bitmap
                            synchronized(drawingData.lock) {
                                drawingData.historyBitmap?.let {
                                    canvas.drawBitmap(it, 0f, 0f, null)
                                }
                            }
                        }
                    }

                    // 初始化 Renderer
                    val renderer = CanvasFrontBufferedRenderer(this, callback)
                    rendererRef.value = renderer

                    setOnTouchListener { v, event ->
                        val currentRenderer = rendererRef.value ?: return@setOnTouchListener false
                        
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                // 告诉系统我们要高帧率
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                                
                                if (currentTool.value == Tool.PEN) {
                                    synchronized(drawingData.lock) {
                                        drawingData.ensureBitmaps(v.width, v.height, strokePaint)
                                        drawingData.clearInProgressStroke()
                                        // 记录增量绘制的起始点
                                        drawingData.lastX = event.x
                                        drawingData.lastY = event.y
                                        drawingData.currentStrokePoints.add(DrawingPoint(event.x, event.y))
                                    }
                                    // 请求前台渲染
                                    currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                                } else {
                                    // 笔画橡皮擦：点击附近移除最近的笔画
                                    synchronized(drawingData.lock) {
                                        val threshold = 24f // px 范围命中
                                        var removed = false
                                        for (idx in drawingData.undoStack.size - 1 downTo 0) {
                                            val stroke = drawingData.undoStack[idx]
                                            if (stroke.points.any { (it.x - event.x) * (it.x - event.x) + (it.y - event.y) * (it.y - event.y) <= threshold * threshold }) {
                                                drawingData.undoStack.removeAt(idx)
                                                removed = true
                                                break
                                            }
                                        }
                                        if (removed) {
                                            drawingData.redoStack.clear()
                                            drawingData.ensureBitmaps(v.width, v.height, strokePaint)
                                            drawingData.redrawAllToHistory(strokePaint)
                                            drawingData.clearInProgressStroke()
                                        }
                                    }
                                    currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                }
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
                                if (currentTool.value == Tool.PEN) {
                                    synchronized(drawingData.lock) {
                                        // 增量绘制历史点 (History Points)
                                        for (i in 0 until event.historySize) {
                                            drawingData.drawIncrementalSegment(
                                                event.getHistoricalX(i),
                                                event.getHistoricalY(i),
                                                strokePaint
                                            )
                                        }
                                        // 增量绘制当前点
                                        drawingData.drawIncrementalSegment(event.x, event.y, strokePaint)
                                    }
                                    
                                    // ✅ 移动时只刷新前台层，速度极快
                                    currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                                } else {
                                    // 橡皮擦模式不需要在 MOVE 中操作
                                }
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

                                if (currentTool.value == Tool.PEN) {
                                    synchronized(drawingData.lock) {
                                        if (drawingData.currentStrokePoints.isNotEmpty()) {
                                            // 1. 保存这一笔数据到历史堆栈
                                            val newStroke = Stroke(
                                                points = drawingData.currentStrokePoints.toList(),
                                                color = strokePaint.color,
                                                width = strokePaint.strokeWidth
                                            )
                                            drawingData.undoStack.add(newStroke)
                                            drawingData.redoStack.clear()
                                            
                                            // 2. 增量提交：将活跃层合并到历史层，避免重绘所有笔迹
                                            drawingData.commitActiveToHistory()
                                        }
                                        // 3. 清理活跃层
                                        drawingData.clearInProgressStroke()
                                    }
                                    
                                    // ✅ 笔画结束后，请求刷新全层内容
                                    currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                } else {
                                    // 橡皮擦模式在 UP 时无需额外处理
                                }
                            }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 顶部工具栏：高度为屏幕宽度的 5%
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height((screenWidthDp * 0.05f).dp)
                .background(ComposeColor(0xFF252525))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 黑色笔
            IconButton(onClick = {
                currentTool.value = Tool.PEN
                strokePaint.color = Color.BLACK
            }) {
                Icon(Icons.Filled.Brush, contentDescription = "Pen", tint = ComposeColor.White)
            }
            // 笔画橡皮擦（点按删除最近命中的笔画）
            IconButton(onClick = {
                currentTool.value = Tool.STROKE_ERASER
            }) {
                Icon(Icons.Filled.Backspace, contentDescription = "Stroke Eraser", tint = ComposeColor.White)
            }
            Spacer(modifier = Modifier.weight(1f))
            // 撤销
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.undoStack.isNotEmpty()) {
                        drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                        drawingData.redrawAllToHistory(strokePaint)
                        drawingData.activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
            }
            // 重做
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.redoStack.isNotEmpty()) {
                        drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                        drawingData.redrawAllToHistory(strokePaint)
                        drawingData.activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
            }
        }
    }
}