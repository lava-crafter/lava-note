package com.lavacrafter.notes.manager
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


import android.graphics.RectF
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.ink.brush.BrushBehavior
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.BrushPaint
import androidx.ink.brush.BrushTip
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.brush.behavior.SourceNode
import androidx.ink.brush.behavior.OutOfRange
import androidx.ink.brush.behavior.TargetNode
import androidx.ink.brush.behavior.ToolTypeFilterNode
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.PressureResponse
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

class StrokeManager {
    private companion object {
        const val TAG = "StrokeManager"
        const val ENABLE_VERBOSE_STROKE_LOGS = false
        const val POSITION_SMOOTHING = 0.18f
        const val PRESSURE_SMOOTHING = 0.28f
        const val MIN_SIZE_RATIO = 0.68f
        const val VELOCITY_INFLUENCE = 0.035f
        const val MAX_VELOCITY = 2_800f
    }

    private val nextId = AtomicInteger(1)
    
    // 修改 1: 公开 activeStrokes 给 Renderer 使用
    val activeStrokes = ConcurrentHashMap<Int, InProgressStrokeData>()
    
    // Track start time for each stroke to calculate relative elapsedTimeMillis
    private val strokeStartTime = ConcurrentHashMap<Int, Long>()
    private val lastInputByStroke = ConcurrentHashMap<Int, InputSample>()
    private val filterStateByStroke = ConcurrentHashMap<Int, StrokeFilterState>()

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
            ToolType.SHAPES -> 0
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

        val points = normalizedPoints.map(::pointDataFromStrokePoint)

        return StrokeData(
            id = stroke.id,
            points = points,
            color = stroke.brush.color,
            width = stroke.brush.size,
            toolType = typeCode,
            penMode = penModeCode,
            epsilon = stroke.brush.epsilon,
            strokeUnitLengthCm = stroke.strokeUnitLengthCm,
            pageIndex = stroke.pageIndex,
            pageId = stroke.pageId,
            coordinateSpace = stroke.coordinateSpace,
            pressureResponse = stroke.brush.pressureResponse,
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
    ): Stroke? = buildStrokeFromData(strokeData, strokeId, translationX, translationY, null)

    /**
     * Reuse native construction scratch only for one synchronous persisted-page load. [reusable]
     * holds strokes an earlier load of the same page built from storage; a row whose stored data
     * would rebuild identically returns that stroke instead of new native geometry.
     */
    internal fun <T> rebuildStrokeBatch(
        reusable: Map<Int, Stroke> = emptyMap(),
        block: ((StrokeData) -> Stroke?) -> T,
    ): T {
        val ownerThread = Thread.currentThread()
        var scratch: RebuildScratch? = null
        var active = true
        try {
            return block { data ->
                check(active) { "Stroke rebuild batch has ended" }
                check(Thread.currentThread() === ownerThread) { "Stroke rebuild scratch is thread-confined" }
                reusable[data.id]?.takeIf { rebuildsIdentically(data, it) } ?: run {
                    if (data.points.isNotEmpty() && scratch == null) scratch = RebuildScratch()
                    buildStrokeFromData(data, data.id, 0f, 0f, scratch)
                }
            }
        } finally {
            active = false
            scratch?.clear()
            scratch = null
        }
    }

    private fun brushFromData(strokeData: StrokeData): Brush {
        val toolType = when (strokeData.toolType) {
            0 -> ToolType.PEN
            1 -> ToolType.HIGHLIGHTER
            2 -> ToolType.ERASER
            3 -> ToolType.LASSO
            else -> ToolType.PEN
        }
        val penMode = when (toolType) {
            ToolType.PEN -> PenMode.fromStorageValue(strokeData.penMode)
            ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> PenMode.FIXED
        }
        return Brush(
            type = toolType,
            color = strokeData.color,
            size = strokeData.width,
            penMode = penMode,
            epsilon = strokeData.epsilon,
            pressureResponse = strokeData.pressureResponse,
        )
    }

