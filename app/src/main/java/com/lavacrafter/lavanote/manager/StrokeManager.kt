package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.MotionEvent
import androidx.compose.ui.graphics.toArgb
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.ToolType
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStroke>()

    // 配置参数
    private val SMOOTHING_FACTOR = 0.6f // 稍微降低平滑因子，提高跟随性
    
    // 压感灵敏度配置
    private val MIN_PRESSURE_SCALE = 0.8f
    private val MAX_PRESSURE_SCALE = 1.3f

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 0.5f, tilt: Float = 0f): Int {
        val id = nextId.getAndIncrement()
        
        // 初始点：起笔时宽度通常较细，给一个默认的起始缩放
        val initialScale = if (brush.penMode == PenMode.FOUNTAIN_PEN) 0.8f else 1.0f
        val startPoint = ProcessedPoint(x, y, pressure, tilt, eventTime, width = brush.size * initialScale)
        
        val points = mutableListOf(startPoint)
        val path = Path() 
        
        if (brush.type == ToolType.HIGHLIGHTER) {
             path.moveTo(x, y)
        }

        activeStrokes[id] = InProgressStroke(
            id = id,
            brush = brush,
            basePaint = brush.toPaint(),
            rawPoints = points,
            displayPath = path
        )
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        val stroke = activeStrokes[id] ?: return
        val historySize = event.historySize
        for (i in 0 until historySize) {
            addPointToStroke(stroke, event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalPressure(i), event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i), event.getHistoricalEventTime(i))
        }
        addPointToStroke(stroke, event.x, event.y, event.pressure, event.getAxisValue(MotionEvent.AXIS_TILT), event.eventTime)
    }
    
    private fun addPointToStroke(stroke: InProgressStroke, x: Float, y: Float, rawPressure: Float, tilt: Float, time: Long) {
        val lastPoint = stroke.rawPoints.last()
        
        // 1. 距离过滤
        val dist = hypot(x - lastPoint.x, y - lastPoint.y)
        if (dist < 1f) return // 稍微降低过滤阈值，提升小字精度

        // 2. 计算速度 (像素/毫秒)
        val dt = (time - lastPoint.time).coerceAtLeast(1)
        val velocity = dist / dt
        
        // 3. 计算目标宽度
        var targetWidth = stroke.brush.size
        
        when (stroke.brush.penMode) {
            PenMode.FOUNTAIN_PEN -> {
                // 修复：使用更温和的压感曲线
                // 将 Pressure(0~1) 映射到 (MIN ~ MAX)
                // 增加 clamp 防止异常压力值导致线条爆炸
                val validPressure = rawPressure.coerceIn(0f, 1f)
                // 线性插值：(pressure * range) + min
                val pFactor = MIN_PRESSURE_SCALE + (validPressure * (MAX_PRESSURE_SCALE - MIN_PRESSURE_SCALE))
                targetWidth *= pFactor
            }
            PenMode.BALLPOINT_PEN -> {
                // 圆珠笔：速度越快越细，但也加了限制，防止消失
                val vFactor = (1.0f - (velocity * 0.15f)).coerceIn(0.6f, 1.1f)
                targetWidth *= vFactor
            }
            else -> {} // FIXED 模式不变
        }

        // 4. 平滑处理
        val smoothedWidth = lastPoint.width * SMOOTHING_FACTOR + targetWidth * (1 - SMOOTHING_FACTOR)
        val smoothedPressure = lastPoint.pressure * SMOOTHING_FACTOR + rawPressure * (1 - SMOOTHING_FACTOR)

        val newPoint = ProcessedPoint(x, y, smoothedPressure, tilt, time, smoothedWidth)
        stroke.rawPoints.add(newPoint)

        // 5. 增量更新路径 (解决 O(N²) 性能问题)
        if (stroke.brush.type == ToolType.HIGHLIGHTER) {
            // 记号笔：简单的单线 Path
            val midX = (lastPoint.x + x) / 2
            val midY = (lastPoint.y + y) / 2
            if (stroke.rawPoints.size == 2) {
                stroke.displayPath.lineTo(midX, midY)
            } else {
                stroke.displayPath.quadTo(lastPoint.x, lastPoint.y, midX, midY)
            }
        } else {
            // 普通笔迹：增量生成轮廓
            appendSegmentToPath(stroke, lastPoint, newPoint)
        }
    }

    // 增量添加一段笔迹的轮廓
    private fun appendSegmentToPath(stroke: InProgressStroke, p1: ProcessedPoint, p2: ProcessedPoint) {
        val h1 = p1.width / 2
        val h2 = p2.width / 2
        if (h1.isNaN() || h2.isNaN()) return

        val path = stroke.displayPath
        
        // 计算法线方向
        val angle = atan2(p2.y - p1.y, p2.x - p1.x)
        val normal = angle + Math.PI / 2
        val cosN = cos(normal).toFloat()
        val sinN = sin(normal).toFloat()
        
        // 边缘点
        val dx1 = cosN * h1
        val dy1 = sinN * h1
        val dx2 = cosN * h2
        val dy2 = sinN * h2

        // 添加连接四边形
        path.moveTo(p1.x + dx1, p1.y + dy1)
        path.lineTo(p2.x + dx2, p2.y + dy2)
        path.lineTo(p2.x - dx2, p2.y - dy2)
        path.lineTo(p1.x - dx1, p1.y - dy1)
        path.close()

        // 添加末端圆形连接，保证转折处圆润且无缝隙
        path.addCircle(p2.x, p2.y, h2, Path.Direction.CW)
        
        // 如果是第一段，补上起点的圆
        if (stroke.rawPoints.size == 2) {
            path.addCircle(p1.x, p1.y, h1, Path.Direction.CW)
        }
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        addToStroke(id, event)
        val inProgress = activeStrokes.remove(id) ?: return null
        
        return Stroke(
            id = inProgress.id,
            brush = inProgress.brush,
            path = Path(inProgress.displayPath),
            paint = Paint(inProgress.basePaint).apply {
                if (inProgress.brush.type != ToolType.HIGHLIGHTER) {
                    style = Paint.Style.FILL
                }
            }
        )
    }
    
    fun getInProgressStroke(id: Int): InProgressStroke? = activeStrokes[id]
    
    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun drawStroke(canvas: Canvas, stroke: Stroke) {
        canvas.drawPath(stroke.path, stroke.paint)
    }

    fun drawStroke(canvas: Canvas, stroke: InProgressStroke) {
        val paint = stroke.basePaint
        if (stroke.brush.type == ToolType.HIGHLIGHTER) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke.rawPoints.lastOrNull()?.width ?: stroke.brush.size
        } else {
            paint.style = Paint.Style.FILL
        }
        canvas.drawPath(stroke.displayPath, paint)
    }
}

// ---- Data Models ----

data class InProgressStroke(
    val id: Int,
    val brush: Brush,
    val basePaint: Paint,
    val rawPoints: MutableList<ProcessedPoint>,
    val displayPath: Path
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val path: Path,
    val paint: Paint
)

data class ProcessedPoint(
    val x: Float, 
    val y: Float, 
    val pressure: Float, 
    val tilt: Float, 
    val time: Long,
    val width: Float
)