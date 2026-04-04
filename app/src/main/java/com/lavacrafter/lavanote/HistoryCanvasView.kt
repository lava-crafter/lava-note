package com.lavacrafter.lavanote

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
import com.lavacrafter.lavanote.model.PageLayout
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
        android.util.Log.d("HistoryCanvasView", "rebuildHistory: start")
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
        android.util.Log.d("HistoryCanvasView", "updateRootNode: strokes=${strokeNodes.size}")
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
            android.util.Log.d("HistoryCanvasView", "drawStrokeToCanvas: stroke=${stroke.id} rendered by outlines")
            return
        }

        val meshList = stroke.geomData ?: return
        android.util.Log.d("HistoryCanvasView", "drawStrokeToCanvas: stroke=${stroke.id} fallback to mesh; meshes=${meshList.size}")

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
                android.util.Log.d("HistoryCanvasView", "drawStrokeToCanvas: stroke=${stroke.id} rendered by points")
            }
            return
        }
        
        meshList.forEachIndexed { meshIdx, mesh ->
            val vertexCount = mesh.vertices.size / 2
            val indexCount = mesh.indices.size
            
            android.util.Log.d("HistoryCanvasView", "Mesh $meshIdx: verts=$vertexCount indices=$indexCount triangles=${indexCount/3}")
            
            if (vertexCount <= 0 || indexCount <= 0) {
                android.util.Log.w("HistoryCanvasView", "Skipping mesh $meshIdx: vertexCount=$vertexCount indexCount=$indexCount")
                return@forEachIndexed
            }
            
            // 验证索引有效性
            var maxIndex = -1
            for (idx in 0 until indexCount) {
                val i = mesh.indices[idx].toInt() and 0xFFFF
                if (i >= vertexCount) {
                    android.util.Log.e("HistoryCanvasView", "Invalid index at $idx: value=$i >= vertexCount=$vertexCount")
                    return@forEachIndexed
                }
                if (i > maxIndex) maxIndex = i
            }
            
            android.util.Log.d("HistoryCanvasView", "Mesh $meshIdx: maxIndex=$maxIndex (valid for vertexCount=$vertexCount)")
            
            try {
                // 首先尝试使用drawVertices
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
                android.util.Log.e("HistoryCanvasView", "drawVertices failed, falling back to Path: ${e.message}")
                // 备用方案：使用Path绘制三角形
                drawMeshAsPath(canvas, mesh, paint)
            }
        }
    }
    
    private fun drawMeshAsPath(canvas: Canvas, mesh: MeshGeom, paint: Paint) {
        val vertices = mesh.vertices
        val indices = mesh.indices
        
        // 验证顶点数据完整性
        if (vertices.size % 2 != 0) {
            android.util.Log.e("HistoryCanvasView", "Invalid vertex array: size=${vertices.size} (not even)")
            return
        }
        
        // 检查顶点数据是否包含NaN或无穷大
        var hasInvalidVertex = false
        for (i in vertices.indices) {
            if (!vertices[i].isFinite()) {
                android.util.Log.e("HistoryCanvasView", "Invalid vertex at index $i: ${vertices[i]}")
                hasInvalidVertex = true
                break
            }
        }
        
        if (hasInvalidVertex) {
            android.util.Log.e("HistoryCanvasView", "Skipping mesh with invalid vertices")
            return
        }
        
        val path = android.graphics.Path()
        var drawnTriangles = 0
        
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
                    drawnTriangles++
                }
            }
        }
        android.util.Log.d("HistoryCanvasView", "Drew ${drawnTriangles}/${indices.size / 3} triangles using Path method")
    }

    var viewportRect: RectF? = null

    override fun onDraw(canvas: Canvas) {
        android.util.Log.d("HistoryCanvasView", "onDraw: forcing direct draw")

        canvas.save()
        canvas.concat(transformMatrix)
        val pageSize = pageSize
        val totalHeight = documentHeightPx
        val visibleRect = viewportRect
        if (pageSize != null) {
            val pageLayout = PageLayout(pageSize.width.toFloat(), pageSize.height.toFloat(), pageGapPx)
            val effectiveDocumentHeight = (totalHeight ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
            val pageSpecs = pageLayout.pageSpecs(effectiveDocumentHeight)
            drawingData?.let { data ->
                synchronized(data.lock) {
                    pageSpecs.forEach pageLoop@{ pageSpec ->
                        val paperRect = RectF(0f, pageSpec.topPx, pageLayout.pageWidthPx, pageSpec.bottomPx)
                        if (visibleRect != null && !intersectsViewport(paperRect.left, paperRect.top, paperRect.right, paperRect.bottom)) {
                            return@pageLoop
                        }

                        canvas.drawRect(paperRect, paperBackgroundPaint)
                        val pageStrokes = data.strokesInPage(pageSpec.index)
                        if (pageStrokes.isNotEmpty()) {
                            canvas.save()
                            canvas.clipRect(paperRect)
                            pageStrokes.forEach strokeLoop@{ stroke ->
                                val bounds = stroke.bounds
                                if (visibleRect != null && bounds != null) {
                                    if (!intersectsViewport(bounds.left, bounds.top, bounds.right, bounds.bottom)) {
                                        return@strokeLoop
                                    }
                                }
                                drawStrokeToCanvas(canvas, stroke)
                            }
                            canvas.restore()
                        }
                    }
                }
            }
        } else {
            val dimensions = canvasConfig.dimensions
            if (dimensions != null) {
                val paperRect = RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
                canvas.drawRect(paperRect, paperBackgroundPaint)
            }
        }
        if (pageSize == null) {
            drawingData?.let { data ->
                synchronized(data.lock) {
                    val pageStrokes = data.strokesInPage(0)
                    if (pageStrokes.isNotEmpty()) {
                        val dimensions = canvasConfig.dimensions
                        if (dimensions != null) {
                            canvas.save()
                            canvas.clipRect(RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()))
                            pageStrokes.forEach { stroke ->
                                val bounds = stroke.bounds
                                if (visibleRect != null && bounds != null) {
                                    if (!intersectsViewport(bounds.left, bounds.top, bounds.right, bounds.bottom)) {
                                        return@forEach
                                    }
                                }
                                drawStrokeToCanvas(canvas, stroke)
                            }
                            canvas.restore()
                        }
                    }
                }
            }
        }
        canvas.restore()
    }
}
