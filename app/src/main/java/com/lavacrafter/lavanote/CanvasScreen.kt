package com.lavacrafter.lavanote

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HistoryEdu
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor
import kotlinx.coroutines.delay

private const val TAG = "LavaCanvas"

// --- 数据模型 ---

data class DrawingPoint(
    val x: Float, 
    val y: Float, 
    val pressure: Float = 1f,
    val timestamp: Long = 0L
)

enum class BrushType { FOUNTAIN_PEN, BALLPOINT, HIGHLIGHTER, MARKER, ERASER }

class Stroke(
    val points: List<DrawingPoint>, 
    val color: Int, 
    val baseWidth: Float,
    val brush: BrushType
) {
    val bounds: RectF = RectF().apply {
        if (points.isNotEmpty()) {
            set(points[0].x, points[0].y, points[0].x, points[0].y)
            for (p in points) {
                union(p.x, p.y)
            }
            // 包含线宽的扩边，确保命中检测准确
            val padding = baseWidth + 20f
            inset(-padding, -padding)
        }
    }
}

/**
 * 绘图动作：用于撤回/重做
 */
sealed class DrawAction {
    data class AddStroke(val stroke: Stroke) : DrawAction()
    data class RemoveStrokes(val strokes: List<Stroke>) : DrawAction()
}

// 简单的参数类，用于传递给 Renderer
data class RenderParams(val x: Float, val y: Float)

class DrawingData {
    val lock = Any()

    // 状态
    var isStylusOnly = false

    // 动作栈
    val undoStack = mutableListOf<DrawAction>()
    val redoStack = mutableListOf<DrawAction>()

    // 当前屏幕上可见的笔画列表
    val visibleStrokes = mutableListOf<Stroke>()

    // 当前正在进行的擦除动作中被删掉的笔画
    val erasedInCurrentGesture = mutableListOf<Stroke>()

    // 橡皮擦位置（用于绘制笔尖下的圆）
    var eraserX = -1f
    var eraserY = -1f

    // 当前这一笔的点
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
    var lastTime = 0L
    private val segmentPath = Path()
    val predictedPath = Path()

    // 物理算法：计算当前笔触宽度
    private fun calculateStrokeWidth(
        type: BrushType, 
        baseWidth: Float, 
        pressure: Float, 
        velocity: Float
    ): Float {
        return when (type) {
            BrushType.FOUNTAIN_PEN -> {
                // width = baseWidth * (0.2f + 0.8f * pressure^1.5)
                baseWidth * (0.2f + 0.8f * Math.pow(pressure.toDouble(), 1.5).toFloat())
            }
            BrushType.BALLPOINT -> {
                // Faster = Thinner. Clamp width (e.g., 0.5x to 1.0x).
                // velocity is px/ms. Assuming typical speed 0-10 px/ms.
                val speedFactor = (1.0f - (velocity * 0.05f)).coerceIn(0.5f, 1.0f)
                baseWidth * speedFactor
            }
            BrushType.MARKER, BrushType.HIGHLIGHTER, BrushType.ERASER -> baseWidth
        }
    }

    private fun calculateVelocity(p1: DrawingPoint, p2: DrawingPoint): Float {
        val dx = p2.x - p1.x
        val dy = p2.y - p1.y
        val dt = p2.timestamp - p1.timestamp
        if (dt <= 0) return 0f
        return Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat() / dt
    }

