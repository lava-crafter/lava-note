package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.ink.geometry.outlinesToPath
import com.lavacrafter.notes.manager.extractMeshFromInkStroke
import com.lavacrafter.notes.manager.MeshGeom
import com.lavacrafter.notes.manager.Stroke

internal object StrokePreviewRenderer {
    fun drawStroke(
        canvas: Canvas,
        stroke: Stroke,
        alphaMultiplier: Float = 1f,
        colorOverride: Int? = null,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorOverride ?: stroke.brush.color
            alpha = (alpha * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.FILL
        }

        val geometry = stroke.geomData ?: extractMeshFromInkStroke(stroke.inkStroke).also { extractedGeometry ->
            if (extractedGeometry.isNotEmpty()) {
                stroke.geomData = extractedGeometry
            }
        }
        // drawVertices is not reliable on a hardware-accelerated View canvas. In
        // particular it can return normally while producing no pixels, which made
        // selected strokes disappear as soon as the history layer hid them for a
        // lasso transform. Prefer the Ink outline path on hardware canvases and
        // retain the cached mesh fast path for software/bitmap rendering.
        if (shouldDrawCachedMesh(canvas.isHardwareAccelerated) &&
            !geometry.isNullOrEmpty() &&
            drawGeometry(canvas, geometry, paint)
        ) {
            return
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
            color = colorOverride ?: stroke.brush.color
            alpha = (alpha * alphaMultiplier).toInt().coerceIn(0, 255)
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeWidth = stroke.brush.size
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, strokePaint)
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

    private fun drawGeometry(canvas: Canvas, geometry: List<MeshGeom>, paint: Paint): Boolean {
        var drewAnyMesh = false
        geometry.forEach { mesh ->
            if (mesh.vertices.size < 6 || mesh.indices.size < 3) {
                return@forEach
            }
            try {
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    mesh.vertices.size,
                    mesh.vertices,
                    0,
                    null,
                    0,
                    null,
                    0,
                    mesh.indices,
                    0,
                    mesh.indices.size,
                    paint
                )
                drewAnyMesh = true
            } catch (t: Throwable) {
                android.util.Log.w("StrokePreviewRenderer", "drawVertices failed for cached geometry", t)
            }
        }
        return drewAnyMesh
    }
}
