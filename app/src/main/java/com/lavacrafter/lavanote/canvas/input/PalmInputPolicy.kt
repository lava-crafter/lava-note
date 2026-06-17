package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import kotlin.math.max

internal object PalmInputPolicy {
    private const val PalmContactMajorPx = 140f
    private const val LargeContactMajorPx = 96f
    private const val LargeContactSize = 0.35f
    private const val PalmContactSize = 0.8f

    fun isPalmLike(
        event: MotionEvent,
        pointerIndex: Int,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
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
        return contactMajor >= PalmContactMajorPx ||
            (contactMajor >= LargeContactMajorPx && contactSize >= LargeContactSize) ||
            contactSize >= PalmContactSize
    }

    fun eventHasPalmTouch(
        event: MotionEvent,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        return activePointerIndices(event).any { pointerIndex ->
            isPalmLike(event, pointerIndex, isSamsungSpenLike)
        }
    }

    private fun activePointerIndices(event: MotionEvent): IntRange {
        return 0 until when (event.actionMasked) {
            MotionEvent.ACTION_CANCEL -> 0
            else -> event.pointerCount
        }
    }
}