    private fun pointsFromData(strokeData: StrokeData, translationX: Float, translationY: Float): List<StrokePoint> =
        strokeData.points.map { point ->
            StrokePoint(
                x = point.x + translationX,
                y = point.y + translationY,
                pressure = point.p,
                elapsedTimeMillis = point.t,
                tiltRadians = point.tiltRadians,
                orientationRadians = point.orientationRadians
            )
        }

    /** True when [candidate] is exactly what rebuilding [strokeData] (untranslated) would return. */
    internal fun rebuildsIdentically(strokeData: StrokeData, candidate: Stroke): Boolean =
        candidate.id == strokeData.id &&
            candidate.pageId == strokeData.pageId &&
            candidate.pageIndex == strokeData.pageIndex &&
            candidate.coordinateSpace == strokeData.coordinateSpace &&
            candidate.strokeUnitLengthCm.equals(strokeData.strokeUnitLengthCm) &&
            candidate.brush == brushFromData(strokeData) &&
            candidate.points == sanitizedStrokePoints(pointsFromData(strokeData, 0f, 0f)).points

    private class RebuildScratch {
        val progress = InProgressStroke()
        val inputs = MutableStrokeInputBatch()
        val predictions = MutableStrokeInputBatch()
        val brushes = RebuildBrushMemo<InkBrush>()
        fun clear() {
            try { progress.clear(); inputs.clear(); predictions.clear() }
            finally { brushes.clear() }
        }
    }

