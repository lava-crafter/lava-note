package com.lavacrafter.lavanote

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.ink.geometry.outlinesToPath
import com.lavacrafter.lavanote.manager.Stroke

internal object StrokePreviewRenderer {
    fun drawStroke(canvas: Canvas, stroke: Stroke, alphaMultiplier: Float = 1f) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stroke.brush.color
            alpha = (alpha * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.FILL
        }

        val shape = stroke.inkStroke.shape
        val renderGroupCount = shape.getRenderGroupCount()
        var drewFromOutlines = false
        for (groupIndex in 0 until renderGroupCount) {
            try {
                val path = shape.outlinesToPath(groupIndex)
                if (!path.isEmpty) {
                    canvas.drawPath(path, paint)
                    drewFromOutlines = true
                }
            } catch (t: Throwable) {
                android.util.Log.w("StrokePreviewRenderer", "outlinesToPath failed for group=$groupIndex", t)
            }
        }
        if (drewFromOutlines) {
            return
        }

        val points = stroke.points
        if (points.isEmpty()) {
            return
        }

        val path = Path()
        path.moveTo(points[0].x, points[0].y)
        for (index in 1 until points.size) {
            val point = points[index]
            path.lineTo(point.x, point.y)
        }

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stroke.brush.color
            alpha = (alpha * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeWidth = stroke.brush.size
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, strokePaint)
    }
}
