package com.lavacrafter.notes.canvas.input

import android.util.Log
import android.view.MotionEvent
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace

/**
 * Debug-only, per-event trace for the small real-device #74 capture. The JSON payload is
 * deliberately self-contained so `tools/device-test/issue74_trace.py` can collect it from
 * logcat without depending on implementation-specific text logs.
 */
internal object PalmInputDiagnostics {
    private const val TRACE_PREFIX = "issue74Trace: "
    private const val SCHEMA_VERSION = 1

    fun begin(
        event: MotionEvent,
        stylusPresent: Boolean,
        navigationStateBefore: TouchNavigationState,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): EventTrace? {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return null
        return EventTrace(
            streamId = WorkspaceInputTrace.streamId(event),
            relativeEventTimeMs = event.eventTime - event.downTime,
            action = actionName(event.actionMasked),
            flags = event.flags,
            source = event.source,
            deviceId = event.deviceId,
            deviceName = event.device?.name,
            actionIndex = event.actionIndex,
            pointerCount = event.pointerCount,
            pointers = List(event.pointerCount) { pointerIndex ->
                PointerTrace(
                    id = event.getPointerId(pointerIndex),
                    toolType = event.getToolType(pointerIndex),
                    x = event.getX(pointerIndex),
                    y = event.getY(pointerIndex),
                    touchMajor = event.getTouchMajor(pointerIndex),
                    toolMajor = event.getToolMajor(pointerIndex),
                    size = event.getSize(pointerIndex),
                    pressure = event.getPressure(pointerIndex),
                    stylusLike = StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike),
                )
            },
            history = List(event.historySize) { historyIndex ->
                HistoricalTrace(
                    relativeEventTimeMs = event.getHistoricalEventTime(historyIndex) - event.downTime,
                    pointers = List(event.pointerCount) { pointerIndex ->
                        HistoricalPointerTrace(
                            id = event.getPointerId(pointerIndex),
                            x = event.getHistoricalX(pointerIndex, historyIndex),
                            y = event.getHistoricalY(pointerIndex, historyIndex),
                        )
                    },
                )
            },
            stylusPresent = stylusPresent,
            navigationStateBefore = navigationStateBefore.name,
        )
    }

    fun finish(trace: EventTrace?, navigationStateAfter: TouchNavigationState) {
        if (trace == null) return
        Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, TRACE_PREFIX + trace.toJson(navigationStateAfter.name))
    }

    internal data class EventTrace(
        val streamId: String,
        val relativeEventTimeMs: Long,
        val action: String,
        val flags: Int,
        val source: Int,
        val deviceId: Int,
        val deviceName: String?,
        val actionIndex: Int,
        val pointerCount: Int,
        val pointers: List<PointerTrace>,
        val history: List<HistoricalTrace>,
        val stylusPresent: Boolean,
        val navigationStateBefore: String,
    ) {
        fun toJson(navigationStateAfter: String): String = buildString {
            append('{')
            append("\"schemaVersion\":").append(SCHEMA_VERSION)
            append(",\"streamId\":").append(jsonString(streamId))
            append(",\"relativeEventTimeMs\":").append(relativeEventTimeMs)
            append(",\"action\":").append(jsonString(action))
            append(",\"flags\":").append(flags)
            append(",\"source\":").append(source)
            append(",\"deviceId\":").append(deviceId)
            append(",\"deviceName\":").append(deviceName?.let(::jsonString) ?: "null")
            append(",\"actionIndex\":").append(actionIndex)
            append(",\"pointerCount\":").append(pointerCount)
            append(",\"pointers\":").append(buildJsonArray(pointers) { it.toJson() })
            append(",\"history\":").append(buildJsonArray(history) { it.toJson() })
            append(",\"stylusPresent\":").append(stylusPresent)
            append(",\"navigationStateBefore\":").append(jsonString(navigationStateBefore))
            append(",\"navigationStateAfter\":").append(jsonString(navigationStateAfter))
            append('}')
        }
    }

    internal data class PointerTrace(
        val id: Int,
        val toolType: Int,
        val x: Float,
        val y: Float,
        val touchMajor: Float,
        val toolMajor: Float,
        val size: Float,
        val pressure: Float,
        val stylusLike: Boolean,
    ) {
        fun toJson(): String = "{\"id\":$id,\"toolType\":$toolType,\"x\":${x.jsonNumber()},\"y\":${y.jsonNumber()}," +
            "\"touchMajor\":${touchMajor.jsonNumber()},\"toolMajor\":${toolMajor.jsonNumber()},\"size\":${size.jsonNumber()}," +
            "\"pressure\":${pressure.jsonNumber()},\"stylusLike\":$stylusLike}"
    }

    internal data class HistoricalTrace(
        val relativeEventTimeMs: Long,
        val pointers: List<HistoricalPointerTrace>,
    ) {
        fun toJson(): String = "{\"relativeEventTimeMs\":$relativeEventTimeMs,\"pointers\":" +
            buildJsonArray(pointers) { it.toJson() } + "}"
    }

    internal data class HistoricalPointerTrace(val id: Int, val x: Float, val y: Float) {
        fun toJson(): String = "{\"id\":$id,\"x\":${x.jsonNumber()},\"y\":${y.jsonNumber()}}"
    }

    private fun <T> buildJsonArray(values: List<T>, encode: (T) -> String): String =
        values.joinToString(prefix = "[", postfix = "]", transform = encode)

    private fun Float.jsonNumber(): String =
        if (isFinite()) toString() else "null"

    private fun jsonString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun actionName(action: Int): String = when (action) {
        MotionEvent.ACTION_DOWN -> "DOWN"
        MotionEvent.ACTION_UP -> "UP"
        MotionEvent.ACTION_MOVE -> "MOVE"
        MotionEvent.ACTION_CANCEL -> "CANCEL"
        MotionEvent.ACTION_POINTER_DOWN -> "POINTER_DOWN"
        MotionEvent.ACTION_POINTER_UP -> "POINTER_UP"
        MotionEvent.ACTION_HOVER_ENTER -> "HOVER_ENTER"
        MotionEvent.ACTION_HOVER_MOVE -> "HOVER_MOVE"
        MotionEvent.ACTION_HOVER_EXIT -> "HOVER_EXIT"
        else -> action.toString()
    }
}
