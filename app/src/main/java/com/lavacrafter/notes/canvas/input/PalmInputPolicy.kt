package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import kotlin.math.max

internal data class PalmInputConfiguration(
    val palmContactMajorPx: Float = 140f,
    val largeContactMajorPx: Float = 40f,
    val largeContactSize: Float = 0.13f,
    val palmContactSize: Float = 0.8f,
)

internal object PalmInputPolicy {
    fun isPalmLike(
        event: MotionEvent,
        pointerIndex: Int,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        configuration: PalmInputConfiguration = PalmInputConfiguration(),
    ): Boolean {
        if (pointerIndex !in 0 until event.pointerCount) {
            return false
        }
        if (StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike)) {
            return false
        }
        val touchMajor = event.getTouchMajor(pointerIndex)
        val toolMajor = event.getToolMajor(pointerIndex)
        val contactMajor = max(touchMajor, toolMajor)
        val contactSize = event.getSize(pointerIndex)
        return contactMajor >= configuration.palmContactMajorPx ||
            (contactMajor >= configuration.largeContactMajorPx && contactSize >= configuration.largeContactSize) ||
            contactSize >= configuration.palmContactSize
    }

    fun eventHasPalmTouch(
        event: MotionEvent,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        configuration: PalmInputConfiguration = PalmInputConfiguration(),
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
