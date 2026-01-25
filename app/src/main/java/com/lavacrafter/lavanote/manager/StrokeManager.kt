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

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush, pressure: Float = 1f): Int {
        val id = nextId.getAndIncrement()
        activeStrokes[id] = InProgressStroke(id, brush, brush.toPaint(), mutableListOf(TimedPoint(x, y, eventTime, pressure)))
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        activeStrokes[id]?.points?.add(TimedPoint(event.x, event.y, event.eventTime, event.getPressure()))
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        val stroke = activeStrokes.remove(id) ?: return null
        stroke.points.add(TimedPoint(event.x, event.y, event.eventTime, event.getPressure()))
        return Stroke(id, stroke.points.toList(), stroke.paint, stroke.brush)
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun getInProgressStroke(id: Int): Stroke? {
        return activeStrokes[id]?.let { inProgress ->
            Stroke(inProgress.id, inProgress.points.toList(), inProgress.paint, inProgress.brush)
        }
    }

    fun drawStroke(canvas: Canvas, stroke: Stroke?, overrideBrush: Brush? = null) {
        if (stroke == null || stroke.points.size < 2) {
            return
        }
        val paint = overrideBrush?.toPaint() ?: stroke.paint
        val path = Path().apply {
            val iterator = stroke.points.iterator()
            if (iterator.hasNext()) {
                val first = iterator.next()
                moveTo(first.x, first.y)
            }
            while (iterator.hasNext()) {
                val point = iterator.next()
                lineTo(point.x, point.y)
            }
        }
        canvas.drawPath(path, paint)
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
        
        // 关键：预测事件是系统复用的，使用完最好不要持有引用（虽然此处是局部变量）
    }
}

data class TimedPoint(val x: Float, val y: Float, val time: Long, val pressure: Float = 1.0f)

private data class InProgressStroke(
    val id: Int,
    val brush: Brush,
    val paint: Paint,
    val points: MutableList<TimedPoint>
)

data class Stroke(
    val id: Int,
    val points: List<TimedPoint>,
    val paint: Paint,
    val brush: Brush
)
