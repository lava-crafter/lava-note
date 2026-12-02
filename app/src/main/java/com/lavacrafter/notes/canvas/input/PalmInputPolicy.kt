// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import kotlin.math.max

internal data class PalmInputConfiguration(
    val palmContactMajorPx: Float = 140f,
    val largeContactMajorPx: Float = 40f,
    val largeContactSize: Float = 0.13f,
    val palmContactSize: Float = 0.8f,
    val elongatedContactMajorPx: Float = 40f,
    val elongatedContactAspectRatio: Float = 3.5f,
)

internal object PalmInputPolicy {
    private val defaultConfiguration = PalmInputConfiguration()

    fun isPalmLike(
        event: MotionEvent,
        pointerIndex: Int,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        configuration: PalmInputConfiguration = defaultConfiguration,
    ): Boolean {
        if (pointerIndex !in 0 until event.pointerCount) {
            return false
        }
        if (StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike)) {
            return false
        }
        for (history in 0 until event.historySize) {
            if (isPalmContact(
                    event.getHistoricalTouchMajor(pointerIndex, history),
                    event.getHistoricalTouchMinor(pointerIndex, history),
                    event.getHistoricalToolMajor(pointerIndex, history),
                    event.getHistoricalToolMinor(pointerIndex, history),
                    event.getHistoricalSize(pointerIndex, history),
                    configuration,
                )
            ) return true
        }
        return isPalmContact(
            event.getTouchMajor(pointerIndex), event.getTouchMinor(pointerIndex),
            event.getToolMajor(pointerIndex), event.getToolMinor(pointerIndex),
            event.getSize(pointerIndex), configuration,
        )
    }

    private fun isPalmContact(
        touchMajor: Float,
        touchMinor: Float,
        toolMajor: Float,
        toolMinor: Float,
        contactSize: Float,
        configuration: PalmInputConfiguration,
    ): Boolean {
        val contactMajor = max(touchMajor, toolMajor)
        // Compare axes from the same ellipse. Zero/missing minor axes are not evidence.
        val elongated = (touchMajor >= configuration.elongatedContactMajorPx && touchMinor > 0f &&
            touchMajor / touchMinor >= configuration.elongatedContactAspectRatio) ||
            (toolMajor >= configuration.elongatedContactMajorPx && toolMinor > 0f &&
                toolMajor / toolMinor >= configuration.elongatedContactAspectRatio)
        return contactMajor >= configuration.palmContactMajorPx ||
            (contactMajor >= configuration.largeContactMajorPx && contactSize >= configuration.largeContactSize) ||
            contactSize >= configuration.palmContactSize || elongated
    }

    fun eventHasPalmTouch(
        event: MotionEvent,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        configuration: PalmInputConfiguration = defaultConfiguration,
    ): Boolean {
        return activePointerIndices(event).any { pointerIndex ->
            isPalmLike(event, pointerIndex, isSamsungSpenLike, configuration)
        }
    }

    private fun activePointerIndices(event: MotionEvent): IntRange {
        return 0 until when (event.actionMasked) {
            MotionEvent.ACTION_CANCEL -> 0
            else -> event.pointerCount
        }
    }
}
