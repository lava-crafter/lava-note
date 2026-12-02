// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.input.isCanceledTermination
import com.lavacrafter.notes.canvas.input.StylusInputPolicy

internal class ImageCropInputHandler(private val session: ImageCropSession) {
    private var pointerId = -1
    private var navigating = false
    private var stylusOwnsDrag = false

    fun reset() {
        pointerId = -1
        navigating = false
        stylusOwnsDrag = false
        session.endDrag(cancel = true)
    }

    fun onTouch(
        event: MotionEvent,
        screenToPage: (Offset) -> Offset,
        touchRadiusOnPage: Float,
        inputAllowed: Boolean,
        navigate: (MotionEvent) -> Boolean,
        stylusInput: Boolean = StylusInputPolicy.isStylusLike(event.getToolType(event.actionIndex)),
    ): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) reset()
        if (event.isCanceledTermination()) {
            if (navigating) navigate(event)
            if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.getPointerId(event.actionIndex) == pointerId || navigating) reset()
            return true
        }
        if (stylusOwnsDrag) {
            val index = event.findPointerIndex(pointerId)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (index >= 0) session.updateDrag(screenToPage(Offset(event.getX(index), event.getY(index))))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pointerId) {
                    if (index >= 0) session.updateDrag(screenToPage(Offset(event.getX(index), event.getY(index))))
                    session.endDrag()
                    pointerId = -1
                    stylusOwnsDrag = false
                }
            }
            return true
        }
        if (stylusInput && inputAllowed && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
            if (navigating) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                try { navigate(cancel) } finally { cancel.recycle() }
            }
            reset()
            stylusOwnsDrag = true
            pointerId = event.getPointerId(event.actionIndex)
            session.beginDrag(screenToPage(Offset(event.getX(event.actionIndex), event.getY(event.actionIndex))), touchRadiusOnPage)
            return true
        }
        if (!inputAllowed) {
            if (navigating) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                try { navigate(cancel) } finally { cancel.recycle() }
            }
            reset()
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !navigating) {
            session.endDrag(cancel = true)
            pointerId = -1
            navigating = true
            val properties = MotionEvent.PointerProperties().also { event.getPointerProperties(0, it) }
            val coordinates = MotionEvent.PointerCoords().also { event.getPointerCoords(0, it) }
            val down = MotionEvent.obtain(
                event.downTime, event.eventTime, MotionEvent.ACTION_DOWN, 1,
                arrayOf(properties), arrayOf(coordinates), event.metaState, event.buttonState,
                event.xPrecision, event.yPrecision, event.deviceId, event.edgeFlags, event.source, event.flags,
            )
            try { navigate(down) } finally { down.recycle() }
        }
        if (navigating) {
            navigate(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) reset()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = event.getPointerId(0)
                session.beginDrag(screenToPage(Offset(event.x, event.y)), touchRadiusOnPage)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) session.updateDrag(screenToPage(Offset(event.getX(index), event.getY(index))))
            }
            MotionEvent.ACTION_UP -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) session.updateDrag(screenToPage(Offset(event.getX(index), event.getY(index))))
                session.endDrag()
                pointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }
}
