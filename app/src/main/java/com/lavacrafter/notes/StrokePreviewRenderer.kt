// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.ink.geometry.outlinesToPath
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint

internal object StrokePreviewRenderer {
    fun drawStroke(
        canvas: Canvas,
        stroke: Stroke,
        alphaMultiplier: Float = 1f,
        colorOverride: Int? = null,
    ) {
        val shape = stroke.inkStroke.shape
        drawOutlineOrPointFallback(
            points = stroke.points,
            color = colorOverride ?: stroke.brush.color,
            alphaMultiplier = alphaMultiplier,
            strokeWidth = stroke.brush.size,
            renderGroupCount = shape::getRenderGroupCount,
            outlinePathForGroup = shape::outlinesToPath,
            drawPath = canvas::drawPath,
        )
    }

    internal fun drawOutlineOrPointFallback(
        points: List<StrokePoint>,
        color: Int,
        alphaMultiplier: Float,
        strokeWidth: Float,
        renderGroupCount: () -> Int,
        outlinePathForGroup: (Int) -> Path,
        drawPath: (Path, Paint) -> Unit,
    ): Boolean {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = (android.graphics.Color.alpha(color) * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.FILL
        }

        val groupCount = runCatching(renderGroupCount).getOrElse { error ->
            android.util.Log.w("StrokePreviewRenderer", "getRenderGroupCount failed", error)
            0
        }
        var drewFromOutlines = false
        for (groupIndex in 0 until groupCount) {
            try {
                val path = outlinePathForGroup(groupIndex)
                if (!path.isEmpty) {
                    drawPath(path, paint)
                    drewFromOutlines = true
                }
            } catch (t: Throwable) {
                android.util.Log.w("StrokePreviewRenderer", "outlinesToPath failed for group=$groupIndex", t)
            }
        }
        if (drewFromOutlines) {
            return true
        }

        if (points.isEmpty()) {
            return false
        }

        val path = Path()
        path.moveTo(points[0].x, points[0].y)
        for (index in 1 until points.size) {
            val point = points[index]
            path.lineTo(point.x, point.y)
        }

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = (android.graphics.Color.alpha(color) * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        drawPath(path, strokePaint)
        return false
    }

    internal fun shouldDrawCachedMesh(isHardwareAccelerated: Boolean): Boolean = !isHardwareAccelerated

    fun drawSelectionShadow(canvas: Canvas, stroke: Stroke, displayScale: Float) {
        val shadowOffset = 3f / displayScale.coerceAtLeast(0.001f)
        canvas.save()
        try {
            canvas.translate(shadowOffset, shadowOffset)
            drawStroke(
                canvas = canvas,
                stroke = stroke,
                alphaMultiplier = 0.28f,
                colorOverride = android.graphics.Color.parseColor("#2196F3"),
            )
        } finally {
            canvas.restore()
        }
    }

}
