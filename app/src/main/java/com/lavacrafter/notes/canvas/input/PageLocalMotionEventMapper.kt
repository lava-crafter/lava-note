// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.graphics.RectF
import android.view.MotionEvent
import com.lavacrafter.notes.model.CanvasViewportTransform

internal object PageLocalMotionEventMapper {
    fun createPageLocalEvent(
        rawEvent: MotionEvent,
        viewport: CanvasViewportTransform,
        pageRect: RectF,
    ): MotionEvent {
        val pointerCount = rawEvent.pointerCount
        val historySize = rawEvent.historySize
        val pointerProperties = Array(pointerCount) { MotionEvent.PointerProperties() }
        val pointerCoords = Array(pointerCount) { MotionEvent.PointerCoords() }

        for (pointerIndex in 0 until pointerCount) {
            rawEvent.getPointerProperties(pointerIndex, pointerProperties[pointerIndex])
            if (historySize > 0) {
                rawEvent.getHistoricalPointerCoords(pointerIndex, 0, pointerCoords[pointerIndex])
            } else {
                rawEvent.getPointerCoords(pointerIndex, pointerCoords[pointerIndex])
            }
            mapToPageLocal(pointerCoords[pointerIndex], viewport, pageRect)
        }

        val initialEventTime = if (historySize > 0) rawEvent.getHistoricalEventTime(0) else rawEvent.eventTime
        return MotionEvent.obtain(
            rawEvent.downTime,
            initialEventTime,
            rawEvent.action,
            pointerCount,
            pointerProperties,
            pointerCoords,
            rawEvent.metaState,
            rawEvent.buttonState,
            rawEvent.xPrecision,
            rawEvent.yPrecision,
            rawEvent.deviceId,
            rawEvent.edgeFlags,
            rawEvent.source,
            rawEvent.flags,
        ).also { pageLocalEvent ->
            if (historySize == 0) {
                return@also
            }
            val batchCoords = Array(pointerCount) { MotionEvent.PointerCoords() }
            for (historyIndex in 1 until historySize) {
                for (pointerIndex in 0 until pointerCount) {
                    rawEvent.getHistoricalPointerCoords(pointerIndex, historyIndex, batchCoords[pointerIndex])
                    mapToPageLocal(batchCoords[pointerIndex], viewport, pageRect)
                }
                pageLocalEvent.addBatch(rawEvent.getHistoricalEventTime(historyIndex), batchCoords, rawEvent.metaState)
            }
            for (pointerIndex in 0 until pointerCount) {
                rawEvent.getPointerCoords(pointerIndex, batchCoords[pointerIndex])
                mapToPageLocal(batchCoords[pointerIndex], viewport, pageRect)
            }
            pageLocalEvent.addBatch(rawEvent.eventTime, batchCoords, rawEvent.metaState)
        }
    }

    private fun mapToPageLocal(
        pointerCoords: MotionEvent.PointerCoords,
        viewport: CanvasViewportTransform,
        pageRect: RectF,
    ) {
        val scale = viewport.safeScale.toDouble().coerceAtLeast(0.001)
        val rawX = pointerCoords.x.toDouble()
        val rawY = pointerCoords.y.toDouble()
        val documentX = viewport.screenOriginDocumentX + rawX / scale
        val documentY = if (viewport.invertYAxis) {
            viewport.screenOriginDocumentY - rawY / scale
        } else {
            viewport.screenOriginDocumentY + rawY / scale
        }

        pointerCoords.x = (documentX - pageRect.left.toDouble()).toFloat()
        pointerCoords.y = (documentY - pageRect.top.toDouble()).toFloat()
    }
}
