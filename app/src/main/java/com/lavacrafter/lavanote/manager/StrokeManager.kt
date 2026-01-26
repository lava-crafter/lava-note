package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.MotionEvent
import androidx.input.motionprediction.MotionEventPredictor
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import com.lavacrafter.lavanote.model.PenMode
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simple stroke manager that buffers pointer events and exposes drawable strokes.
 */
class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStroke>()

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 1f, tilt: Float = 0f): Int {
        val id = nextId.getAndIncrement()
        val points = mutableListOf(TimedPoint(x, y, eventTime, pressure, tilt, 0f))
        val path = Path().apply { moveTo(x, y) }
        activeStrokes[id] = InProgressStroke(id, brush, brush.toPaint(), points, path)
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        val stroke = activeStrokes[id] ?: return
        val lastPoint = stroke.points.last()
        val dx = event.x - lastPoint.x
        val dy = event.y - lastPoint.y
        val dt = (event.eventTime - lastPoint.time).coerceAtLeast(1L)
        val distance = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
        val velocity = distance / dt // pixels per ms

        val newPoint = TimedPoint(
            event.x, 
            event.y, 
            event.eventTime, 
            event.pressure, 
            event.getAxisValue(MotionEvent.AXIS_TILT),
            velocity
        )
        stroke.points.add(newPoint)
        
        // 针对不同模式优化 Path (如果是 Ballpoint，可能需要变宽，这里暂时只更新 Path)
        // 真正的变宽绘制通常需要分段绘制，目前的 drawPath 只能使用单一 paint
        stroke.path.lineTo(event.x, event.y)
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        val stroke = activeStrokes.remove(id) ?: return null
        val lastPoint = stroke.points.last()
        val dx = event.x - lastPoint.x
        val dy = event.y - lastPoint.y
        val dt = (event.eventTime - lastPoint.time).coerceAtLeast(1L)
        val velocity = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat() / dt

        val newPoint = TimedPoint(
            event.x, 
            event.y, 
            event.eventTime, 
            event.pressure, 
            event.getAxisValue(MotionEvent.AXIS_TILT),
            velocity
        )
        stroke.points.add(newPoint)
        stroke.path.lineTo(event.x, event.y)
        return Stroke(id, stroke.points.toList(), stroke.paint, stroke.brush, stroke.path)
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun getInProgressStroke(id: Int): InProgressStroke? {
        return activeStrokes[id]
    }

    fun drawStroke(canvas: Canvas, stroke: Stroke) {
        val brush = stroke.brush
        if (brush.penMode == PenMode.BALLPOINT || brush.toolType == ToolType.PEN) {
            // 变宽绘制逻辑
            drawVariableWidthStroke(canvas, stroke.points, stroke.paint, brush)
        } else {
            canvas.drawPath(stroke.path, stroke.paint)
        }
    }

    fun drawInProgressStroke(canvas: Canvas, stroke: InProgressStroke) {
        val brush = stroke.brush
        if (brush.penMode == PenMode.BALLPOINT || brush.toolType == ToolType.PEN) {
            drawVariableWidthStroke(canvas, stroke.points, stroke.paint, brush)
        } else {
            canvas.drawPath(stroke.path, stroke.paint)
        }
    }

    private fun drawVariableWidthStroke(canvas: Canvas, points: List<TimedPoint>, basePaint: Paint, brush: Brush) {
        if (points.size < 2) return
        
        val paint = Paint(basePaint)
        for (i in 0 until points.size - 1) {
            val p1 = points[i]
            val p2 = points[i + 1]
            
            // 计算宽度
            val width = when {
                brush.toolType == ToolType.ERASER -> brush.size
                brush.penMode == PenMode.BALLPOINT -> {
                    // 速度越快越细：Base / (1 + velocity * factor)
                    brush.size / (1f + p2.velocity * 0.5f).coerceIn(0.5f, 3.0f)
                }
                else -> {
                    // 压力感应
                    brush.size * p2.pressure.coerceIn(0.1f, 2.0f)
                }
            }
            
            paint.strokeWidth = width
            canvas.drawLine(p1.x, p1.y, p2.x, p2.y, paint)
        }
    }

    fun drawPrediction(canvas: Canvas, strokeId: Int, predictor: MotionEventPredictor) {
        val stroke = activeStrokes[strokeId] ?: return
        val lastPoint = stroke.points.lastOrNull() ?: return
        
        val predictedEvent = predictor.predict() ?: return
        
        val paint = stroke.paint
        val path = Path()
        path.moveTo(lastPoint.x, lastPoint.y)
        
        // 将预测点连成线
        for (i in 0 until predictedEvent.historySize) {
            path.lineTo(predictedEvent.getHistoricalX(i), predictedEvent.getHistoricalY(i))
        }
        path.lineTo(predictedEvent.x, predictedEvent.y)
        
        canvas.drawPath(path, paint)
    }

    /**
     * 笔画橡皮擦检测：找出所有与圆（橡皮擦）相交的笔迹
     */
    fun pickStrokes(x: Float, y: Float, radius: Float, strokes: List<Stroke>): List<Stroke> {
        val radiusSq = radius * radius
        return strokes.filter { stroke ->
            stroke.points.any { pt ->
                val dx = pt.x - x
                val dy = pt.y - y
                (dx * dx + dy * dy) <= radiusSq
            }
        }
    }
}

data class TimedPoint(
    val x: Float, 
    val y: Float, 
    val time: Long, 
    val pressure: Float = 1.0f,
    val tilt: Float = 0f,
    val velocity: Float = 0f
)

data class InProgressStroke(
    val id: Int,
    val brush: Brush,
    val paint: Paint,
    val points: MutableList<TimedPoint>,
    val path: Path
)

data class Stroke(
    val id: Int,
    val points: List<TimedPoint>,
    val paint: Paint,
    val brush: Brush,
    val path: Path
)
