package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.MotionEvent
import androidx.input.motionprediction.MotionEventPredictor
import com.lavacrafter.lavanote.model.Brush
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simple stroke manager that buffers pointer events and exposes drawable strokes.
 */
class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStroke>()

    // 用于橡皮擦绘制的画笔
    private val eraserCirclePaint = Paint().apply {
        color = android.graphics.Color.parseColor("#979797")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 1f): Int {
        val id = nextId.getAndIncrement()
        val points = mutableListOf(TimedPoint(x, y, eventTime, pressure))
        val path = Path().apply { moveTo(x, y) }
        activeStrokes[id] = InProgressStroke(id, brush, brush.toPaint(), points, path)
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        val stroke = activeStrokes[id] ?: return
        val newPoint = TimedPoint(event.x, event.y, event.eventTime, event.getPressure())
        stroke.points.add(newPoint)
        stroke.path.lineTo(newPoint.x, newPoint.y)
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        val stroke = activeStrokes.remove(id) ?: return null
        val newPoint = TimedPoint(event.x, event.y, event.eventTime, event.getPressure())
        stroke.points.add(newPoint)
        stroke.path.lineTo(newPoint.x, newPoint.y)
        return Stroke(id, stroke.points.toList(), stroke.paint, stroke.brush, stroke.path)
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun getInProgressStroke(id: Int): InProgressStroke? {
        return activeStrokes[id]
    }

    fun drawStroke(canvas: Canvas, stroke: Stroke) {
        canvas.drawPath(stroke.path, stroke.paint)
    }

    fun drawInProgressStroke(canvas: Canvas, stroke: InProgressStroke) {
        canvas.drawPath(stroke.path, stroke.paint)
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

    fun drawEraserCircle(canvas: Canvas, x: Float, y: Float, radius: Float) {
        canvas.drawCircle(x, y, radius, eraserCirclePaint)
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

data class TimedPoint(val x: Float, val y: Float, val time: Long, val pressure: Float = 1.0f)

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
