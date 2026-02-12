package com.lavacrafter.lavanote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderNode
import android.os.Build
import android.util.AttributeSet
import android.view.View
import androidx.annotation.RequiresApi
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.manager.MeshGeom
import com.lavacrafter.lavanote.data.DrawingData

class HistoryCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var rootRenderNode: RenderNode? = null
    private val transformMatrix = Matrix()
    private var drawingData: DrawingData? = null
    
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

    fun setTransform(matrix: Matrix) {
        transformMatrix.set(matrix)
        invalidate()
    }

    fun addStroke(stroke: Stroke) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val node = createStrokeRenderNode(stroke)
            strokeNodes.add(node)
            updateRootNode()
        }
        invalidate()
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
                        strokeNodes.add(createStrokeRenderNode(stroke))
                    }
                }
            }
            updateRootNode()
        }
        invalidate()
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
        val canvas = root.beginRecording()
        strokeNodes.forEach { node ->
            canvas.drawRenderNode(node)
        }
        root.endRecording()
    }

    private fun drawStrokeToCanvas(canvas: Canvas, stroke: Stroke) {
        val meshList = stroke.geomData ?: return
        
        val paint = Paint().apply {
            color = stroke.brush.color
            isAntiAlias = true
            style = Paint.Style.FILL
        }

        meshList.forEach { mesh ->
            val vertexCount = mesh.vertexBuffer.capacity()
            val vertices = FloatArray(vertexCount)
            val currentPos = mesh.vertexBuffer.position()
            mesh.vertexBuffer.rewind()
            mesh.vertexBuffer.get(vertices)
            mesh.vertexBuffer.position(currentPos)

            val indexCount = mesh.indexBuffer.capacity()
            val indices = ShortArray(indexCount)
            val currentIndexPos = mesh.indexBuffer.position()
            mesh.indexBuffer.rewind()
            mesh.indexBuffer.get(indices)
            mesh.indexBuffer.position(currentIndexPos)

            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                vertexCount,
                vertices,
                0,
                null,
                0,
                null,
                0,
                indices,
                0,
                indexCount,
                paint
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated) {
            canvas.save()
            canvas.concat(transformMatrix)
            rootRenderNode?.let {
                canvas.drawRenderNode(it)
            }
            canvas.restore()
        } else {
            // Fallback for older versions or non-HW accelerated
            canvas.save()
            canvas.concat(transformMatrix)
            drawingData?.let { data ->
                synchronized(data.lock) {
                    val currentStrokes = ArrayList(data.strokes)
                    currentStrokes.forEach { drawStrokeToCanvas(canvas, it) }
                }
            }
            canvas.restore()
        }
    }
}
