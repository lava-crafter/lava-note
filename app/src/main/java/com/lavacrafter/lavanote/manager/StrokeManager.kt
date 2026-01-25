package com.lavacrafter.lavanote.manager

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.MotionEvent
import com.lavacrafter.lavanote.model.Brush
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simple stroke manager that buffers pointer events and exposes drawable strokes.
 */
class StrokeManager {
    private val nextId = AtomicInteger(1)
    private val activeStrokes = mutableMapOf<Int, InProgressStroke>()

    fun startStroke(x: Float, y: Float, eventTime: Long, brush: Brush): Int {
        val id = nextId.getAndIncrement()
        activeStrokes[id] = InProgressStroke(id, brush, brush.toPaint(), mutableListOf(PointF(x, y)))
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent) {
        activeStrokes[id]?.points?.add(PointF(event.x, event.y))
    }

    fun finishStroke(id: Int, event: MotionEvent): Stroke? {
        val stroke = activeStrokes.remove(id) ?: return null
        stroke.points.add(PointF(event.x, event.y))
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
}

private data class InProgressStroke(
    val id: Int,
    val brush: Brush,
    val paint: Paint,
    val points: MutableList<PointF>
)

data class Stroke(
    val id: Int,
    val points: List<PointF>,
    val paint: Paint,
    val brush: Brush
)
