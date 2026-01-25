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

enum class Tool { PEN, BALLPOINT, PENCIL, MARKER, STROKE_ERASER }

class Stroke(
    val points: List<DrawingPoint>, 
    val color: Int, 
    val baseWidth: Float,
    val tool: Tool
) {
    val bounds: RectF = RectF().apply {
        if (points.isNotEmpty()) {
            set(points[0].x, points[0].y, points[0].x, points[0].y)
            for (p in points) {
                union(p.x, p.y)
            }
            // 包含线宽的扩边，确保命中检测准确
            val padding = baseWidth / 2f + 10f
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
        type: Tool, 
        baseWidth: Float, 
        pressure: Float, 
        velocity: Float
    ): Float {
        return when (type) {
            Tool.PEN -> {
                // 压力感应，使用 1.5 次方曲线让手感更自然
                baseWidth * Math.pow(pressure.toDouble(), 1.5).toFloat()
            }
            Tool.BALLPOINT -> {
                // 速度感应：越快越细，越慢越粗
                // 这里的 velocity 单位是 像素/毫秒
                val speedFactor = (1.2f - (velocity * 0.2f)).coerceIn(0.5f, 1.2f)
                baseWidth * speedFactor
            }
            Tool.MARKER, Tool.PENCIL, Tool.STROKE_ERASER -> baseWidth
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
        tool: Tool,
        paint: Paint
    ) {
        val canvas = activeCanvas ?: return
        
        val currentPoint = DrawingPoint(x, y, pressure, timestamp)
        val lastPoint = currentStrokePoints.lastOrNull() ?: currentPoint
        
        val velocity = calculateVelocity(lastPoint, currentPoint)
        val targetWidth = calculateStrokeWidth(tool, paint.strokeWidth, pressure, velocity)

        // 配置 Paint
        val originalAlpha = paint.alpha
        val originalXfermode = paint.xfermode
        val originalWidth = paint.strokeWidth

        when (tool) {
            Tool.PENCIL -> paint.alpha = 50 // 低透明度
            Tool.MARKER -> {
                paint.alpha = 150
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            }
            else -> {}
        }

        paint.strokeWidth = targetWidth

        // 绘制线段
        segmentPath.reset()
        segmentPath.moveTo(lastPoint.x, lastPoint.y)
        segmentPath.lineTo(x, y)
        canvas.drawPath(segmentPath, paint)

        // 恢复 Paint 状态
        paint.alpha = originalAlpha
        paint.xfermode = originalXfermode
        paint.strokeWidth = originalWidth

        lastX = x
        lastY = y
        lastTime = timestamp
        currentStrokePoints.add(currentPoint)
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

        val tempPath = Path()
        val p = Paint(defaultPaint)
        
        for (stroke in visibleStrokes) {
            if (stroke.points.size < 2) continue
            
            p.color = stroke.color
            p.strokeWidth = stroke.baseWidth
            
            when (stroke.tool) {
                Tool.PENCIL -> p.alpha = 50
                Tool.MARKER -> {
                    p.alpha = 150
                    p.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
                }
                else -> {
                    p.alpha = 255
                    p.xfermode = null
                }
            }

            // 每一个线段独立绘制以支持物理感应带来的粗细变化
            for (i in 1 until stroke.points.size) {
                val p1 = stroke.points[i - 1]
                val p2 = stroke.points[i]
                
                val velocity = calculateVelocity(p1, p2)
                val segmentWidth = calculateStrokeWidth(stroke.tool, stroke.baseWidth, p2.pressure, velocity)
                
                p.strokeWidth = segmentWidth
                
                tempPath.reset()
                tempPath.moveTo(p1.x, p1.y)
                tempPath.lineTo(p2.x, p2.y)
                canvas.drawPath(tempPath, p)
            }
        }
    }
}

// --- Composable ---

@Composable
fun CanvasScreen() {
    // 状态管理
    val drawingData = remember { DrawingData() }
    val currentTool = remember { mutableStateOf(Tool.PEN) }
    
    // 用于记录 S-Pen 按钮按下前的工具，以便松开后切回
    val toolBeforeButton = remember { mutableStateOf<Tool?>(null) }
    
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
                                if (currentTool.value != Tool.STROKE_ERASER && drawingData.currentStrokePoints.isNotEmpty()) {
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
                                if (currentTool.value == Tool.STROKE_ERASER && drawingData.eraserX != -1f) {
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
                        
                        // 记录运动预测数据
                        predictorRef.value?.record(event)

                        // 1. 检查“仅手写笔”模式
                        if (drawingData.isStylusOnly && event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) {
                            return@setOnTouchListener false
                        }

                        // 2. S-Pen 侧边按钮逻辑：如果按下了侧边键，强制切换到橡皮擦
                        val isSideButtonDown = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                        if (isSideButtonDown && currentTool.value != Tool.STROKE_ERASER) {
                            toolBeforeButton.value = currentTool.value
                            currentTool.value = Tool.STROKE_ERASER
                        } else if (!isSideButtonDown && toolBeforeButton.value != null) {
                            currentTool.value = toolBeforeButton.value!!
                            toolBeforeButton.value = null
                        }

                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                // 告诉系统我们要最高帧率
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(maxFrameRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                                
                                synchronized(drawingData.lock) {
                                    drawingData.ensureBitmaps(v.width, v.height, strokePaint)
                                    drawingData.clearInProgressStroke()

                                    val pressure = event.pressure
                                    val time = event.eventTime

                                    if (currentTool.value != Tool.STROKE_ERASER) {
                                        // 记录增量绘制的起始点
                                        drawingData.lastX = event.x
                                        drawingData.lastY = event.y
                                        drawingData.lastTime = time
                                        drawingData.currentStrokePoints.add(DrawingPoint(event.x, event.y, pressure, time))
                                    } else {
                                        // 橡皮擦模式：设置位置并进行初次命中检测
                                        drawingData.eraserX = event.x
                                        drawingData.eraserY = event.y
                                        
                                        val thresholdSq = 30f * 30f
                                        val toRemove = mutableListOf<Stroke>()
                                        for (i in drawingData.visibleStrokes.size - 1 downTo 0) {
                                            val s = drawingData.visibleStrokes[i]
                                            // 先检查边界框，再检查点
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
                                            // ✅ 关键：立刻刷新后台层以显示擦除效果
                                            currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                        }
                                    }
                                    Unit
                                }
                                // 请求前台渲染
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_MOVE -> {
                                synchronized(drawingData.lock) {
                                    if (currentTool.value != Tool.STROKE_ERASER) {
                                        // 增量绘制历史点 (History Points)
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
                                        // 增量绘制当前点
                                        drawingData.drawIncrementalSegment(
                                            event.x, 
                                            event.y, 
                                            event.pressure,
                                            event.eventTime,
                                            currentTool.value,
                                            strokePaint
                                        )
                                    } else {
                                        // 橡皮擦模式：更新位置并进行持续命中检测
                                        drawingData.eraserX = event.x
                                        drawingData.eraserY = event.y
                                        
                                        val thresholdSq = 30f * 30f
                                        var changed = false
                                        
                                        // 检测当前点及其历史采样点
                                        val pointsToCheck = mutableListOf<DrawingPoint>()
                                        for (i in 0 until event.historySize) {
                                            pointsToCheck.add(DrawingPoint(event.getHistoricalX(i), event.getHistoricalY(i)))
                                        }
                                        pointsToCheck.add(DrawingPoint(event.x, event.y))

                                        for (pt in pointsToCheck) {
                                            for (i in drawingData.visibleStrokes.size - 1 downTo 0) {
                                                val s = drawingData.visibleStrokes[i]
                                                // 优化：先检查是否在 Bounds 内才进一步遍历点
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
                                            // ✅ 关键：立刻刷新后台层以显示擦除效果
                                            currentRenderer.renderMultiBufferedLayer(listOf(RenderParams(event.x, event.y)))
                                        }
                                    }
                                    Unit
                                }
                                
                                // 移动时刷新前台层
                                currentRenderer.renderFrontBufferedLayer(RenderParams(event.x, event.y))
                            }
                            
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    (v as? SurfaceView)?.holder?.surface?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }

                                synchronized(drawingData.lock) {
                                    if (currentTool.value != Tool.STROKE_ERASER) {
                                        if (drawingData.currentStrokePoints.isNotEmpty()) {
                                            // 1. 保存这一笔数据
                                            val newStroke = Stroke(
                                                points = drawingData.currentStrokePoints.toList(),
                                                color = strokePaint.color,
                                                baseWidth = strokePaint.strokeWidth,
                                                tool = currentTool.value
                                            )
                                            drawingData.visibleStrokes.add(newStroke)
                                            drawingData.undoStack.add(DrawAction.AddStroke(newStroke))
                                            drawingData.redoStack.clear()
                                            
                                            // 2. 增量提交
                                            drawingData.commitActiveToHistory()
                                        }
                                    } else {
                                        // 橡皮擦结束
                                        if (drawingData.erasedInCurrentGesture.isNotEmpty()) {
                                            drawingData.undoStack.add(DrawAction.RemoveStrokes(drawingData.erasedInCurrentGesture.toList()))
                                            drawingData.redoStack.clear()
                                        }
                                    }
                                    // 清理状态
                                    drawingData.clearInProgressStroke()
                                    Unit
                                }
                                
                                // 笔画结束后，请求刷新全层内容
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
                // 钢笔 (Pressure)
                IconButton(
                    modifier = Modifier.toolHover("Pen"),
                    onClick = {
                        currentTool.value = Tool.PEN
                        strokePaint.color = Color.parseColor("#001052")
                        strokePaint.strokeWidth = 5f
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Pen", 
                        tint = if (currentTool.value == Tool.PEN) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // 圆珠笔 (Velocity)
                IconButton(
                    modifier = Modifier.toolHover("Ballpoint"),
                    onClick = {
                        currentTool.value = Tool.BALLPOINT
                        strokePaint.color = Color.parseColor("#001052")
                        strokePaint.strokeWidth = 3f
                    }
                ) {
                    Icon(
                        Icons.Filled.Edit, 
                        contentDescription = "Ballpoint", 
                        tint = if (currentTool.value == Tool.BALLPOINT) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // 铅笔 (Low Alpha)
                IconButton(
                    modifier = Modifier.toolHover("Pencil"),
                    onClick = {
                        currentTool.value = Tool.PENCIL
                        strokePaint.color = Color.parseColor("#757575")
                        strokePaint.strokeWidth = 4f
                    }
                ) {
                    Icon(
                        Icons.Filled.HistoryEdu, 
                        contentDescription = "Pencil", 
                        tint = if (currentTool.value == Tool.PENCIL) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // 马克笔 (Multiply)
                IconButton(
                    modifier = Modifier.toolHover("Marker"),
                    onClick = {
                        currentTool.value = Tool.MARKER
                        strokePaint.color = Color.parseColor("#FFFF00") // 黄色荧光
                        strokePaint.strokeWidth = 40f
                    }
                ) {
                    Icon(
                        Icons.Filled.Brush, 
                        contentDescription = "Marker", 
                        tint = if (currentTool.value == Tool.MARKER) ComposeColor.Cyan else ComposeColor.White
                    )
                }
                // 笔画橡皮擦
                IconButton(
                    modifier = Modifier.toolHover("Stroke Eraser"),
                    onClick = {
                        currentTool.value = Tool.STROKE_ERASER
                    }
                ) {
                    Icon(
                        Icons.Filled.Backspace, 
                        contentDescription = "Stroke Eraser", 
                        tint = if (currentTool.value == Tool.STROKE_ERASER) ComposeColor.Cyan else ComposeColor.White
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