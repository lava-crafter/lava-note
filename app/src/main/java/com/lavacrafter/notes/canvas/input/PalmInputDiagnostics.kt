// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.os.Build
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug-only, per-event trace for the small real-device palm-rejection capture. The JSON payload is
 * deliberately self-contained so `tools/device-test/issue74_trace.py` can collect it from
 * logcat without depending on implementation-specific text logs.
 */
internal object PalmInputDiagnostics {
    private const val TRACE_PREFIX = "issue74Trace: "
    private const val SCHEMA_VERSION = 2
    private const val TOUCHSCREEN_RANGES_RECORD_TYPE = "touchscreenRanges"
    private val touchscreenRangesLogged = AtomicBoolean(false)
    private val touchscreenAxes = linkedMapOf(
        "touchMajor" to MotionEvent.AXIS_TOUCH_MAJOR,
        "touchMinor" to MotionEvent.AXIS_TOUCH_MINOR,
        "toolMajor" to MotionEvent.AXIS_TOOL_MAJOR,
        "toolMinor" to MotionEvent.AXIS_TOOL_MINOR,
        "size" to MotionEvent.AXIS_SIZE,
        "pressure" to MotionEvent.AXIS_PRESSURE,
        "orientation" to MotionEvent.AXIS_ORIENTATION,
    )

