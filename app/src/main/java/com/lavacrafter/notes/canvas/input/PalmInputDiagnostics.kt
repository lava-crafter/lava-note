package com.lavacrafter.notes.canvas.input

import android.util.Log
import android.view.MotionEvent
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG

/** Temporary hardware-calibration logging. It records stream peaks, never every MOVE frame. */
internal object PalmInputDiagnostics {
    private val peaksByPointerId = mutableMapOf<Int, ContactSample>()

    fun record(event: MotionEvent, isSamsungSpenLike: (MotionEvent) -> Boolean) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return
        if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
            for (pointerIndex in 0 until event.pointerCount) {
                val pointerId = event.getPointerId(pointerIndex)
                val sample = ContactSample.from(event, pointerIndex)
                peaksByPointerId[pointerId] = peaksByPointerId[pointerId]?.maxWith(sample) ?: sample
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> log("start", event, event.actionIndex, ContactSample.from(event, event.actionIndex), isSamsungSpenLike)

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                val pointerId = event.getPointerId(pointerIndex)
                log("peak", event, pointerIndex, peaksByPointerId.remove(pointerId) ?: ContactSample.from(event, pointerIndex), isSamsungSpenLike)
            }

            MotionEvent.ACTION_CANCEL -> {
                for (pointerIndex in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(pointerIndex)
                    peaksByPointerId.remove(pointerId)?.let { log("cancel-peak", event, pointerIndex, it, isSamsungSpenLike) }
                }
                peaksByPointerId.clear()
            }
        }
    }

    private fun log(
        label: String,
        event: MotionEvent,
        pointerIndex: Int,
        sample: ContactSample,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ) {
        if (pointerIndex !in 0 until event.pointerCount) return
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "palmInputSample: label=$label action=${event.actionMasked} pointerId=${event.getPointerId(pointerIndex)} pointerIndex=$pointerIndex pointerCount=${event.pointerCount} toolType=${event.getToolType(pointerIndex)} source=0x${Integer.toHexString(event.source)} deviceId=${event.deviceId} deviceName=${event.device?.name} touchMajor=${sample.touchMajor} toolMajor=${sample.toolMajor} size=${sample.size} pressure=${sample.pressure} palmLikeAtEvent=${event.actionMasked != MotionEvent.ACTION_CANCEL && PalmInputPolicy.isPalmLike(event, pointerIndex, isSamsungSpenLike)}",
        )
    }

    private data class ContactSample(
        val touchMajor: Float,
        val toolMajor: Float,
        val size: Float,
        val pressure: Float,
    ) {
        fun maxWith(other: ContactSample): ContactSample = ContactSample(
            touchMajor = maxOf(touchMajor, other.touchMajor),
            toolMajor = maxOf(toolMajor, other.toolMajor),
            size = maxOf(size, other.size),
            pressure = maxOf(pressure, other.pressure),
        )

        companion object {
            fun from(event: MotionEvent, pointerIndex: Int) = ContactSample(
                touchMajor = event.getTouchMajor(pointerIndex),
                toolMajor = event.getToolMajor(pointerIndex),
                size = event.getSize(pointerIndex),
                pressure = event.getPressure(pointerIndex),
            )
        }
    }
}
