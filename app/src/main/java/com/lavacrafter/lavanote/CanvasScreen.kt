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
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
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
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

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
                        // 撤销需要重绘整个历史层 Bitmap
                        drawingData.redrawAllToHistory(strokePaint)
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
                        // 重做也需要重绘历史层
                        drawingData.redrawAllToHistory(strokePaint)
                    }
                }
                rendererRef.value?.renderMultiBufferedLayer(emptyList())
            }) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
            }
        }
    }
}