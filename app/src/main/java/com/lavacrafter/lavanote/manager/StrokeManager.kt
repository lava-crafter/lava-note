package com.lavacrafter.notes.manager

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.ink.brush.BrushBehavior
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.BrushPaint
import androidx.ink.brush.BrushTip
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.round

@OptIn(ExperimentalInkCustomBrushApi::class)
class StrokeManager {
    private val nextId = AtomicInteger(1)
    
    // 修改 1: 公开 activeStrokes 给 Renderer 使用
    val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()
    
    // Track start time for each stroke to calculate relative elapsedTimeMillis
    private val strokeStartTime = ConcurrentHashMap<Int, Long>()
    private val lastInputByStroke = ConcurrentHashMap<Int, InputSample>()

    fun ensureNextIdAtLeast(nextValue: Int) {
        while (true) {
            val current = nextId.get()
            if (current >= nextValue) {
                return
            }
            if (nextId.compareAndSet(current, nextValue)) {
                return
            }
        }
    }

    fun toStrokeData(stroke: Stroke): StrokeData {
        val typeCode = when (stroke.brush.type) {
            ToolType.PEN -> 0
            ToolType.HIGHLIGHTER -> 1
            ToolType.ERASER -> 2
            ToolType.LASSO -> 0
        }
        val penModeCode = stroke.brush.penMode.storageValue

        val normalizedPoints = if (stroke.points.isNotEmpty()) {
            stroke.points
        } else {
            val fallbackPoint = stroke.bounds?.let { bounds ->
                StrokePoint(
                    x = (bounds.left + bounds.right) * 0.5f,
                    y = (bounds.top + bounds.bottom) * 0.5f,
                    pressure = 1f,
                    elapsedTimeMillis = 0L
                )
            }
            if (fallbackPoint != null) listOf(fallbackPoint) else emptyList()
        }

        val points = normalizedPoints.map { point ->
            PointData(
                x = round(point.x * 100f) / 100f,
                y = round(point.y * 100f) / 100f,
                p = round(point.pressure * 100f) / 100f,
                t = point.elapsedTimeMillis,
                tiltRadians = point.tiltRadians,
                orientationRadians = point.orientationRadians
            )
        }

        return StrokeData(
            id = stroke.id,
            points = points,
            color = stroke.brush.color,
            width = stroke.brush.size,
            toolType = typeCode,
            penMode = penModeCode,
            epsilon = stroke.brush.epsilon,
            strokeUnitLengthCm = stroke.strokeUnitLengthCm,
            pageIndex = stroke.pageIndex
        )
    }

    fun buildStrokeFromData(strokeData: StrokeData): Stroke? {
        return buildStrokeFromData(strokeData, strokeData.id)
    }

    fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float = 0f,
        translationY: Float = 0f
    ): Stroke? {
        val toolType = when (strokeData.toolType) {
            0 -> ToolType.PEN
            1 -> ToolType.HIGHLIGHTER
            2 -> ToolType.ERASER
            3 -> ToolType.LASSO
            else -> ToolType.PEN
        }
        val penMode = when (toolType) {
            ToolType.PEN -> PenMode.fromStorageValue(strokeData.penMode)
            ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO -> PenMode.FIXED
        }
        val points = strokeData.points.map { point ->
            StrokePoint(
                x = point.x + translationX,
                y = point.y + translationY,
                pressure = point.p,
                elapsedTimeMillis = point.t,
                tiltRadians = point.tiltRadians,
                orientationRadians = point.orientationRadians
            )
        }
        val brush = Brush(
            type = toolType,
            color = strokeData.color,
            size = strokeData.width,
            penMode = penMode,
            epsilon = strokeData.epsilon
        )
        return buildStrokeFromPoints(
            strokeId = strokeId,
            brush = brush,
            points = points,
            pageIndex = strokeData.pageIndex,
            strokeUnitLengthCm = strokeData.strokeUnitLengthCm
        )
    }

    fun allocateStrokeId(): Int {
        return nextId.getAndIncrement()
    }

    fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float
    ): Int {
        val id = nextId.getAndIncrement()
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)
        val startTime = event.eventTime
        strokeStartTime[id] = startTime

        // 创建 Ink 笔刷实例
        val inkBrush = createInkBrush(brush)
        
        // 创建 InProgressStroke
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(inkBrush)

        // 初始输入数据
        val inputBatch = MutableStrokeInputBatch()
        val toolType = getInkToolType(
            androidType = event.getToolType(pointerIndex),
            isStylusLike = isSamsungSpenLike(event) || event.isFromSource(InputDevice.SOURCE_STYLUS)
        )
        val isStylusLike = toolType == InputToolType.STYLUS
        val initialSample = captureInputSample(event, pointerIndex, 0L, isStylusLike)
        
        // 添加第一个点
        inputBatch.add(createStrokeInput(initialSample, toolType, strokeUnitLengthCm))
        lastInputByStroke[id] = initialSample
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())

        // 存入 Map
        val data = InProgressStrokeData(
            id = id,
            brush = brush,
            pageIndex = pageIndex,
            pageBounds = pageBounds,
            strokeUnitLengthCm = strokeUnitLengthCm,
            inProgressStroke = inProgressStroke,
            points = mutableListOf(
                createStrokePoint(initialSample)
            )
        )
        activeStrokes[id] = data
        
        return id
    }

    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) {
        val data = activeStrokes[id] ?: return
        val startTime = strokeStartTime[id] ?: event.eventTime
        val inProgressStroke = data.inProgressStroke

        // 批量添加输入点
        val inputBatch = MutableStrokeInputBatch()
        var addedCount = 0
        var lastSample = lastInputByStroke[id]
        
        val toolType = getInkToolType(
            androidType = event.getToolType(pointerIndex),
            isStylusLike = isSamsungSpenLike(event) || event.isFromSource(InputDevice.SOURCE_STYLUS)
        )
        val isStylusLike = toolType == InputToolType.STYLUS
        
        for (i in 0 until event.historySize) {
            val elapsedTimeMillis = event.getHistoricalEventTime(i) - startTime
            val sample = captureInputSample(event, pointerIndex, elapsedTimeMillis, isStylusLike, historyIndex = i)
            if (sample.y < data.pageBounds.top || sample.y >= data.pageBounds.bottom) {
                continue
            }
            if (lastSample == sample) {
                continue
            }
            inputBatch.add(createStrokeInput(sample, toolType, data.strokeUnitLengthCm))
            addedCount++
            data.points.add(createStrokePoint(sample))
            lastSample = sample
        }

        val currentElapsedTimeMillis = event.eventTime - startTime
        val currentSample = captureInputSample(event, pointerIndex, currentElapsedTimeMillis, isStylusLike)
        if (currentSample.y < data.pageBounds.top || currentSample.y >= data.pageBounds.bottom) {
            if (addedCount > 0) {
                inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
                if (lastSample != null) {
                    lastInputByStroke[id] = lastSample
                }
            }
            return
        }
        if (lastSample != currentSample) {
            inputBatch.add(createStrokeInput(currentSample, toolType, data.strokeUnitLengthCm))
            addedCount++
            data.points.add(createStrokePoint(currentSample))
            lastSample = currentSample
        }

        if (addedCount > 0) {
            inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
            lastInputByStroke[id] = lastSample
        }
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
    }

    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList(),
        strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH
    ): Stroke {
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = box?.let { RectF(it.xMin, it.yMin, it.xMax, it.yMax) }
        ensureNextIdAtLeast(strokeId + 1)
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            geomData = null,
            bounds = bounds,
            points = points,
            pageIndex = pageIndex,
            strokeUnitLengthCm = strokeUnitLengthCm
        )
    }

    fun buildStrokeFromInkStroke(brush: Brush, inkStroke: InkStroke, pageIndex: Int): Stroke {
        return buildStrokeFromInkStroke(allocateStrokeId(), brush, inkStroke, pageIndex)
    }

    fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH
    ): Stroke? {
        if (points.isEmpty()) {
            return null
        }
        val inProgressStroke = InProgressStroke()
        inProgressStroke.start(createInkBrush(brush))

        val inputBatch = MutableStrokeInputBatch()
        val toolType = when (brush.type) {
            ToolType.PEN -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.HIGHLIGHTER -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.ERASER -> androidx.ink.brush.InputToolType.TOUCH
            ToolType.LASSO -> androidx.ink.brush.InputToolType.STYLUS
        }

        var lastX = Float.NaN
        var lastY = Float.NaN
        var lastTime = -1L

        points.forEach { point ->
            if (point.x == lastX && point.y == lastY && point.elapsedTimeMillis == lastTime) {
                return@forEach
            }

            inputBatch.add(createStrokeInput(point, toolType, strokeUnitLengthCm))
            
            lastX = point.x
            lastY = point.y
            lastTime = point.elapsedTimeMillis
        }

        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
        inProgressStroke.finishInput()
        val inkStroke = inProgressStroke.toImmutable()
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = if (box != null) RectF(box.xMin, box.yMin, box.xMax, box.yMax) else null

        ensureNextIdAtLeast(strokeId + 1)
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            geomData = null,
            bounds = bounds,
            points = points,
            pageIndex = pageIndex,
            strokeUnitLengthCm = strokeUnitLengthCm
        )
    }

    /**
     * 结束笔画。
     * 返回一个完整的 Stroke 对象，其中包含用于烘焙到 FBO 的几何数据 (MeshGeom)。
     */
    fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        val data = activeStrokes.remove(id) ?: return null
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
        
        // 标记完成
        data.inProgressStroke.finishInput()
        
        // 转换为不可变的 InkStroke
        val inkStroke = data.inProgressStroke.toImmutable()
        
        // 计算边界
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = null,
            bounds = null,
            points = data.points.toList(),
            pageIndex = data.pageIndex,
            strokeUnitLengthCm = data.strokeUnitLengthCm
        )
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)

        return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            geomData = null,
            bounds = bounds,
            points = data.points.toList(),
            pageIndex = data.pageIndex,
            strokeUnitLengthCm = data.strokeUnitLengthCm
        )
    }

    // --- 核心修复：简化的 mesh 提取逻辑 ---
    private fun extractMeshFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
        val shape = inkStroke.shape
        val result = ArrayList<MeshGeom>()
        val tempVec = androidx.ink.geometry.MutableVec()

        val groupCount = shape.getRenderGroupCount()
        android.util.Log.d("StrokeManager", "extractMesh: groupCount=$groupCount")

        for (i in 0 until groupCount) {
            val meshes = shape.renderGroupMeshes(i)
            android.util.Log.d("StrokeManager", "Group $i: ${meshes.size} meshes")
            
            for (meshIdx in meshes.indices) {
                val mesh = meshes[meshIdx]
                val vertexCount = mesh.vertexCount
                val triangleCount = mesh.triangleCount

                android.util.Log.d("StrokeManager", "Processing mesh $meshIdx: verts=$vertexCount triangles=$triangleCount")

                // 1. 提取顶点 (X, Y)
                val vertices = FloatArray(vertexCount * 2)
                for (vIndex in 0 until vertexCount) {
                    mesh.fillPosition(vIndex, tempVec)
                    vertices[vIndex * 2] = tempVec.x
                    vertices[vIndex * 2 + 1] = tempVec.y
                }

                // 2. 提取索引 - 直接读取生的缓冲区数据
                val indexArray = try {
                    val rawData = mesh.rawTriangleIndexData
                    val expectedIndexCount = triangleCount * 3
                    val indices = ShortArray(expectedIndexCount)
                    
                    val remaining = rawData.remaining()
                    val bytesPerIndex = if (expectedIndexCount > 0 && remaining % expectedIndexCount == 0) {
                        remaining / expectedIndexCount
                    } else {
                        -1
                    }
                    android.util.Log.d(
                        "StrokeManager",
                        "Index buffer: expectedCount=$expectedIndexCount remaining=$remaining bytesPerIndex=$bytesPerIndex"
                    )

                    if (expectedIndexCount <= 0 || remaining < expectedIndexCount) {
                        android.util.Log.w(
                            "StrokeManager",
                            "Insufficient index data: expectedCount=$expectedIndexCount but gotBytes=$remaining"
                        )
                        ShortArray(0)
                    } else {
                        rawData.position(0)
                        var parseFailed = false
                        for (j in 0 until expectedIndexCount) {
                            val indexValue = when (bytesPerIndex) {
                                1 -> {
                                    rawData.get().toInt() and 0xFF
                                }
                                2 -> {
                                    val b1 = rawData.get().toInt() and 0xFF
                                    val b2 = rawData.get().toInt() and 0xFF
                                    (b2 shl 8) or b1
                                }
                                4 -> {
                                    val b1 = rawData.get().toInt() and 0xFF
                                    val b2 = rawData.get().toInt() and 0xFF
                                    val b3 = rawData.get().toInt() and 0xFF
                                    val b4 = rawData.get().toInt() and 0xFF
                                    (b4 shl 24) or (b3 shl 16) or (b2 shl 8) or b1
                                }
                                else -> {
                                    android.util.Log.w(
                                        "StrokeManager",
                                        "Unsupported index width: bytesPerIndex=$bytesPerIndex remaining=$remaining expectedCount=$expectedIndexCount"
                                    )
                                    parseFailed = true
                                    0
                                }
                            }
                            if (parseFailed) break
                            if (indexValue < 0 || indexValue > 0xFFFF) {
                                android.util.Log.w("StrokeManager", "Index value out of range for short: $indexValue")
                                parseFailed = true
                                break
                            }
                            indices[j] = indexValue.toShort()
                        }
                        if (parseFailed) {
                            ShortArray(0)
                        } else {
                            android.util.Log.d("StrokeManager", "Read ${indices.size} indices successfully")
                            indices
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("StrokeManager", "Error reading indices: ${e.message}", e)
                    ShortArray(0)
                }
                
                if (indexArray.isNotEmpty()) {
                    result.add(MeshGeom(vertices, indexArray))
                    android.util.Log.d("StrokeManager", "Mesh added to result: total=${result.size}")
                } else {
                    android.util.Log.w("StrokeManager", "Empty index array for mesh $meshIdx")
                }
            }
        }
        android.util.Log.d("StrokeManager", "extractMesh complete: returned ${result.size} meshes")
        return result
    }

    private fun createRoundPressurePenFamily(
        clientBrushFamilyId: String,
        minPressureMultiplier: Float,
        maxPressureMultiplier: Float,
    ): BrushFamily {
        val pressureBehavior =
            BrushBehavior(
                listOf(
                    BrushBehavior.TargetNode(
                        target = BrushBehavior.Target.SIZE_MULTIPLIER,
                        targetModifierRangeStart = minPressureMultiplier,
                        targetModifierRangeEnd = maxPressureMultiplier,
                        input =
                            BrushBehavior.ToolTypeFilterNode(
                                enabledToolTypes = setOf(InputToolType.STYLUS),
                                input =
                                    BrushBehavior.SourceNode(
                                        source = BrushBehavior.Source.NORMALIZED_PRESSURE,
                                        sourceValueRangeStart = 0f,
                                        sourceValueRangeEnd = 1f,
                                    ),
                            ),
                    )
                )
            )

        return BrushFamily(
            tip = BrushTip(behaviors = listOf(pressureBehavior)),
            paint = BrushPaint(),
            clientBrushFamilyId = clientBrushFamilyId,
        )
    }

    private val fountainPenFamily: BrushFamily by lazy {
        createRoundPressurePenFamily(
            clientBrushFamilyId = "lavanote-round-fountain-pen",
            minPressureMultiplier = 1.0f,
            maxPressureMultiplier = 1.75f,
        )
    }

    private val ballpointPenFamily: BrushFamily by lazy {
        createRoundPressurePenFamily(
            clientBrushFamilyId = "lavanote-round-ballpoint-pen",
            minPressureMultiplier = 1.0f,
            maxPressureMultiplier = 1.75f,
        )
    }

    fun createInkBrush(brush: Brush): InkBrush {
        val family = when (brush.type) {
            ToolType.PEN -> when (brush.penMode) {
                PenMode.FOUNTAIN_PEN -> fountainPenFamily
                PenMode.BALLPOINT_PEN -> ballpointPenFamily
                PenMode.PENCIL -> StockBrushes.pencilUnstable
                PenMode.FIXED -> ballpointPenFamily
            }
            ToolType.HIGHLIGHTER -> StockBrushes.highlighter()
            ToolType.ERASER -> StockBrushes.marker()
            ToolType.LASSO -> StockBrushes.marker()
        }
        
        return InkBrush.createWithColorIntArgb(
            family = family,
            colorIntArgb = brush.color,
            size = brush.size,
            epsilon = brush.epsilon
        )
    }

    private fun createStrokePoint(sample: InputSample): StrokePoint {
        return StrokePoint(
            x = sample.x,
            y = sample.y,
            pressure = sample.pressure,
            elapsedTimeMillis = sample.elapsedTimeMillis,
            tiltRadians = sample.tiltRadians,
            orientationRadians = sample.orientationRadians
        )
    }

    private fun createStrokeInput(
        sample: InputSample,
        toolType: InputToolType,
        strokeUnitLengthCm: Float
    ): StrokeInput {
        return StrokeInput.create(
            x = sample.x,
            y = sample.y,
            elapsedTimeMillis = sample.elapsedTimeMillis,
            toolType = toolType,
            strokeUnitLengthCm = strokeUnitLengthCm,
            pressure = sample.pressure,
            tiltRadians = sample.tiltRadians,
            orientationRadians = sample.orientationRadians
        )
    }

    private fun createStrokeInput(
        point: StrokePoint,
        toolType: InputToolType,
        strokeUnitLengthCm: Float
    ): StrokeInput {
        return StrokeInput.create(
            x = point.x,
            y = point.y,
            elapsedTimeMillis = point.elapsedTimeMillis,
            toolType = toolType,
            strokeUnitLengthCm = strokeUnitLengthCm,
            pressure = point.pressure,
            tiltRadians = point.tiltRadians,
            orientationRadians = point.orientationRadians
        )
    }

    private fun captureInputSample(
        event: MotionEvent,
        pointerIndex: Int,
        elapsedTimeMillis: Long,
        isStylusLike: Boolean,
        historyIndex: Int? = null
    ): InputSample {
        val x = if (historyIndex == null) event.getX(pointerIndex) else event.getHistoricalX(pointerIndex, historyIndex)
        val y = if (historyIndex == null) event.getY(pointerIndex) else event.getHistoricalY(pointerIndex, historyIndex)
        val pressure = if (historyIndex == null) event.getPressure(pointerIndex) else event.getHistoricalPressure(pointerIndex, historyIndex)
        val tiltRadians = if (isStylusLike) {
            readStylusAxisValue(event, MotionEvent.AXIS_TILT, pointerIndex, historyIndex, StrokeInput.NO_TILT)
        } else {
            StrokeInput.NO_TILT
        }
        val orientationRadians = if (isStylusLike) {
            val rawOrientation = readStylusAxisValue(
                event = event,
                axis = MotionEvent.AXIS_ORIENTATION,
                pointerIndex = pointerIndex,
                historyIndex = historyIndex,
                defaultValue = StrokeInput.NO_ORIENTATION
            )
            if (rawOrientation == StrokeInput.NO_ORIENTATION) {
                rawOrientation
            } else {
                normalizeInkOrientationRadians(rawOrientation)
            }
        } else {
            StrokeInput.NO_ORIENTATION
        }
        return InputSample(
            x = x,
            y = y,
            pressure = pressure,
            tiltRadians = tiltRadians,
            orientationRadians = orientationRadians,
            elapsedTimeMillis = elapsedTimeMillis
        )
    }

    private fun readStylusAxisValue(
        event: MotionEvent,
        axis: Int,
        pointerIndex: Int,
        historyIndex: Int?,
        defaultValue: Float
    ): Float {
        if (!hasStylusAxis(event, axis)) {
            return defaultValue
        }
        return if (historyIndex == null) {
            event.getAxisValue(axis, pointerIndex)
        } else {
            event.getHistoricalAxisValue(axis, pointerIndex, historyIndex)
        }
    }

    private fun hasStylusAxis(event: MotionEvent, axis: Int): Boolean {
        return event.device?.getMotionRange(axis, InputDevice.SOURCE_STYLUS) != null
    }

    private fun normalizeInkOrientationRadians(orientationRadians: Float): Float {
        val twoPi = (2f * PI.toFloat())
        var normalized = (orientationRadians + 2.5f * PI.toFloat()) % twoPi
        if (normalized < 0f) {
            normalized += twoPi
        }
        return normalized
    }

    private fun getInkToolType(androidType: Int, isStylusLike: Boolean = false): InputToolType {
        return when {
            isStylusLike -> InputToolType.STYLUS
            androidType == MotionEvent.TOOL_TYPE_STYLUS -> InputToolType.STYLUS
            androidType == MotionEvent.TOOL_TYPE_FINGER -> InputToolType.TOUCH
            androidType == MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
            else -> InputToolType.UNKNOWN
        }
    }
}

// --- Data Classes ---

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val pageIndex: Int,
    val pageBounds: RectF,
    val strokeUnitLengthCm: Float,
    val inProgressStroke: InProgressStroke,
    val points: MutableList<StrokePoint>
)

data class InputSample(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val tiltRadians: Float,
    val orientationRadians: Float,
    val elapsedTimeMillis: Long
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    // Mesh geometry is kept nullable and left empty on the hot path; preview can rebuild from inkStroke/points when needed.
    var geomData: List<MeshGeom>? = null,
    val bounds: RectF? = null,
    val points: List<StrokePoint> = emptyList(),
    val pageIndex: Int,
    val strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH
)

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val elapsedTimeMillis: Long,
    val tiltRadians: Float = StrokeInput.NO_TILT,
    val orientationRadians: Float = StrokeInput.NO_ORIENTATION
)

data class MeshGeom(
    val vertices: FloatArray,
    val indices: ShortArray
)