    private fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float,
        translationY: Float,
        scratch: RebuildScratch?,
    ): Stroke? {
        if (ENABLE_VERBOSE_STROKE_LOGS) {
            Log.d(
                TAG,
                "buildStrokeFromData input strokeId=$strokeId points=${strokeData.points.size} pageIndex=${strokeData.pageIndex} width=${strokeData.width} toolType=${strokeData.toolType} translationX=$translationX translationY=$translationY"
            )
        }
        val brush = brushFromData(strokeData)
        val points = pointsFromData(strokeData, translationX, translationY)
        val rebuiltStroke = buildStrokeFromPoints(
            strokeId = strokeId,
            brush = brush,
            points = points,
            pageIndex = strokeData.pageIndex,
            strokeUnitLengthCm = strokeData.strokeUnitLengthCm,
            coordinateSpace = strokeData.coordinateSpace,
            scratch = scratch,
        )
        if (rebuiltStroke == null) {
            Log.w(TAG, "buildStrokeFromData dropped strokeId=$strokeId points=${strokeData.points.size} pageIndex=${strokeData.pageIndex}")
        } else if (ENABLE_VERBOSE_STROKE_LOGS) {
            Log.d(
                TAG,
                "buildStrokeFromData output strokeId=$strokeId points=${rebuiltStroke.points.size} bounds=${rebuiltStroke.bounds}"
            )
        }
        return rebuiltStroke?.copy(pageId = strokeData.pageId)
    }

    fun allocateStrokeId(): Int {
        return nextId.getAndIncrement()
    }

    fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
        postStrokeCorrectionEnabled: Boolean = false,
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
        val processedInitialSample = processInputSample(
            raw = captureInputSample(event, pointerIndex, 0L, isStylusLike),
            brush = brush,
            isStylusLike = isStylusLike,
            previousState = null,
            postStrokeCorrectionEnabled = postStrokeCorrectionEnabled,
        )
        val initialSample = processedInitialSample.sample
        
        // 添加第一个点
        inputBatch.add(createStrokeInput(initialSample, toolType, strokeUnitLengthCm))
        lastInputByStroke[id] = initialSample
        filterStateByStroke[id] = processedInitialSample.filterState
        
        inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())

        // 存入 Map
        val data = InProgressStrokeData(
            id = id,
            brush = brush,
            pageIndex = pageIndex,
            pageBounds = pageBounds,
            strokeUnitLengthCm = strokeUnitLengthCm,
            coordinateSpace = coordinateSpace,
            postStrokeCorrectionEnabled = postStrokeCorrectionEnabled,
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
        var filterState = filterStateByStroke[id]
        
        val toolType = getInkToolType(
            androidType = event.getToolType(pointerIndex),
            isStylusLike = isSamsungSpenLike(event) || event.isFromSource(InputDevice.SOURCE_STYLUS)
        )
        val isStylusLike = toolType == InputToolType.STYLUS
        
        for (i in 0 until event.historySize) {
            val elapsedTimeMillis = event.getHistoricalEventTime(i) - startTime
            val processedSample = processInputSample(
                raw = captureInputSample(event, pointerIndex, elapsedTimeMillis, isStylusLike, historyIndex = i),
                brush = data.brush,
                isStylusLike = isStylusLike,
                previousState = filterState,
                postStrokeCorrectionEnabled = data.postStrokeCorrectionEnabled,
            )
            val sample = processedSample.sample
            if (sample.x < data.pageBounds.left || sample.x > data.pageBounds.right || sample.y < data.pageBounds.top || sample.y >= data.pageBounds.bottom) {
                continue
            }
            if (lastSample.hasSamePositionAndElapsedTime(sample)) {
                continue
            }
            inputBatch.add(createStrokeInput(sample, toolType, data.strokeUnitLengthCm))
            addedCount++
            data.points.add(createStrokePoint(sample))
            lastSample = sample
            filterState = processedSample.filterState
        }

        val currentElapsedTimeMillis = event.eventTime - startTime
        val processedCurrentSample = processInputSample(
            raw = captureInputSample(event, pointerIndex, currentElapsedTimeMillis, isStylusLike),
            brush = data.brush,
            isStylusLike = isStylusLike,
            previousState = filterState,
            postStrokeCorrectionEnabled = data.postStrokeCorrectionEnabled,
        )
        val currentSample = processedCurrentSample.sample
        if (currentSample.x < data.pageBounds.left || currentSample.x > data.pageBounds.right || currentSample.y < data.pageBounds.top || currentSample.y >= data.pageBounds.bottom) {
            if (addedCount > 0) {
                inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
                if (lastSample != null) {
                    lastInputByStroke[id] = lastSample
                }
                if (filterState != null) {
                    filterStateByStroke[id] = filterState
                }
            }
            return
        }
        if (!lastSample.hasSamePositionAndElapsedTime(currentSample)) {
            inputBatch.add(createStrokeInput(currentSample, toolType, data.strokeUnitLengthCm))
            addedCount++
            data.points.add(createStrokePoint(currentSample))
            lastSample = currentSample
            filterState = processedCurrentSample.filterState
        }

        if (addedCount > 0) {
            inProgressStroke.enqueueInputs(inputBatch, MutableStrokeInputBatch())
            if (lastSample != null) {
                lastInputByStroke[id] = lastSample
            }
            if (filterState != null) {
                filterStateByStroke[id] = filterState
            }
        }
    }

    fun cancelStroke(id: Int) {
        activeStrokes.remove(id)
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
        filterStateByStroke.remove(id)
    }

    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList(),
        strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke {
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = box?.let { RectF(it.xMin, it.yMin, it.xMax, it.yMax) }
        ensureNextIdAtLeast(strokeId + 1)
        val resolvedPoints = if (points.isNotEmpty()) {
            points
        } else {
            val inputs = inkStroke.inputs
            buildCompatibilityStrokePoints(inputs.size) { index ->
                val input = inputs[index]
                InputSample(
                    x = input.x,
                    y = input.y,
                    pressure = input.pressure,
                    elapsedTimeMillis = input.elapsedTimeMillis,
                    tiltRadians = input.tiltRadians,
                    orientationRadians = input.orientationRadians,
                )
            }
        }
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            bounds = bounds,
            points = resolvedPoints,
            pageIndex = pageIndex,
            strokeUnitLengthCm = strokeUnitLengthCm,
            coordinateSpace = coordinateSpace,
        )
    }

    fun buildStrokeFromInkStroke(
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke {
        return buildStrokeFromInkStroke(allocateStrokeId(), brush, inkStroke, pageIndex, coordinateSpace = coordinateSpace)
    }

    fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke? = buildStrokeFromPoints(strokeId, brush, points, pageIndex, strokeUnitLengthCm, coordinateSpace, null)

    private fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
        scratch: RebuildScratch?,
    ): Stroke? {
        if (points.isEmpty()) {
            Log.w(TAG, "buildStrokeFromPoints empty strokeId=$strokeId pageIndex=$pageIndex")
            return null
        }
        val inProgressStroke = scratch?.progress ?: InProgressStroke()
        // Ink Brush is immutable; the resulting SDK Stroke retains the same
        // brush reference. Reuse identical parameters within this one load,
        // not thousands of duplicate native owners awaiting finalization.
        val inkBrush = scratch?.brushes?.getOrCreate(brush, ::createInkBrush) ?: createInkBrush(brush)
        inProgressStroke.start(inkBrush)

        val inputBatch = scratch?.inputs ?: MutableStrokeInputBatch()
        inputBatch.clear()
        val toolType = when (brush.type) {
            ToolType.PEN -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.HIGHLIGHTER -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.ERASER -> androidx.ink.brush.InputToolType.TOUCH
            ToolType.LASSO -> androidx.ink.brush.InputToolType.STYLUS
            ToolType.SHAPES -> androidx.ink.brush.InputToolType.STYLUS
        }

        val (sanitizedPoints, adjustedElapsedTimeCount) = sanitizedStrokePoints(points)
        sanitizedPoints.forEach { inputBatch.add(createStrokeInput(it, toolType, strokeUnitLengthCm)) }

        if (sanitizedPoints.isEmpty()) {
            Log.w(TAG, "buildStrokeFromPoints dropped all points strokeId=$strokeId pageIndex=$pageIndex")
            return null
        }
        if (adjustedElapsedTimeCount > 0) {
            Log.w(
                TAG,
                "buildStrokeFromPoints adjusted non-monotonic elapsed times strokeId=$strokeId adjustedPoints=$adjustedElapsedTimeCount inputPoints=${points.size}"
            )
        }

        val predictions = scratch?.predictions ?: MutableStrokeInputBatch()
        predictions.clear()
        inProgressStroke.enqueueInputs(inputBatch, predictions)
        inProgressStroke.finishInput()
        inProgressStroke.updateShape()
        val inkStroke = inProgressStroke.toImmutable()
        if (com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge.enabled) {
            com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge.observeInkReference(inkStroke)
        }
        val box = inkStroke.shape.computeBoundingBox()
        val bounds = if (box != null) RectF(box.xMin, box.yMin, box.xMax, box.yMax) else null
        if (ENABLE_VERBOSE_STROKE_LOGS) {
            Log.d(
                TAG,
                "buildStrokeFromPoints output strokeId=$strokeId inputPoints=${points.size} bounds=$bounds box=$box"
            )
        }

        ensureNextIdAtLeast(strokeId + 1)
        return Stroke(
            id = strokeId,
            brush = brush,
            inkStroke = inkStroke,
            bounds = bounds,
            points = sanitizedPoints,
            pageIndex = pageIndex,
            strokeUnitLengthCm = strokeUnitLengthCm,
            coordinateSpace = coordinateSpace,
        )
    }

    private data class SanitizedStrokePoints(val points: List<StrokePoint>, val adjustedElapsedTimeCount: Int)

    /** Elapsed times made non-decreasing and repeated (x, y, time) samples dropped, in order. */
    private fun sanitizedStrokePoints(points: List<StrokePoint>): SanitizedStrokePoints {
        var lastX = Float.NaN
        var lastY = Float.NaN
        var lastTime = -1L
        var adjustedElapsedTimeCount = 0
        val sanitizedPoints = ArrayList<StrokePoint>(points.size)

        points.forEach { point ->
            val sanitizedElapsedTime = when {
                lastTime < 0L -> point.elapsedTimeMillis.coerceAtLeast(0L)
                else -> point.elapsedTimeMillis.coerceAtLeast(lastTime)
            }
            if (sanitizedElapsedTime != point.elapsedTimeMillis) {
                adjustedElapsedTimeCount += 1
            }
            val sanitizedPoint = if (sanitizedElapsedTime == point.elapsedTimeMillis) {
                point
            } else {
                point.copy(elapsedTimeMillis = sanitizedElapsedTime)
            }

            if (sanitizedPoint.x == lastX && sanitizedPoint.y == lastY && sanitizedPoint.elapsedTimeMillis == lastTime) {
                return@forEach
            }

            sanitizedPoints.add(sanitizedPoint)
            lastX = sanitizedPoint.x
            lastY = sanitizedPoint.y
            lastTime = sanitizedPoint.elapsedTimeMillis
        }
        return SanitizedStrokePoints(sanitizedPoints, adjustedElapsedTimeCount)
    }

    /** 结束笔画。 */
    fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        val data = activeStrokes.remove(id) ?: return null
        strokeStartTime.remove(id)
        lastInputByStroke.remove(id)
        filterStateByStroke.remove(id)
        
        // 标记完成
        data.inProgressStroke.finishInput()
        data.inProgressStroke.updateShape()
        
        // 转换为不可变的 InkStroke
        val inkStroke = data.inProgressStroke.toImmutable()
        val strokePoints = data.points
        
        // 计算边界
        val box = inkStroke.shape.computeBoundingBox() ?: return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            bounds = null,
            points = strokePoints,
            pageIndex = data.pageIndex,
            strokeUnitLengthCm = data.strokeUnitLengthCm,
            coordinateSpace = data.coordinateSpace,
        )
        val bounds = RectF(box.xMin, box.yMin, box.xMax, box.yMax)

        return Stroke(
            id = id,
            brush = data.brush,
            inkStroke = inkStroke,
            bounds = bounds,
            points = strokePoints,
            pageIndex = data.pageIndex,
            strokeUnitLengthCm = data.strokeUnitLengthCm,
            coordinateSpace = data.coordinateSpace,
        )
    }

    private fun pressurePenFamily(response: PressureResponse): BrushFamily {
        if (response.minWidthRatio == 1f) return BrushFamily(tip = BrushTip(), paint = BrushPaint())
        val pressureSource = SourceNode(
            source = SourceNode.Source.NORMALIZED_PRESSURE,
            sourceValueRangeStart = response.minPressure,
            sourceValueRangeEnd = response.maxPressure,
            sourceOutOfRangeBehavior = OutOfRange.CLAMP,
        )
        val stylusPressure = ToolTypeFilterNode(
            enabledToolTypes = setOf(InputToolType.STYLUS),
            input = pressureSource,
        )
        val pressureBehavior = BrushBehavior(
            TargetNode(
                target = TargetNode.Target.SIZE_MULTIPLIER,
                targetModifierRangeStart = response.minWidthRatio,
                targetModifierRangeEnd = 1f,
                input = stylusPressure,
            )
        )
        return BrushFamily(
            tip = BrushTip(behaviors = listOf(pressureBehavior)),
            paint = BrushPaint(),
        )
    }

    /**
     * Recognized geometry uses the same tip and pressure/width behavior as handwriting,
     * but bypasses the input spring model. The spring model is useful for handwriting but
     * rounds a generated polyline several pixels before and after every vertex. Passing the
     * generated samples through unchanged preserves the exact fitted corner without making
     * the stroke wider.
     */
    private val sharpShapeFamily: BrushFamily by lazy {
        val pressureSource = SourceNode(
            source = SourceNode.Source.NORMALIZED_PRESSURE,
            sourceValueRangeStart = 0f,
            sourceValueRangeEnd = 1f,
        )
        val stylusPressure = ToolTypeFilterNode(
            enabledToolTypes = setOf(InputToolType.STYLUS),
            input = pressureSource,
        )
        val pressureBehavior = BrushBehavior(
            TargetNode(
                target = TargetNode.Target.SIZE_MULTIPLIER,
                targetModifierRangeStart = MIN_SIZE_RATIO,
                targetModifierRangeEnd = 1f,
                input = stylusPressure,
            )
        )
        BrushFamily(
            tip = BrushTip(behaviors = listOf(pressureBehavior)),
            paint = BrushPaint(),
            inputModel = BrushFamily.InputModel.PASSTHROUGH_MODEL,
        )
    }

    fun createInkBrush(brush: Brush): InkBrush {
        val family = when (inkBrushFamilyKind(brush)) {
            InkBrushFamilyKind.PRESSURE_PEN -> pressurePenFamily(brush.pressureResponse)
            InkBrushFamilyKind.SHARP_SHAPE -> sharpShapeFamily
            InkBrushFamilyKind.HIGHLIGHTER -> StockBrushes.highlighter()
            InkBrushFamilyKind.MARKER -> StockBrushes.marker()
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

    internal fun processInputSample(
        raw: InputSample,
        brush: Brush,
        isStylusLike: Boolean,
        previousState: StrokeFilterState?,
        postStrokeCorrectionEnabled: Boolean,
    ): ProcessedInputSample {
        if (!postStrokeCorrectionEnabled || !isStylusLike || brush.type != ToolType.PEN) {
            val pressure = raw.pressure.coerceIn(0f, 1f)
            return ProcessedInputSample(
                sample = raw.copy(pressure = pressure),
                filterState = StrokeFilterState(raw.x, raw.y, pressure, raw.elapsedTimeMillis)
            )
        }

        val filteredX: Float
        val filteredY: Float
        val filteredPressure: Float
        val velocity: Float
        if (previousState == null) {
            filteredX = raw.x
            filteredY = raw.y
            filteredPressure = raw.pressure.coerceIn(0f, 1f)
            velocity = 0f
        } else {
            filteredX = raw.x
            filteredY = raw.y
            filteredPressure = previousState.pressure * (1f - PRESSURE_SMOOTHING) + raw.pressure.coerceIn(0f, 1f) * PRESSURE_SMOOTHING
            val dtMs = (raw.elapsedTimeMillis - previousState.elapsedTimeMillis).coerceAtLeast(1L)
            velocity = (hypot(filteredX - previousState.x, filteredY - previousState.y) / dtMs).coerceAtMost(MAX_VELOCITY)
        }

        val velocityFactor = 1f - min(velocity * VELOCITY_INFLUENCE, 0.10f)
        val widthFactor = pressureFactor(filteredPressure) * velocityFactor
        val inkPressure = ((widthFactor - MIN_SIZE_RATIO) / (1f - MIN_SIZE_RATIO)).coerceIn(0f, 1f)

        return ProcessedInputSample(
            sample = raw.copy(
                x = filteredX,
                y = filteredY,
                pressure = inkPressure
            ),
            filterState = StrokeFilterState(filteredX, filteredY, filteredPressure, raw.elapsedTimeMillis)
        )
    }

    private fun pressureFactor(pressure: Float): Float {
        val normalized = sqrt(pressure.coerceIn(0f, 1f))
        return MIN_SIZE_RATIO + normalized * (1f - MIN_SIZE_RATIO)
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
        // MotionEvent orientation is reported relative to the vertical axis.
        // Ink expects an angle relative to the positive X axis, increasing toward positive Y.
        var normalized = ((PI.toFloat() / 2f) - orientationRadians) % twoPi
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

internal fun buildCompatibilityStrokePoints(
    inputCount: Int,
    inputAt: (Int) -> InputSample,
): List<StrokePoint> {
    return List(inputCount) { index ->
        val input = inputAt(index)
        StrokePoint(
            x = input.x,
            y = input.y,
            pressure = input.pressure,
            elapsedTimeMillis = input.elapsedTimeMillis,
            tiltRadians = input.tiltRadians,
            orientationRadians = input.orientationRadians,
        )
    }
}

internal enum class InkBrushFamilyKind {
    PRESSURE_PEN,
    SHARP_SHAPE,
    HIGHLIGHTER,
    MARKER,
}

internal fun inkBrushFamilyKind(brush: Brush): InkBrushFamilyKind {
    return when (brush.type) {
        ToolType.PEN, ToolType.SHAPES -> when (brush.penMode) {
            PenMode.FOUNTAIN_PEN,
            PenMode.BALLPOINT_PEN,
            PenMode.PENCIL,
            PenMode.FIXED -> InkBrushFamilyKind.PRESSURE_PEN
            PenMode.SHARP_SHAPE -> InkBrushFamilyKind.SHARP_SHAPE
        }
        ToolType.HIGHLIGHTER -> InkBrushFamilyKind.HIGHLIGHTER
        ToolType.ERASER, ToolType.LASSO -> InkBrushFamilyKind.MARKER
    }
}

internal fun pointDataFromStrokePoint(point: StrokePoint): PointData {
    return PointData(
        x = round(point.x * 100f) / 100f,
        y = round(point.y * 100f) / 100f,
        p = point.pressure,
        t = point.elapsedTimeMillis,
        tiltRadians = point.tiltRadians,
        orientationRadians = point.orientationRadians,
    )
}

// --- Data Classes ---

data class InProgressStrokeData(
    val id: Int,
    val brush: Brush,
    val pageIndex: Int,
    val pageBounds: RectF,
    val strokeUnitLengthCm: Float,
    val coordinateSpace: StrokeCoordinateSpace,
    val postStrokeCorrectionEnabled: Boolean,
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

internal data class ProcessedInputSample(
    val sample: InputSample,
    val filterState: StrokeFilterState
)

private fun InputSample?.hasSamePositionAndElapsedTime(other: InputSample): Boolean {
    if (this == null) {
        return false
    }
    return x == other.x && y == other.y && elapsedTimeMillis == other.elapsedTimeMillis
}

internal data class StrokeFilterState(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val elapsedTimeMillis: Long
)

data class Stroke(
    val id: Int,
    val brush: Brush,
    val inkStroke: InkStroke,
    val bounds: RectF? = null,
    val points: List<StrokePoint> = emptyList(),
    val pageIndex: Int,
    val strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
    val coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    val pageId: Long = 0L,
)

/**
 * True when both strokes persist to the same stored row (compare [StrokeManager.rebuildsIdentically]).
 * The native [Stroke.inkStroke] is compared by identity in [equals], so two instances of one unchanged
 * stroke are not equal there. Points are compared as stored ([pointDataFromStrokePoint] rounds
 * coordinates to 0.01): a live edited stroke keeps full precision, its copy read back from storage
 * does not, and both are the same saved stroke (device 2026-12-01).
 */
internal fun Stroke.hasSameStoredContentAs(other: Stroke): Boolean =
    id == other.id &&
        pageId == other.pageId &&
        pageIndex == other.pageIndex &&
        coordinateSpace == other.coordinateSpace &&
        strokeUnitLengthCm.equals(other.strokeUnitLengthCm) &&
        brush == other.brush &&
        storedPointForm(points) == storedPointForm(other.points)

/**
 * [points] as a re-read gives them back: rounded by [pointDataFromStrokePoint], then sanitized like
 * [StrokeManager.sanitizedStrokePoints] (times made non-decreasing, repeated (x, y, t) samples dropped).
 * Two live points that round to one stored sample come back as a single point, so the sizes alone differ.
 */
private fun storedPointForm(points: List<StrokePoint>): List<PointData> {
    val result = ArrayList<PointData>(points.size)
    var lastTime = -1L
    points.forEach { point ->
        val rounded = pointDataFromStrokePoint(point)
        val time = if (lastTime < 0L) rounded.t.coerceAtLeast(0L) else rounded.t.coerceAtLeast(lastTime)
        val sample = if (time == rounded.t) rounded else rounded.copy(t = time)
        val last = result.lastOrNull()
        if (last != null && last.x == sample.x && last.y == sample.y && last.t == sample.t) return@forEach
        result.add(sample)
        lastTime = sample.t
    }
    return result
}

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val elapsedTimeMillis: Long,
    val tiltRadians: Float = StrokeInput.NO_TILT,
    val orientationRadians: Float = StrokeInput.NO_ORIENTATION
)