    fun clearInProgressStroke() {
        synchronized(lock) {
            currentStrokePoints.clear()
            erasedInCurrentGesture.clear()
            activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            predictedPath.reset()
            eraserX = -1f
            eraserY = -1f
            lastTime = 0L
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
    fun drawIncrementalSegment(
        x: Float, 
        y: Float, 
        pressure: Float, 
        timestamp: Long, 
        brush: BrushType,
        paint: Paint
    ) {
        val canvas = activeCanvas ?: return
        
        val currentPoint = DrawingPoint(x, y, pressure, timestamp)
        val lastPoint = currentStrokePoints.lastOrNull() ?: currentPoint
        
        val dist = Math.hypot((x - lastPoint.x).toDouble(), (y - lastPoint.y).toDouble()).toFloat()
        val dt = timestamp - lastPoint.timestamp
        val velocity = if (dt > 0) dist / dt else 0f

        // 配置 Paint
        val originalAlpha = paint.alpha
        val originalXfermode = paint.xfermode
        val originalWidth = paint.strokeWidth
        val originalStyle = paint.style

        if (brush == BrushType.FOUNTAIN_PEN || brush == BrushType.BALLPOINT) {
            // Strategy B: Variable Width (Interpolated Circles)
            paint.style = Paint.Style.FILL
            
            val w1 = calculateStrokeWidth(brush, originalWidth, lastPoint.pressure, velocity)
            val w2 = calculateStrokeWidth(brush, originalWidth, pressure, velocity)

            // Interpolation: draw overlapping circles to fill the gap smoothly
            val steps = (dist / 1.5f).toInt().coerceAtLeast(1)
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val tx = lastPoint.x + (x - lastPoint.x) * t
                val ty = lastPoint.y + (y - lastPoint.y) * t
                val tw = w1 + (w2 - w1) * t
                canvas.drawCircle(tx, ty, tw / 2f, paint)
            }
        } else {
            // Strategy A: Fixed Width (Marker, Highlighter)
            if (brush == BrushType.HIGHLIGHTER) {
                paint.alpha = 128
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            }

            segmentPath.reset()
            segmentPath.moveTo(lastPoint.x, lastPoint.y)
            segmentPath.lineTo(x, y)
            canvas.drawPath(segmentPath, paint)
        }

        // 恢复 Paint 状态
        paint.alpha = originalAlpha
        paint.xfermode = originalXfermode
        paint.strokeWidth = originalWidth
        paint.style = originalStyle

        lastX = x
        lastY = y
        lastTime = timestamp
        currentStrokePoints.add(currentPoint)
        Unit
    }

    // 将活跃层合并到历史层（在 ACTION_UP 时调用）
    fun commitActiveToHistory() {
        val hCanvas = historyCanvas ?: return
        val aBitmap = activeBitmap ?: return
        hCanvas.drawBitmap(aBitmap, 0f, 0f, null)
    }

    // 重新绘制所有历史到 historyBitmap (用于撤销/重做/尺寸变化)
    fun redrawAllToHistory(defaultPaint: Paint) {
        val canvas = historyCanvas ?: return
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val p = Paint(defaultPaint)
        
        for (stroke in visibleStrokes) {
            if (stroke.points.isEmpty()) continue
            
            p.color = stroke.color
            p.strokeWidth = stroke.baseWidth
            
            if (stroke.brush == BrushType.HIGHLIGHTER) {
                p.alpha = 128
                p.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            } else {
                p.alpha = 255
                p.xfermode = null
            }

            if (stroke.brush == BrushType.FOUNTAIN_PEN || stroke.brush == BrushType.BALLPOINT) {
                p.style = Paint.Style.FILL
                for (i in 1 until stroke.points.size) {
                    val p1 = stroke.points[i - 1]
                    val p2 = stroke.points[i]
                    val dist = Math.hypot((p2.x - p1.x).toDouble(), (p2.y - p1.y).toDouble()).toFloat()
                    val dt = p2.timestamp - p1.timestamp
                    val velocity = if (dt > 0) dist / dt else 0f
                    
                    val w1 = calculateStrokeWidth(stroke.brush, stroke.baseWidth, p1.pressure, velocity)
                    val w2 = calculateStrokeWidth(stroke.brush, stroke.baseWidth, p2.pressure, velocity)

                    val steps = (dist / 1.5f).toInt().coerceAtLeast(1)
                    for (j in 0..steps) {
                        val t = j.toFloat() / steps
                        val tx = p1.x + (p2.x - p1.x) * t
                        val ty = p1.y + (p2.y - p1.y) * t
                        val tw = w1 + (w2 - w1) * t
                        canvas.drawCircle(tx, ty, tw / 2f, p)
                    }
                }
            } else {
                val path = Path()
                path.moveTo(stroke.points[0].x, stroke.points[0].y)
                for (i in 1 until stroke.points.size) {
                    path.lineTo(stroke.points[i].x, stroke.points[i].y)
                }
                canvas.drawPath(path, p)
            }
        }
    }
}

// --- Composable ---

@Composable
fun CanvasScreen() {
    // 状态管理
    val drawingData = remember { DrawingData() }
    val currentTool = remember { mutableStateOf(BrushType.FOUNTAIN_PEN) }
    
    // 用于记录 S-Pen 按钮按下前的工具，以便松开后切回
    val toolBeforeButton = remember { mutableStateOf<BrushType?>(null) }
    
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
    val predictorRef = remember { mutableStateOf<MotionEventPredictor?>(null) }

    // 获取当前设备支持的最高帧率
    val context = LocalContext.current
    val maxFrameRate = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.supportedModes?.maxByOrNull { it.refreshRate }?.refreshRate ?: 120f
        } else {
            60f
        }
    }

    // 橡皮擦预览圆圈的画笔
    val eraserPreviewPaint = remember {
        Paint().apply {
            color = Color.parseColor("#979797")
            style = Paint.Style.STROKE
            strokeWidth = 2f
            isAntiAlias = true
        }
    }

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

                    // 初始化运动预测器
                    predictorRef.value = MotionEventPredictor.newInstance(this)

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
                                // 2. 绘制活跃层 Bitmap
                                drawingData.activeBitmap?.let {
                                    canvas.drawBitmap(it, 0f, 0f, null)
                                }

                                // 3. 绘制运动预测路径 (Smoothing with Quadratic Bezier)
                                if (currentTool.value != BrushType.ERASER && drawingData.currentStrokePoints.isNotEmpty()) {
                                    predictorRef.value?.predict()?.let { predictedEvent ->
                                        if (predictedEvent.historySize > 0) {
                                            drawingData.predictedPath.reset()
                                            
                                            // 记录原始 Paint 状态以实现视觉淡化
                                            val oldAlpha = strokePaint.alpha
                                            val oldWidth = strokePaint.strokeWidth
                                            strokePaint.alpha = (oldAlpha * 0.5f).toInt() // 50% 虚化
                                            strokePaint.strokeWidth = oldWidth * 0.9f    // 稍微变细

                                            var prevX = drawingData.lastX
                                            var prevY = drawingData.lastY
                                            drawingData.predictedPath.moveTo(prevX, prevY)

                                            // 使用二阶贝塞尔曲线平滑预测路径
                                            for (i in 0 until predictedEvent.historySize) {
                                                val nextX = predictedEvent.getHistoricalX(i)
                                                val nextY = predictedEvent.getHistoricalY(i)
                                                
                                                // 取中点作为曲线终点，前一个预测点作为控制点
                                                val midX = (prevX + nextX) / 2
                                                val midY = (prevY + nextY) / 2
                                                
                                                drawingData.predictedPath.quadTo(prevX, prevY, midX, midY)
                                                
                                                prevX = nextX
                                                prevY = nextY
                                            }
                                            
                                            // 最后补一段连到最后一个预测点
                                            drawingData.predictedPath.lineTo(prevX, prevY)
                                            
                                            canvas.drawPath(drawingData.predictedPath, strokePaint)
                                            
                                            // 还原 Paint
                                            strokePaint.alpha = oldAlpha
                                            strokePaint.strokeWidth = oldWidth
                                        }
                                    }
                                }

                                // 4. 如果是橡皮擦，绘制预览圆圈
                                if (currentTool.value == BrushType.ERASER && drawingData.eraserX != -1f) {
                                    canvas.drawCircle(drawingData.eraserX, drawingData.eraserY, 20f, eraserPreviewPaint)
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

                    // S-Pen 悬浮检测：靠近屏幕即开启高刷
                    setOnHoverListener { v, event ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            when (event.actionMasked) {
                                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(maxFrameRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                                MotionEvent.ACTION_HOVER_EXIT -> {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                            }
                        }
                        false
                    }

                    setOnTouchListener { v, event ->
                        val currentRenderer = rendererRef.value ?: return@setOnTouchListener false
                        
                        // 1. Palm Rejection & Input Filtering
                        val toolType = event.getToolType(0)
                        // Note: TOOL_TYPE_PALM might not be available on all SDK versions or misspelled
                        if (toolType == 3) return@setOnTouchListener true // 3 is often Palm on some devices
                        if (drawingData.isStylusOnly && toolType == MotionEvent.TOOL_TYPE_FINGER) return@setOnTouchListener true

                        // Record for prediction
                        predictorRef.value?.record(event)

                        // 2. S-Pen Side Button -> Eraser Toggle
                        val isSideButtonDown = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                        if (isSideButtonDown && currentTool.value != BrushType.ERASER) {
                            toolBeforeButton.value = currentTool.value
                            currentTool.value = BrushType.ERASER
                        } else if (!isSideButtonDown && toolBeforeButton.value != null) {
                            currentTool.value = toolBeforeButton.value!!
                            toolBeforeButton.value = null
                        }

                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(maxFrameRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                                
                                synchronized(drawingData.lock) {
                                    drawingData.ensureBitmaps(v.width, v.height, strokePaint)
                                    drawingData.clearInProgressStroke()

                                    if (currentTool.value != BrushType.ERASER) {
                                        drawingData.lastX = event.x
                                        drawingData.lastY = event.y
                                        drawingData.lastTime = event.eventTime
                                        drawingData.currentStrokePoints.add(DrawingPoint(event.x, event.y, event.pressure, event.eventTime))
                                    } else {
                                        drawingData.eraserX = event.x
                                        drawingData.eraserY = event.y
                                        
                                        val thresholdSq = 30f * 30f
                                        val toRemove = mutableListOf<Stroke>()
                                        for (i in drawingData.visibleStrokes.size - 1 downTo 0) {
                                            val s = drawingData.visibleStrokes[i]
                                            if (s.bounds.contains(event.x, event.y)) {
                                                if (s.points.any { (it.x - event.x) * (it.x - event.x) + (it.y - event.y) * (it.y - event.y) <= thresholdSq }) {
                                                    toRemove.add(s)
                                                    drawingData.visibleStrokes.removeAt(i)
                                                }
                                            }
                                        }
                                        if (toRemove.isNotEmpty()) {
                                            drawingData.erasedInCurrentGesture.addAll(toRemove)
                                            drawingData.redrawAllToHistory(strokePaint)
                                            currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                        }
                                    }
                                    Unit
                                }
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    if (currentTool.value != BrushType.ERASER) {
                                        for (i in 0 until event.historySize) {
                                            drawingData.drawIncrementalSegment(
                                                event.getHistoricalX(i),
                                                event.getHistoricalY(i),
                                                event.getHistoricalPressure(i),
                                                event.getHistoricalEventTime(i),
                                                currentTool.value,
                                                strokePaint
                                            )
                                        }
                                        drawingData.drawIncrementalSegment(
                                            event.x, 
                                            event.y, 
                                            event.pressure,
                                            event.eventTime,
                                            currentTool.value,
                                            strokePaint
                                        )
                                    } else {
                                        drawingData.eraserX = event.x
                                        drawingData.eraserY = event.y
                                        
                                        val thresholdSq = 30f * 30f
                                        var changed = false
                                        val pointsToCheck = mutableListOf<DrawingPoint>()
                                        for (i in 0 until event.historySize) {
                                            pointsToCheck.add(DrawingPoint(event.getHistoricalX(i), event.getHistoricalY(i)))
                                        }
                                        pointsToCheck.add(DrawingPoint(event.x, event.y))

                                        for (pt in pointsToCheck) {
                                            for (i in drawingData.visibleStrokes.size - 1 downTo 0) {
                                                val s = drawingData.visibleStrokes[i]
                                                if (s.bounds.contains(pt.x, pt.y)) {
                                                    if (s.points.any { (it.x - pt.x) * (it.x - pt.x) + (it.y - pt.y) * (it.y - pt.y) <= thresholdSq }) {
                                                        drawingData.erasedInCurrentGesture.add(s)
                                                        drawingData.visibleStrokes.removeAt(i)
                                                        changed = true
                                                    }
                                                }
                                            }
                                        }

                                        if (changed) {
                                            drawingData.redrawAllToHistory(strokePaint)
                                            currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                        }
                                    }
                                    Unit
                                }
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

                                synchronized(drawingData.lock) {
                                    if (currentTool.value != BrushType.ERASER) {
                                        if (drawingData.currentStrokePoints.isNotEmpty()) {
                                            val newStroke = Stroke(
                                                points = drawingData.currentStrokePoints.toList(),
                                                color = strokePaint.color,
                                                baseWidth = strokePaint.strokeWidth,
                                                brush = currentTool.value
                                            )
                                            drawingData.visibleStrokes.add(newStroke)
                                            drawingData.undoStack.add(DrawAction.AddStroke(newStroke))
                                            drawingData.redoStack.clear()
                                            drawingData.commitActiveToHistory()
                                        }
                                    } else {
                                        if (drawingData.erasedInCurrentGesture.isNotEmpty()) {
                                            drawingData.undoStack.add(DrawAction.RemoveStrokes(drawingData.erasedInCurrentGesture.toList()))
                                            drawingData.redoStack.clear()
                                        }
                                    }
                                    drawingData.clearInProgressStroke()
                                    Unit
                                }
                                currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                            }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 顶部工具栏高度：调整为原来的 0.75 倍 (5% -> 3.75%)
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val toolbarHeight = (screenWidthDp * 0.0375f).dp
        
        var hoveredToolName by remember { mutableStateOf<String?>(null) }
        var showTooltip by remember { mutableStateOf(false) }

        LaunchedEffect(hoveredToolName) {
            if (hoveredToolName != null) {
                delay(1000) // 悬浮 1s
                showTooltip = true
            } else {
                showTooltip = false
            }
        }

        fun Modifier.toolHover(name: String): Modifier = this
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter -> hoveredToolName = name
                            PointerEventType.Exit -> hoveredToolName = null
                        }
                    }
                }
            }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(toolbarHeight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ComposeColor(0xFF252525))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Fountain Pen (Pressure)
                IconButton(
                    modifier = Modifier.toolHover("Fountain Pen"),
                    onClick = {
                        currentTool.value = BrushType.FOUNTAIN_PEN
                        strokePaint.color = Color.parseColor("#001052")
                        strokePaint.strokeWidth = 6f
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Fountain Pen", 
                        tint = if (currentTool.value == BrushType.FOUNTAIN_PEN) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Ballpoint Pen (Velocity)
                IconButton(
                    modifier = Modifier.toolHover("Ballpoint Pen"),
                    onClick = {
                        currentTool.value = BrushType.BALLPOINT
                        strokePaint.color = Color.parseColor("#001052")
                        strokePaint.strokeWidth = 3f
                    }
                ) {
                    Icon(
                        Icons.Filled.Edit, 
                        contentDescription = "Ballpoint Pen", 
                        tint = if (currentTool.value == BrushType.BALLPOINT) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Highlighter (Multiply)
                IconButton(
                    modifier = Modifier.toolHover("Highlighter"),
                    onClick = {
                        currentTool.value = BrushType.HIGHLIGHTER
                        strokePaint.color = Color.parseColor("#FFFF00") // Yellow
                        strokePaint.strokeWidth = 50f
                    }
                ) {
                    Icon(
                        Icons.Filled.HistoryEdu, 
                        contentDescription = "Highlighter", 
                        tint = if (currentTool.value == BrushType.HIGHLIGHTER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Marker (Fixed)
                IconButton(
                    modifier = Modifier.toolHover("Marker"),
                    onClick = {
                        currentTool.value = BrushType.MARKER
                        strokePaint.color = Color.parseColor("#2E7D32") // Green
                        strokePaint.strokeWidth = 10f
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Marker", 
                        tint = if (currentTool.value == BrushType.MARKER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // Stroke Eraser
                IconButton(
                    modifier = Modifier.toolHover("Eraser"),
                    onClick = {
                        currentTool.value = BrushType.ERASER
                    }
                ) {
                    Icon(
                        Icons.Filled.Backspace, 
                        contentDescription = "Eraser", 
                        tint = if (currentTool.value == BrushType.ERASER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                
                // 仅手写笔模式切换
                IconButton(
                    modifier = Modifier.toolHover("Stylus Only Mode"),
                    onClick = {
                        drawingData.isStylusOnly = !drawingData.isStylusOnly
                    }
                ) {
                    Icon(
                        Icons.Filled.PanTool, 
                        contentDescription = "Stylus Only", 
                        tint = if (drawingData.isStylusOnly) ComposeColor.Green else ComposeColor.White
                    )
                }

                Spacer(modifier = Modifier.weight(1f))
                
                // 撤销
                IconButton(
                    modifier = Modifier.toolHover("Undo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.undoStack.isNotEmpty()) {
                                val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1)
                                drawingData.redoStack.add(action)
                                
                                when (action) {
                                    is DrawAction.AddStroke -> {
                                        drawingData.visibleStrokes.remove(action.stroke)
                                    }
                                    is DrawAction.RemoveStrokes -> {
                                        drawingData.visibleStrokes.addAll(action.strokes)
                                    }
                                }
                                
                                // 撤销动作后重绘历史层
                                drawingData.redrawAllToHistory(strokePaint)
                                drawingData.activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
                }
                // 重做
                IconButton(
                    modifier = Modifier.toolHover("Redo"),
                    onClick = {
                        synchronized(drawingData.lock) {
                            if (drawingData.redoStack.isNotEmpty()) {
                                val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
                                drawingData.undoStack.add(action)
                                
                                when (action) {
                                    is DrawAction.AddStroke -> {
                                        drawingData.visibleStrokes.add(action.stroke)
                                    }
                                    is DrawAction.RemoveStrokes -> {
                                        drawingData.visibleStrokes.removeAll(action.strokes)
                                    }
                                }
                                
                                drawingData.redrawAllToHistory(strokePaint)
                                drawingData.activeCanvas?.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            }
                        }
                        rendererRef.value?.renderMultiBufferedLayer(emptyList())
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
                }
            }
            
            // 悬浮显示的名字 (Tooltip)
            if (showTooltip && hoveredToolName != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 20.dp) // 在工具栏下方显示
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