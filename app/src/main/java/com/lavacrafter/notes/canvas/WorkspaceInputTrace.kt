package com.lavacrafter.notes.canvas

import android.view.MotionEvent
import java.util.concurrent.atomic.AtomicLong

/**
 * Correlates a physical MotionEvent stream across the Activity, Compose, and AndroidView layers.
 * This is debug-only instrumentation and must not participate in input ownership decisions.
 */
internal object WorkspaceInputTrace {
    private val nextStreamId = AtomicLong(1L)
    private val streamIdsByDownTime = mutableMapOf<Long, Long>()

    fun beginAtActivity(event: MotionEvent) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED || event.actionMasked != MotionEvent.ACTION_DOWN) return
        streamIdsByDownTime.getOrPut(event.downTime) { nextStreamId.getAndIncrement() }
    }

    fun finishAtActivity(event: MotionEvent) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            streamIdsByDownTime.remove(event.downTime)
        }
    }

    fun streamId(event: MotionEvent): String = streamIdsByDownTime[event.downTime]?.toString() ?: "untracked"

    fun eventSummary(event: MotionEvent): String {
        val actionIndex = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        val pointerSummary = buildString {
            for (index in 0 until event.pointerCount) {
                if (index > 0) append(';')
                append("id=")
                append(event.getPointerId(index))
                append(",tool=")
                append(event.getToolType(index))
                append(",local=(")
                append(event.getX(index))
                append(',')
                append(event.getY(index))
                append(')')
            }
        }
        return "stream=${streamId(event)} action=${actionName(event.actionMasked)} " +
            "actionIndex=$actionIndex source=0x${Integer.toHexString(event.source)} " +
            "deviceId=${event.deviceId} eventTime=${event.eventTime} downTime=${event.downTime} " +
            "raw=(${event.rawX},${event.rawY}) pointers=[$pointerSummary]"
    }

    fun isBoundaryEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN,
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL,
        MotionEvent.ACTION_POINTER_DOWN,
        MotionEvent.ACTION_POINTER_UP -> true
        else -> false
    }

    private fun actionName(action: Int): String = when (action) {
        MotionEvent.ACTION_DOWN -> "DOWN"
        MotionEvent.ACTION_UP -> "UP"
        MotionEvent.ACTION_MOVE -> "MOVE"
        MotionEvent.ACTION_CANCEL -> "CANCEL"
        MotionEvent.ACTION_POINTER_DOWN -> "POINTER_DOWN"
        MotionEvent.ACTION_POINTER_UP -> "POINTER_UP"
        MotionEvent.ACTION_HOVER_MOVE -> "HOVER_MOVE"
        else -> action.toString()
    }
}
