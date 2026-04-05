package com.lavacrafter.lavanote.math

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.lavanote.interaction.moveMathWidgetAnchor
import com.lavacrafter.lavanote.interaction.moveMathWidgetBy
import com.lavacrafter.lavanote.interaction.resizeMathWidgetFrame
import com.lavacrafter.lavanote.interaction.rotateMathWidgetContent

class MathTouchRouter(
    private val widgets: MutableList<MathWidget>,
    private val screenToDocument: (Float, Float) -> Offset,
    private val hitRadiusPx: Float = 40f,
    private val onWidgetsChanged: (Set<Long>) -> Unit = {},
    private val onDragFinished: (MathWidget) -> Unit = {},
    private val onFocusedWidgetChanged: (Int?) -> Unit = {}
) {
    var bubblePreviewEnabled: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeWidgetId: Long = -1L
    private var activeFrameHandle: MathWidgetFrameHandle = MathWidgetFrameHandle.NONE
    private var activeAnchorHit: MathWidgetAnchorHit? = null
    private var startDocumentPoint: Offset = Offset.Zero
    private var startContentPoint: Offset = Offset.Zero
    private var startBounds: android.graphics.RectF? = null
    private var hasMoved: Boolean = false

    fun onTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val toolType = if (actionIndex in 0 until event.pointerCount) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        if (!bubblePreviewEnabled && toolType != MotionEvent.TOOL_TYPE_FINGER) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                clearGestureState()
            }
            return false
        }

        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> handleDown(event)
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> handleUp()
            else -> false
        }
    }

    private fun handleDown(event: MotionEvent): Boolean {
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
        activeWidgetId = widgets.getOrNull(hit.first)?.id ?: -1L
        activeFrameHandle = hit.second.first
        activeAnchorHit = hit.second.second
        startDocumentPoint = documentPoint
        val activeWidget = widgets.getOrNull(hit.first)
        startContentPoint = activeWidget?.documentToContent(documentPoint) ?: Offset.Zero
        startBounds = activeWidget?.bounds?.let { android.graphics.RectF(it) }
        hasMoved = false
        onFocusedWidgetChanged(hit.first)
        return true
    }

    fun pickTargetAt(point: Offset): MathWidgetPickTarget? {
        for (widgetIndex in widgets.indices.reversed()) {
            val widget = widgets[widgetIndex]
            val anchorHit = widget.hitTestKeyPoint(point, hitRadiusPx)
            if (anchorHit != null) {
                return MathWidgetPickTarget.Anchor(anchorHit)
            }

            val geometryTarget = widget.hitTestGeometry(point, hitRadiusPx)
            if (geometryTarget != null) {
                return geometryTarget
            }
        }
        return null
    }

    private fun handleMove(event: MotionEvent): Boolean {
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
                startContentPoint = currentContentPoint
                moveMathWidgetAnchor(widget, activeAnchorHit!!, delta)
            }
            activeFrameHandle == MathWidgetFrameHandle.MOVE -> {
                if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
                    return true
                }
                hasMoved = true
                val delta = currentDocumentPoint - startDocumentPoint
                startDocumentPoint = currentDocumentPoint
                moveMathWidgetBy(widget, delta)
            }
            activeFrameHandle == MathWidgetFrameHandle.ROTATE -> {
                if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
                    return true
                }
                hasMoved = true
                val rotated = rotateMathWidgetContent(widget, startDocumentPoint, currentDocumentPoint)
                startDocumentPoint = currentDocumentPoint
                rotated
            }
            activeFrameHandle != MathWidgetFrameHandle.NONE -> {
                if (widget.interactionMode != MathWidgetInteractionMode.DIRECT) {
                    return true
                }
                hasMoved = true
                val start = startBounds ?: widget.bounds
                val resized = resizeMathWidgetFrame(widget, activeFrameHandle, start, currentDocumentPoint)
                startBounds = resized.bounds.let { android.graphics.RectF(it) }
                resized
            }
            else -> widget
        }

        if (updatedWidget != widget) {
            widgets[activeWidgetIndex] = updatedWidget
            onWidgetsChanged(setOf(updatedWidget.id))
            onFocusedWidgetChanged(widgets.indexOfFirst { it.id == activeWidgetId }.takeIf { it >= 0 })
        }
        return true
    }

    private fun handleUp(): Boolean {
        val currentIndex = widgets.indexOfFirst { it.id == activeWidgetId }
        val consumed = currentIndex in widgets.indices
        if (consumed) {
            val widget = widgets[currentIndex]
            onDragFinished(widget)
        }
        clearGestureState()
        return consumed
    }

    private fun findHit(documentPoint: Offset): Pair<Int, Pair<MathWidgetFrameHandle, MathWidgetAnchorHit?>>? {
        for (widgetIndex in widgets.indices.reversed()) {
            val widget = widgets[widgetIndex]
            val frameHandle = widget.hitTestFrameHandle(documentPoint, hitRadiusPx, rotationHandleOffset = 32f)
            if (frameHandle != MathWidgetFrameHandle.NONE) {
                return widgetIndex to (frameHandle to null)
            }

            val anchorHit = widget.hitTestKeyPoint(documentPoint, hitRadiusPx)
            if (anchorHit != null) {
                return widgetIndex to (MathWidgetFrameHandle.NONE to anchorHit)
            }

            if (widget.hitTestBody(documentPoint)) {
                return widgetIndex to (MathWidgetFrameHandle.MOVE to null)
            }
        }
        return null
    }

    private fun clearGestureState() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeWidgetId = -1L
        activeFrameHandle = MathWidgetFrameHandle.NONE
        activeAnchorHit = null
        startDocumentPoint = Offset.Zero
        startContentPoint = Offset.Zero
        startBounds = null
        hasMoved = false
        onFocusedWidgetChanged(null)
    }
}
