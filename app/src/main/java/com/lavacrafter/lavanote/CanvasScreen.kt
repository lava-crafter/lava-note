package com.lavacrafter.lavanote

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import java.util.concurrent.Executors

private const val TAG = "LavaCanvas"

// --- 数据模型 ---

data class DrawingPoint(val x: Float, val y: Float)

class Stroke(val points: List<DrawingPoint>, val color: Int, val width: Float)

// 简单的参数类，用于传递给 Renderer
data class RenderParams(val x: Float, val y: Float)

class DrawingData {
    val lock = Any()

    // 历史堆栈
    val undoStack = mutableListOf<Stroke>()
    val redoStack = mutableListOf<Stroke>()

    // ✅ 关键优化 1：缓存当前正在画的 Path，而不是每次重算
    val currentPath = Path()
    val currentStrokePoints = mutableListOf<DrawingPoint>()

    // 历史笔迹缓存（避免每帧重绘所有历史）
    var historyBitmap: Bitmap? = null
    var historyCanvas: Canvas? = null

    fun clearInProgressStroke() {
        currentStrokePoints.clear()
        currentPath.reset() // 重置 Path
    }

    // 将历史笔迹更新到 Bitmap 缓存中
    fun updateHistoryCache(width: Int, height: Int, paint: Paint) {
        if (width <= 0 || height <= 0) return

        // 如果 Bitmap 大小变了或为空，重新创建
        if (historyBitmap == null || historyBitmap?.width != width || historyBitmap?.height != height) {
            historyBitmap?.recycle()
            historyBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            historyCanvas = Canvas(historyBitmap!!)
        }

        val canvas = historyCanvas ?: return
        
        // 清空 Bitmap
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        // 绘制所有历史笔画
        // 这里可以进一步优化：不要每次重绘所有，而是只把新的一笔画上去。
        // 为了 undo/redo 简单起见，这里先重绘所有。由于是在 UI 线程外或只在 UP 时触发，不会卡顿。
        val tempPath = Path()
        for (stroke in undoStack) {
            if (stroke.points.isEmpty()) continue
            
            tempPath.reset()
            tempPath.moveTo(stroke.points[0].x, stroke.points[0].y)
            for (i in 1 until stroke.points.size) {
                tempPath.lineTo(stroke.points[i].x, stroke.points[i].y)
            }
            
            paint.color = stroke.color
            paint.strokeWidth = stroke.width
            canvas.drawPath(tempPath, paint)
        }
    }
}

// --- Composable ---

@Composable
fun CanvasScreen() {
    // 状态管理
    val drawingData = remember { DrawingData() }
    
    // 画笔设置
    val strokePaint = remember {
        Paint().apply {
            color = Color.RED // 默认红色，方便调试
            strokeWidth = 5f
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
    }

    // 用于在 Compose 中引用 SurfaceView 的 Renderer
    val rendererRef = remember { mutableStateOf<CanvasFrontBufferedRenderer<RenderParams>?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    setZOrderOnTop(true)
                    holder.setFormat(PixelFormat.TRANSPARENT)

                    // 定义渲染回调
                    val callback = object : CanvasFrontBufferedRenderer.Callback<RenderParams> {
                        
                        // --- 前台层 (Front Buffer) ---
                        // 负责绘制：正在写的这一笔 (极速响应)
                        override fun onDrawFrontBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            param: RenderParams
                        ) {
                            // 1. 必须先清空前台层（透明纸）
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

                            synchronized(drawingData.lock) {
                                // 2. ✅ 关键优化 2：直接画 Path，O(1) 复杂度
                                // 之前的代码在这里做循环计算，所以越画越卡
                                if (!drawingData.currentPath.isEmpty) {
                                    // 临时使用当前的画笔设置
                                    canvas.drawPath(drawingData.currentPath, strokePaint)
                                }
                            }
                        }

                        // --- 后台层 (Multi Buffer) ---
                        // 负责绘制：所有历史笔迹 (只有在手抬起时才更新)
                        override fun onDrawMultiBufferedLayer(
                            canvas: Canvas,
                            bufferWidth: Int,
                            bufferHeight: Int,
                            params: Collection<RenderParams>
                        ) {
                            // 绘制缓存好的 Bitmap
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
                                
                                synchronized(drawingData.lock) {
                                    drawingData.clearInProgressStroke()
                                    // 记录起点
                                    drawingData.currentStrokePoints.add(DrawingPoint(event.x, event.y))
                                    drawingData.currentPath.moveTo(event.x, event.y)
                                }
                                // 请求前台渲染
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    // 处理历史点 (History Points) 使线条更平滑
                                    for (i in 0 until event.historySize) {
                                        val hx = event.getHistoricalX(i)
                                        val hy = event.getHistoricalY(i)
                                        drawingData.currentStrokePoints.add(DrawingPoint(hx, hy))
                                        // ✅ 直接连线到 Path
                                        drawingData.currentPath.lineTo(hx, hy)
                                    }
                                    
                                    // 处理当前点
                                    drawingData.currentStrokePoints.add(DrawingPoint(event.x, event.y))
                                    drawingData.currentPath.lineTo(event.x, event.y)
                                }
                                
                                // ✅ 关键：移动时只刷新前台 (Front)，绝不触碰后台 (Multi)
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

                                synchronized(drawingData.lock) {
                                    if (drawingData.currentStrokePoints.isNotEmpty()) {
                                        // 保存这一笔到 undoStack
                                        val newStroke = Stroke(
                                            points = drawingData.currentStrokePoints.toList(),
                                            color = strokePaint.color,
                                            width = strokePaint.strokeWidth
                                        )
                                        drawingData.undoStack.add(newStroke)
                                        drawingData.redoStack.clear()
                                        
                                        // 将这一笔烘焙到 HistoryBitmap
                                        drawingData.updateHistoryCache(v.width, v.height, strokePaint)
                                    }
                                    drawingData.clearInProgressStroke()
                                }
                                
                                // ✅ 只有在结束后，才请求刷新后台层
                                currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                            }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 简单的撤销/重做工具栏
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.05f), RoundedCornerShape(24.dp))
                .padding(4.dp)
        ) {
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.undoStack.isNotEmpty()) {
                        drawingData.redoStack.add(drawingData.undoStack.removeAt(drawingData.undoStack.size - 1))
                        // 撤销需要重绘整个 Bitmap
                        val view = rendererRef.value // 这里需要获取 View 的宽高，简化起见假设 DrawingData 已有宽高
                         // 实际项目中可以在 DrawingData 存 width/height
                         // 临时方案：撤销后第一次渲染可能会有闪烁，或者需要手动触发一次 update
                         // 这里建议传进去 view 的宽高，或者在 up 的时候存一下
                    }
                    // 这里简化处理：我们假设 DrawingData 在上次 UP 时已经存了宽高
                    drawingData.historyBitmap?.let { 
                         drawingData.updateHistoryCache(it.width, it.height, strokePaint) 
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
            }
            IconButton(onClick = {
                synchronized(drawingData.lock) {
                    if (drawingData.redoStack.isNotEmpty()) {
                        drawingData.undoStack.add(drawingData.redoStack.removeAt(drawingData.redoStack.size - 1))
                        drawingData.historyBitmap?.let { 
                             drawingData.updateHistoryCache(it.width, it.height, strokePaint) 
                        }
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
            }
        }
    }
}