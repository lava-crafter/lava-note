package com.lavacrafter.lavanote.manager

import android.graphics.RectF
import android.view.MotionEvent
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.geometry.MutableVec
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class StrokeManager {
    private val nextId = AtomicInteger(1)
    
    // 修改 1: 公开 activeStrokes 给 Renderer 使用
    val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()

    fun startStroke(event: MotionEvent, brush: Brush): Int {
        val id = nextId.getAndIncrement()
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)

        // 创建 Ink 笔刷实例
        val inkBrush = createInkBrush(brush)
        
        // 创建 InProgressStroke
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(inkBrush)

        // 初始输入数据
        val inputBatch = MutableStrokeInputBatch()
        val toolType = getInkToolType(event.getToolType(pointerIndex))
        
        // 添加第一个点
        inputBatch.add(
            StrokeInput.create(
                event.getX(pointerIndex),
                event.getY(pointerIndex),
                event.eventTime,
                toolType,
                event.getPressure(pointerIndex)
            )
        )
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())

        // 存入 Map
        val data = InProgressStrokeData(
            id = id,
            brush = brush,
            inProgressStroke = inProgressStroke
        )
        activeStrokes[id] = data
        
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) {
        val data = activeStrokes[id] ?: return
        val inProgressStroke = data.inProgressStroke

        // 批量添加输入点
        val inputBatch = MutableStrokeInputBatch()
        
        val toolType = getInkToolType(event.getToolType(pointerIndex))
        
        for (i in 0 until event.historySize) {
             inputBatch.add(
                StrokeInput.create(
                    event.getHistoricalX(pointerIndex, i),
                    event.getHistoricalY(pointerIndex, i),
                    event.getHistoricalEventTime(i),
                    toolType,
                    event.getHistoricalPressure(pointerIndex, i)
                )
            )
        }

        inputBatch.add(
            StrokeInput.create(
                event.getX(pointerIndex),
                event.getY(pointerIndex),
                event.eventTime,
                toolType,
                event.getPressure(pointerIndex)
            )
        )

        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
    }

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke): Stroke {
        val geomData = extractMeshFromInkStroke(inkStroke)
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(nextId.getAndIncrement(), brush, inkStroke, geomData)
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)
        return Stroke(
            id = nextId.getAndIncrement(),
            brush = brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds
        )
    }

    /**
     * 结束笔画。
     * 返回一个完整的 Stroke 对象，其中包含用于烘焙到 FBO 的几何数据 (MeshGeom)。
     */
    fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        val data = activeStrokes.remove(id) ?: return null
        
        // 标记完成
        data.inProgressStroke.finishInput()
        
        // 转换为不可变的 InkStroke
        val inkStroke = data.inProgressStroke.toImmutable()
        
        // 修改 2: 提取几何数据 (用于历史层绘制)
        // 这一步解决了“折线”问题，因为我们只在结束时提取一次确定的三角形
        val geomData = extractMeshFromInkStroke(inkStroke)
        
        // 计算边界
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(id, data.brush, inkStroke, geomData)
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)

        return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = geomData,
            bounds = bounds
        )
    }

    // --- 核心修复：正确的 Mesh 提取逻辑 ---
    private fun extractMeshFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
        val shape = inkStroke.shape
        val result = ArrayList<MeshGeom>()
        val tempVec = androidx.ink.geometry.MutableVec()

        for (i in 0 until shape.getRenderGroupCount()) {
            val meshes = shape.renderGroupMeshes(i)
            for (mesh in meshes) {
                val vertexCount = mesh.vertexCount
                val triangleCount = mesh.triangleCount
                val indexCount = triangleCount * 3

                // 1. 提取顶点 (X, Y)
                val vByteBuffer = ByteBuffer.allocateDirect(vertexCount * 2 * 4)
                vByteBuffer.order(ByteOrder.nativeOrder())
                val vFloatBuffer = vByteBuffer.asFloatBuffer()

                for (vIndex in 0 until vertexCount) {
                    mesh.fillPosition(vIndex, tempVec)
                    vFloatBuffer.put(tempVec.x)
                    vFloatBuffer.put(tempVec.y)
                }
                vFloatBuffer.position(0)

                // 2. 提取索引
                val iByteBuffer = ByteBuffer.allocateDirect(indexCount * 2)
                iByteBuffer.order(ByteOrder.nativeOrder())
                val iShortBuffer = iByteBuffer.asShortBuffer()
                
                val rawIndices = mesh.rawTriangleIndexData
                iShortBuffer.put(rawIndices.duplicate())
                iShortBuffer.position(0)

                result.add(MeshGeom(vFloatBuffer, iShortBuffer, indexCount))
            }
        }
        return result
    }

    fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.PEN -> StockBrushes.marker()
            ToolType.HIGHLIGHTER -> StockBrushes.highlighter()
            ToolType.ERASER -> StockBrushes.marker()
            else -> StockBrushes.marker()
        }
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = 0.1f
        )
    }

    private fun getInkToolType(androidType: Int): InputToolType {
        return when (androidType) {
            MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            else -> InputToolType.UNKNOWN
        }
    }
}

// --- Data Classes ---

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val inProgressStroke: InProgressStroke
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    // 允许为空，因为烘焙到 FBO 后我们会设为 null 以释放内存
    var geomData: List<MeshGeom>? = null, 
    val bounds: RectF? = null
)

data class MeshGeom(
    val vertexBuffer: FloatBuffer,
    val indexBuffer: ShortBuffer,
    val indexCount: Int
)