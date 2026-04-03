package com.lavacrafter.lavanote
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

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.util.AttributeSet
import android.util.Size
import android.view.View
import androidx.annotation.RequiresApi
import androidx.ink.geometry.outlinesToPath
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.manager.MeshGeom
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.model.CanvasConfig
import com.lavacrafter.lavanote.model.CanvasViewportTransform
import kotlin.math.min

class HistoryCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var rootRenderNode: RenderNode? = null
    private val transformMatrix = Matrix()
    private var drawingData: DrawingData? = null
    var hiddenStrokeIds: Set<Int> = emptySet()
        set(value) {
            if (field == value) {
                return
            }
            field = value.toSet()
            rebuildHistory()
        }
    var canvasConfig: CanvasConfig = CanvasConfig()
        set(value) {
            field = value
            setLayerType(
                if (value.dimensions != null) LAYER_TYPE_SOFTWARE else LAYER_TYPE_HARDWARE,
                null
            )
            postInvalidate()
        }
    private val paperBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(10f, 5f, 5f, android.graphics.Color.argb(80, 0, 0, 0))
    }

    var pageSize: Size? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var documentHeightPx: Float? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    var pageGapPx: Float = 0f
        set(value) {
            if (field == value) {
                return
            }
            field = value
            postInvalidate()
        }

    private fun intersectsViewport(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ): Boolean {
        val viewport = viewportRect ?: return true
        return left < viewport.right && right > viewport.left && top < viewport.bottom && bottom > viewport.top
    }
    
    // Maintain a list of internal RenderNodes or placeholders for each stroke
    private val strokeNodes = mutableListOf<RenderNode>()

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rootRenderNode = RenderNode("HistoryLayer")
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rootRenderNode?.setPosition(0, 0, right - left, bottom - top)
        }
        if (changed) {
            rebuildHistory()
        }
    }

    fun initData(data: DrawingData) {
        this.drawingData = data
        rebuildHistory()
    }

    fun setViewportTransform(viewportTransform: CanvasViewportTransform) {
        transformMatrix.set(viewportTransform.documentToScreenMatrix())
        postInvalidate()
    }

    @Deprecated("Use setViewportTransform")
    fun setTransform(matrix: Matrix) {
        transformMatrix.set(matrix)
        postInvalidate()
    }

    fun addStroke(stroke: Stroke) {
        if (stroke.id in hiddenStrokeIds) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val node = createStrokeRenderNode(stroke)
            strokeNodes.add(node)
            updateRootNode()
        }
        postInvalidate()
    }

    fun removeStrokes(toRemove: List<Stroke>) {
        rebuildHistory()
    }

    fun rebuildHistory() {
        strokeNodes.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            drawingData?.let { data ->
                synchronized(data.lock) {
                    val currentStrokes = ArrayList(data.strokes)
                    currentStrokes.forEach { stroke ->
                        if (stroke.id in hiddenStrokeIds) {
                            return@forEach
                        }
                        strokeNodes.add(createStrokeRenderNode(stroke))
                    }
                }
            }
            updateRootNode()
        }
        postInvalidate()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createStrokeRenderNode(stroke: Stroke): RenderNode {
        val node = RenderNode("Stroke_${stroke.id}")
        val b = stroke.bounds
        
        if (b != null) {
            node.setPosition(
                b.left.toInt() - 1, 
                b.top.toInt() - 1, 
                b.right.toInt() + 1, 
                b.bottom.toInt() + 1
            )
            val canvas = node.beginRecording()
            canvas.translate(-b.left + 1f, -b.top + 1f)
            drawStrokeToCanvas(canvas, stroke)
            node.endRecording()
        } else {
            node.setPosition(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
            val canvas = node.beginRecording()
            drawStrokeToCanvas(canvas, stroke)
            node.endRecording()
        }
        return node
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun updateRootNode() {
        val root = rootRenderNode ?: return
        root.setPosition(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        val canvas = root.beginRecording()
        strokeNodes.forEach { node ->
            canvas.drawRenderNode(node)
        }
        root.endRecording()
    }

    private fun drawStrokeToCanvas(canvas: Canvas, stroke: Stroke) {
        val paint = Paint().apply {
            color = stroke.brush.color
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
                android.util.Log.w("HistoryCanvasView", "outlinesToPath failed for group=$groupIndex", t)
            }
        }
        if (drewFromOutlines) {
            return
        }

        val meshList = stroke.geomData ?: return

        if (meshList.isEmpty()) {
            val points = stroke.points
            if (points.isNotEmpty()) {
                val path = android.graphics.Path()
                path.moveTo(points[0].x, points[0].y)
                for (index in 1 until points.size) {
                    val point = points[index]
                    path.lineTo(point.x, point.y)
                }
                val strokePaint = Paint().apply {
                    color = stroke.brush.color
                    isAntiAlias = true
                    style = Paint.Style.STROKE
                    strokeWidth = stroke.brush.size
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawPath(path, strokePaint)
            }
            return
        }
        
        meshList.forEach { mesh ->
            val vertexCount = mesh.vertices.size / 2
            val indexCount = mesh.indices.size
            
            if (vertexCount <= 0 || indexCount <= 0) {
                return@forEach
            }
            
            for (idx in 0 until indexCount) {
                val i = mesh.indices[idx].toInt() and 0xFFFF
                if (i >= vertexCount) {
                    return@forEach
                }
            }
            
            try {
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    vertexCount,
                    mesh.vertices,
                    0,
                    null,
                    0,
                    null,
                    0,
                    mesh.indices,
                    0,
                    indexCount,
                    paint
                )
            } catch (e: Exception) {
                drawMeshAsPath(canvas, mesh, paint)
            }
        }
    }
    
    private fun drawMeshAsPath(canvas: Canvas, mesh: MeshGeom, paint: Paint) {
        val vertices = mesh.vertices
        val indices = mesh.indices
        
        // 验证顶点数据完整性
        if (vertices.size % 2 != 0) {
            return
        }
        
        // 检查顶点数据是否包含NaN或无穷大
        var hasInvalidVertex = false
        for (i in vertices.indices) {
            if (!vertices[i].isFinite()) {
                hasInvalidVertex = true
                break
            }
        }
        
        if (hasInvalidVertex) {
            return
        }
        
        val path = android.graphics.Path()
        
        // 每次绘制一个三角形
        for (i in indices.indices step 3) {
            if (i + 2 < indices.size) {
                val i0 = indices[i].toInt() and 0xFFFF
                val i1 = indices[i + 1].toInt() and 0xFFFF
                val i2 = indices[i + 2].toInt() and 0xFFFF
                
                val x0 = vertices[i0 * 2]
                val y0 = vertices[i0 * 2 + 1]
                val x1 = vertices[i1 * 2]
                val y1 = vertices[i1 * 2 + 1]
                val x2 = vertices[i2 * 2]
                val y2 = vertices[i2 * 2 + 1]
                
                // 验证顶点是否有效且不形成退化三角形
                if (x0.isFinite() && y0.isFinite() && x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite()) {
                    path.reset()
                    path.moveTo(x0, y0)
                    path.lineTo(x1, y1)
                    path.lineTo(x2, y2)
                    path.close()
                    
                    canvas.drawPath(path, paint)
                }
            }
        }
    }

    var viewportRect: RectF? = null

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(transformMatrix)
        val pageSize = pageSize
        val totalHeight = documentHeightPx
        if (pageSize != null) {
            val pageWidth = pageSize.width.toFloat()
            val pageHeight = pageSize.height.toFloat()
            val effectiveDocumentHeight = (totalHeight ?: pageHeight).coerceAtLeast(pageHeight)
            val visibleRect = viewportRect
            var pageTop = 0f
            while (pageTop < effectiveDocumentHeight) {
                val pageBottom = min(pageTop + pageHeight, effectiveDocumentHeight)
                if (visibleRect == null || intersectsViewport(0f, pageTop, pageWidth, pageBottom)) {
                    val paperRect = RectF(0f, pageTop, pageWidth, pageBottom)
                    canvas.drawRect(paperRect, paperBackgroundPaint)
                }
                pageTop += pageHeight + pageGapPx
            }
        } else {
            val dimensions = canvasConfig.dimensions
            if (dimensions != null) {
                val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                canvas.drawRect(paperRect, paperBackgroundPaint)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rootRenderNode?.let { canvas.drawRenderNode(it) }
        } else {
            drawingData?.let { data ->
                synchronized(data.lock) {
                    val currentStrokes = ArrayList(data.strokes)
                    val vp = viewportRect
                    currentStrokes.forEach { stroke ->
                        val bounds = stroke.bounds
                        if (vp != null && bounds != null) {
                            if (!intersectsViewport(bounds.left, bounds.top, bounds.right, bounds.bottom)) return@forEach
                        }
                        drawStrokeToCanvas(canvas, stroke)
                    }
                }
            }
        }
        canvas.restore()
    }
}