    fun begin(
        event: MotionEvent,
        stylusPresent: Boolean,
        navigationStateBefore: TouchNavigationState,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): EventTrace? {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) return null
        logTouchscreenRangesOnce(event)
        return EventTrace(
            streamId = WorkspaceInputTrace.streamId(event),
            relativeEventTimeMs = event.eventTime - event.downTime,
            action = actionName(event.actionMasked),
            classification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.classification
            } else {
                null
            },
            edgeFlags = event.edgeFlags,
            buttonState = event.buttonState,
            metaState = event.metaState,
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
                    touchMinor = event.getTouchMinor(pointerIndex),
                    toolMajor = event.getToolMajor(pointerIndex),
                    toolMinor = event.getToolMinor(pointerIndex),
                    size = event.getSize(pointerIndex),
                    pressure = event.getPressure(pointerIndex),
                    orientation = event.getOrientation(pointerIndex),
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
                            touchMajor = event.getHistoricalTouchMajor(pointerIndex, historyIndex),
                            touchMinor = event.getHistoricalTouchMinor(pointerIndex, historyIndex),
                            toolMajor = event.getHistoricalToolMajor(pointerIndex, historyIndex),
                            toolMinor = event.getHistoricalToolMinor(pointerIndex, historyIndex),
                            size = event.getHistoricalSize(pointerIndex, historyIndex),
                            pressure = event.getHistoricalPressure(pointerIndex, historyIndex),
                            orientation = event.getHistoricalOrientation(pointerIndex, historyIndex),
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
        val classification: Int?,
        val edgeFlags: Int,
        val buttonState: Int,
        val metaState: Int,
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
            append(",\"classification\":").append(classification ?: "null")
            append(",\"edgeFlags\":").append(edgeFlags)
            append(",\"buttonState\":").append(buttonState)
            append(",\"metaState\":").append(metaState)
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
        val touchMinor: Float,
        val toolMajor: Float,
        val toolMinor: Float,
        val size: Float,
        val pressure: Float,
        val orientation: Float,
        val stylusLike: Boolean,
    ) {
        fun toJson(): String = "{\"id\":$id,\"toolType\":$toolType,\"x\":${x.jsonNumber()},\"y\":${y.jsonNumber()}," +
            "\"touchMajor\":${touchMajor.jsonNumber()},\"touchMinor\":${touchMinor.jsonNumber()}," +
            "\"toolMajor\":${toolMajor.jsonNumber()},\"toolMinor\":${toolMinor.jsonNumber()}," +
            "\"size\":${size.jsonNumber()},\"pressure\":${pressure.jsonNumber()}," +
            "\"orientation\":${orientation.jsonNumber()},\"stylusLike\":$stylusLike}"
    }

    internal data class HistoricalTrace(
        val relativeEventTimeMs: Long,
        val pointers: List<HistoricalPointerTrace>,
    ) {
        fun toJson(): String = "{\"relativeEventTimeMs\":$relativeEventTimeMs,\"pointers\":" +
            buildJsonArray(pointers) { it.toJson() } + "}"
    }

    internal data class HistoricalPointerTrace(
        val id: Int,
        val x: Float,
        val y: Float,
        val touchMajor: Float,
        val touchMinor: Float,
        val toolMajor: Float,
        val toolMinor: Float,
        val size: Float,
        val pressure: Float,
        val orientation: Float,
    ) {
        fun toJson(): String = "{\"id\":$id,\"x\":${x.jsonNumber()},\"y\":${y.jsonNumber()}," +
            "\"touchMajor\":${touchMajor.jsonNumber()},\"touchMinor\":${touchMinor.jsonNumber()}," +
            "\"toolMajor\":${toolMajor.jsonNumber()},\"toolMinor\":${toolMinor.jsonNumber()}," +
            "\"size\":${size.jsonNumber()},\"pressure\":${pressure.jsonNumber()}," +
            "\"orientation\":${orientation.jsonNumber()}}"
    }

    /** A null axis entry means the touchscreen device does not advertise that axis. */
    internal data class TouchscreenMotionRangeTrace(
        val axis: Int,
        val source: Int,
        val min: Float,
        val max: Float,
        val flat: Float,
        val fuzz: Float,
        val resolution: Float,
    ) {
        fun toJson(): String = "{\"axis\":$axis,\"source\":$source,\"min\":${min.jsonNumber()}," +
            "\"max\":${max.jsonNumber()},\"flat\":${flat.jsonNumber()},\"fuzz\":${fuzz.jsonNumber()}," +
            "\"resolution\":${resolution.jsonNumber()}}"

        companion object {
            fun from(range: InputDevice.MotionRange): TouchscreenMotionRangeTrace =
                TouchscreenMotionRangeTrace(
                    axis = range.axis,
                    source = range.source,
                    min = range.min,
                    max = range.max,
                    flat = range.flat,
                    fuzz = range.fuzz,
                    resolution = range.resolution,
                )
        }
    }

    internal data class TouchscreenRangesTrace(
        val deviceId: Int,
        val deviceName: String?,
        val ranges: Map<String, TouchscreenMotionRangeTrace?>,
    ) {
        fun toJson(): String = buildString {
            append('{')
            append("\"schemaVersion\":").append(SCHEMA_VERSION)
            append(",\"recordType\":").append(jsonString(TOUCHSCREEN_RANGES_RECORD_TYPE))
            append(",\"deviceId\":").append(deviceId)
            append(",\"deviceName\":").append(deviceName?.let(::jsonString) ?: "null")
            append(",\"source\":").append(InputDevice.SOURCE_TOUCHSCREEN)
            append(",\"ranges\":{")
            append(touchscreenAxes.keys.joinToString { name ->
                jsonString(name) + ":" + (ranges[name]?.toJson() ?: "null")
            })
            append("}}")
        }

        companion object {
            fun from(device: InputDevice): TouchscreenRangesTrace = TouchscreenRangesTrace(
                deviceId = device.id,
                deviceName = device.name,
                ranges = touchscreenAxes.mapValues { (_, axis) ->
                    device.getMotionRange(axis, InputDevice.SOURCE_TOUCHSCREEN)?.let(TouchscreenMotionRangeTrace::from)
                },
            )
        }
    }

    private fun <T> buildJsonArray(values: List<T>, encode: (T) -> String): String =
        values.joinToString(prefix = "[", postfix = "]", transform = encode)

    private fun Float.jsonNumber(): String =
        if (isFinite()) toString() else "null"

    private fun jsonString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun logTouchscreenRangesOnce(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
        val device = event.device ?: return
        if (!touchscreenRangesLogged.compareAndSet(false, true)) return
        Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, TRACE_PREFIX + TouchscreenRangesTrace.from(device).toJson())
    }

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
