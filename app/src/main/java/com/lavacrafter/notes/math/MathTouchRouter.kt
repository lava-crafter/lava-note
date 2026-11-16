package com.lavacrafter.notes.math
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


import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.interaction.moveMathWidgetAnchor
import com.lavacrafter.notes.interaction.moveMathWidgetBy
import com.lavacrafter.notes.interaction.rotateMathWidgetContent
import com.lavacrafter.notes.interaction.resizeMathWidgetFrame
import kotlin.math.abs

class MathTouchRouter(
    private val widgetsProvider: () -> List<MathWidget>,
    private val updateWidget: (Int, (MathWidget) -> MathWidget) -> Unit,
    private val screenToDocument: (Float, Float) -> Offset,
    private val hitRadiusPx: Float = 40f,
    private val frameHandleRadiusPx: Float = hitRadiusPx,
    private val displayScaleProvider: () -> Float = { 1f },
    private val interactionReadyProvider: () -> Boolean = { true },
    private val onWidgetsChanged: (Set<Long>) -> Unit = {},
    private val onDragFinished: (MathWidget) -> Unit = {},
    private val onFocusedWidgetChanged: (Long?) -> Unit = {},
    private val onWidgetTapped: (Long, Int) -> Unit = { _, _ -> },
    private val functionGeometryProvider: () -> MathPreparedFunctions? = { null },
) {
    var bubblePreviewEnabled: Boolean = false
    var allowStylusDirectInteraction: Boolean = false
    var allowRotationHandleInteraction: Boolean = true
    var allowFrameHandleInteraction: Boolean = true
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeWidgetId: Long = -1L
    private var activeFrameHandle: MathWidgetFrameHandle = MathWidgetFrameHandle.NONE
    private var activeAnchorHit: MathWidgetAnchorHit? = null
    private var activeToolType: Int = MotionEvent.TOOL_TYPE_UNKNOWN
    private var startDocumentPoint: Offset = Offset.Zero
    private var startContentPoint: Offset = Offset.Zero
    private var startBounds: android.graphics.RectF? = null
    private var hasMoved: Boolean = false

    private fun currentHitRadiusPx(): Float {
        return hitRadiusPx / displayScaleProvider().coerceAtLeast(0.001f)
    }

    private fun currentFrameHandleRadiusPx(): Float {
        return frameHandleRadiusPx / displayScaleProvider().coerceAtLeast(0.001f)
    }

    private fun currentRotationHandleOffsetPx(): Float {
        return 32f / displayScaleProvider().coerceAtLeast(0.001f)
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactionReadyProvider()) {
            clearGestureState()
            return false
        }
        val actionIndex = event.actionIndex
        val toolType = if (actionIndex in 0 until event.pointerCount) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val isFingerTool = toolType == MotionEvent.TOOL_TYPE_FINGER
        val isStylusLikeTool = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER || toolType == MotionEvent.TOOL_TYPE_MOUSE
        if (!bubblePreviewEnabled && !isFingerTool && !(allowStylusDirectInteraction && isStylusLikeTool)) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                clearGestureState()
            }
            return false
        }

        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> handleDown(event)
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> handleUp(cancelled = false)
            MotionEvent.ACTION_CANCEL -> handleUp(cancelled = true)
            else -> false
        }
    }

    private fun handleDown(event: MotionEvent): Boolean {
        val widgets = widgetsProvider()
        if (event.pointerCount > 1) {
            clearGestureState()
            return false
        }

        val pointerIndex = event.actionIndex
        val documentPoint = screenToDocument(event.getX(pointerIndex), event.getY(pointerIndex))
        val hit = findHit(documentPoint)
        if (hit == null) {
            clearGestureState()
            return false
        }

        activePointerId = event.getPointerId(pointerIndex)
        activeToolType = event.getToolType(pointerIndex)
        activeWidgetId = widgets.getOrNull(hit.first)?.id ?: -1L
        activeFrameHandle = hit.second.first
        activeAnchorHit = hit.second.second
        startDocumentPoint = documentPoint
        val activeWidget = widgets.getOrNull(hit.first)
        startContentPoint = activeWidget?.documentToContent(documentPoint) ?: Offset.Zero
        startBounds = activeWidget?.bounds?.let { android.graphics.RectF(it) }
        hasMoved = false
        onFocusedWidgetChanged(activeWidgetId.takeIf { it > 0L })
        return true
    }

    fun pickTargetAt(point: Offset): MathWidgetPickTarget? {
        if (!interactionReadyProvider()) return null
        pickPointTargetAt(point)?.let { return it }
        val widgets = widgetsProvider()
        val effectiveHitRadius = currentHitRadiusPx()
        for (widgetIndex in widgets.indices.reversed()) {
            val widget = widgets[widgetIndex]
            val anchorHit = widget.hitTestKeyPoint(point, effectiveHitRadius)
            if (anchorHit != null) {
                return MathWidgetPickTarget.Anchor(anchorHit)
            }

            val geometryTarget = widget.hitTestGeometry(point, effectiveHitRadius, functionGeometryProvider())
            if (geometryTarget != null) {
                val nearest = nearestPlottedIndex(widgets, widgetIndex, point, effectiveHitRadius)
                return if (nearest == widgetIndex) geometryTarget else MathWidgetPickTarget.Widget(widgets[nearest].id)
            }
        }
        return null
    }

    /**
     * P7-B4: curves and function graphs overlap and the touch radius is generous; when the widget hit
     * first holds only plotted objects, the nearest plotted curve under the radius is taken instead of
     * the topmost one (a tap on a circle must not open the rose petal next to it).
     */
    /**
     * P7-C1: the widget whose point is nearest to [point] within [radius] (topmost on a tie). The touch
     * radius is generous (about one unit on the math page): the topmost point under it was often not
     * the one under the pen (a tap on F at (3, 0) edited the crossing at (2, 0)).
     */
    private fun nearestPointIndex(widgets: List<MathWidget>, point: Offset, radius: Float): Int? {
        var best: Int? = null
        var bestDistance = Float.MAX_VALUE
        for (index in widgets.indices.reversed()) {
            val distance = widgets[index].pointObjectDistance(point, radius) ?: continue
            if (distance < bestDistance) { best = index; bestDistance = distance }
        }
        return best
    }

    private fun nearestPlottedIndex(widgets: List<MathWidget>, hitIndex: Int, point: Offset, radius: Float): Int {
        val functions = functionGeometryProvider() ?: return hitIndex
        fun plottedOnly(widget: MathWidget) = !widget.isEmbedWidget() && widget.geoObjects.isNotEmpty() && widget.geoObjects.all { it.isPlotted() }
        if (!plottedOnly(widgets[hitIndex])) return hitIndex
        var best = hitIndex
        var bestDistance = functions.plottedDistance(widgets[hitIndex], point, radius) ?: return hitIndex
        for (index in hitIndex - 1 downTo 0) {
            val widget = widgets[index]
            if (!plottedOnly(widget)) continue
            val distance = functions.plottedDistance(widget, point, radius) ?: continue
            if (distance < bestDistance) { best = index; bestDistance = distance }
        }
        return best
    }

    fun pickSearchTargetAt(point: Offset): MathWidgetPickTarget? {
        if (!interactionReadyProvider()) return null
        val widgets = widgetsProvider()
        val effectiveHitRadius = currentHitRadiusPx()
        for (widgetIndex in widgets.indices.reversed()) {
            val widget = widgets[widgetIndex]
            if (!widget.hasSearchTargetObject()) {
                continue
            }
            val geometryTarget = widget.hitTestGeometry(point, effectiveHitRadius, functionGeometryProvider())
            if (geometryTarget != null) {
                return geometryTarget
            }
        }
        return null
    }

    fun pickPointTargetAt(point: Offset): MathWidgetPickTarget? {
        if (!interactionReadyProvider()) return null
        val widgets = widgetsProvider()
        val effectiveHitRadius = currentHitRadiusPx()
        return nearestPointIndex(widgets, point, effectiveHitRadius)?.let { MathWidgetPickTarget.Widget(widgets[it].id) }
    }

    private fun handleMove(event: MotionEvent): Boolean {
        val widgets = widgetsProvider()
        val activeWidgetIndex = widgets.indexOfFirst { it.id == activeWidgetId }
        if (activeWidgetIndex !in widgets.indices) {
            return false
        }
        val pointerIndex = event.findPointerIndex(activePointerId).takeIf { it != -1 } ?: event.actionIndex
        if (pointerIndex == -1) {
            return false
        }

        val currentDocumentPoint = screenToDocument(event.getX(pointerIndex), event.getY(pointerIndex))
        val widget = widgets[activeWidgetIndex]

        val updatedWidget = when {
            activeAnchorHit != null -> {
                if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
                    return true
                }
                val currentContentPoint = widget.documentToContent(currentDocumentPoint) ?: return false
                val delta = currentContentPoint - startContentPoint
                if (!hasMoved && (abs(delta.x) > 1e-4f || abs(delta.y) > 1e-4f)) {
                    hasMoved = true
                }
                startContentPoint = currentContentPoint
                moveMathWidgetAnchor(widget, activeAnchorHit!!, delta)
            }
            activeFrameHandle == MathWidgetFrameHandle.MOVE -> {
                if (!widget.supportsFrameEditing()) {
                    return true
                }
                hasMoved = true
                val delta = currentDocumentPoint - startDocumentPoint
                startDocumentPoint = currentDocumentPoint
                moveMathWidgetBy(widget, delta)
            }
            activeFrameHandle == MathWidgetFrameHandle.ROTATE -> {
                if (!widget.supportsFrameRotation()) {
                    return true
                }
                hasMoved = true
                val rotated = rotateMathWidgetContent(widget, startDocumentPoint, currentDocumentPoint)
                startDocumentPoint = currentDocumentPoint
                rotated
            }
            activeFrameHandle != MathWidgetFrameHandle.NONE -> {
                if (!widget.supportsFrameEditing()) {
                    return true
                }
                hasMoved = true
                val startB = startBounds ?: return true
                resizeMathWidgetFrame(widget, activeFrameHandle, startB, currentDocumentPoint)
            }
            else -> widget
        }

        if (updatedWidget != widget) {
            updateWidget(activeWidgetIndex) { updatedWidget }
            onWidgetsChanged(setOf(updatedWidget.id))
            onFocusedWidgetChanged(activeWidgetId.takeIf { it > 0L })
        }
        return true
    }

    private fun handleUp(cancelled: Boolean): Boolean {
        val widgets = widgetsProvider()
        val currentIndex = widgets.indexOfFirst { it.id == activeWidgetId }
        val consumed = currentIndex in widgets.indices
        val tappedWidgetIndex = if (!cancelled && consumed && !hasMoved) currentIndex else null
        val tappedWidgetId = activeWidgetId
        val tappedToolType = activeToolType
        val keepFocus = consumed && !cancelled
        if (consumed) {
            val widget = widgets[currentIndex]
            onDragFinished(widget)
        }
        clearGestureState(clearFocus = !keepFocus)
        if (keepFocus) {
            onFocusedWidgetChanged(tappedWidgetId.takeIf { it > 0L })
        }
        if (tappedWidgetIndex != null) {
            onWidgetTapped(tappedWidgetId, tappedToolType)
        }
        return consumed
    }

    private fun findHit(documentPoint: Offset): Pair<Int, Pair<MathWidgetFrameHandle, MathWidgetAnchorHit?>>? {
        val widgets = widgetsProvider()
        val effectiveHitRadius = currentHitRadiusPx()
        val effectiveFrameHandleRadius = currentFrameHandleRadiusPx()
        val rotationHandleOffset = currentRotationHandleOffsetPx()
        nearestPointIndex(widgets, documentPoint, effectiveHitRadius)?.let { return it to (MathWidgetFrameHandle.NONE to null) }
        for (widgetIndex in widgets.indices.reversed()) {
            val widget = widgets[widgetIndex]
            val frameHandle = if (allowFrameHandleInteraction) {
                widget.hitTestFrameHandle(documentPoint, effectiveFrameHandleRadius, rotationHandleOffset = rotationHandleOffset)
            } else {
                MathWidgetFrameHandle.NONE
            }
            if (frameHandle != MathWidgetFrameHandle.NONE && (allowRotationHandleInteraction || frameHandle != MathWidgetFrameHandle.ROTATE)) {
                return widgetIndex to (frameHandle to null)
            }

            val anchorHit = widget.hitTestKeyPoint(documentPoint, effectiveHitRadius)
            if (anchorHit != null) {
                val obj = widget.geoObjects.getOrNull(anchorHit.objectIndex)
                if (obj is com.lavacrafter.notes.math.GeoObject.Point) {
                    return widgetIndex to (MathWidgetFrameHandle.NONE to null)
                }
            }

            val geometryTarget = widget.hitTestGeometry(documentPoint, effectiveHitRadius, functionGeometryProvider())
            if (geometryTarget is MathWidgetPickTarget.Widget) {
                val nearest = nearestPlottedIndex(widgets, widgetIndex, documentPoint, effectiveHitRadius)
                if (nearest != widgetIndex) return nearest to (MathWidgetFrameHandle.NONE to null)
            }
            if (geometryTarget != null) {
                return widgetIndex to when (geometryTarget) {
                    is MathWidgetPickTarget.PointOnLine -> MathWidgetFrameHandle.NONE to null
                    is MathWidgetPickTarget.Widget -> {
                        if (widget.isEmbedWidget() || widget.geoObjects.isEmpty()) {
                            MathWidgetFrameHandle.MOVE to null
                        } else {
                            MathWidgetFrameHandle.NONE to null
                        }
                    }
                    is MathWidgetPickTarget.Anchor -> {
                        val obj = widget.geoObjects.getOrNull(geometryTarget.anchorHit.objectIndex)
                        if (obj is com.lavacrafter.notes.math.GeoObject.Point) {
                            MathWidgetFrameHandle.NONE to null
                        } else {
                            MathWidgetFrameHandle.NONE to null // Disable anchor drag for non-coordinate points/other geometry
                        }
                    }
                }
            }
        }
        return null
    }

    private fun clearGestureState(clearFocus: Boolean = true) {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN
        activeWidgetId = -1L
        activeFrameHandle = MathWidgetFrameHandle.NONE
        activeAnchorHit = null
        startDocumentPoint = Offset.Zero
        startContentPoint = Offset.Zero
        startBounds = null
        hasMoved = false
        if (clearFocus) {
            onFocusedWidgetChanged(null)
        }
    }

    fun cancelInteraction() {
        clearGestureState(clearFocus = true)
    }
}

private fun MathWidget.hasSearchTargetObject(): Boolean {
    return geoObjects.any {
        it is GeoObject.LineSegment || it is GeoObject.Circle || it is GeoObject.FunctionGraph
    }
}
