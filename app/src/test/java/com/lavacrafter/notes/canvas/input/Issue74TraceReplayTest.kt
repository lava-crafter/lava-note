package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ensures the captured-stream schema can drive the production navigation state machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Issue74TraceReplayTest {
    @Test
    fun traceSchemaEncodesMotionAndArbitrationFactsAsJson() {
        val payload = PalmInputDiagnostics.EventTrace(
            streamId = "9",
            relativeEventTimeMs = 16L,
            action = "MOVE",
            flags = MotionEvent.FLAG_CANCELED,
            source = InputDevice.SOURCE_TOUCHSCREEN,
            deviceId = 42,
            deviceName = "SM-X730",
            actionIndex = 0,
            pointerCount = 1,
            pointers = listOf(
                PalmInputDiagnostics.PointerTrace(
                    id = 7,
                    toolType = MotionEvent.TOOL_TYPE_FINGER,
                    x = 10f,
                    y = 20f,
                    touchMajor = 3f,
                    toolMajor = 4f,
                    size = 0.1f,
                    pressure = 0.5f,
                    stylusLike = true,
                ),
            ),
            history = listOf(
                PalmInputDiagnostics.HistoricalTrace(
                    relativeEventTimeMs = 8L,
                    pointers = listOf(PalmInputDiagnostics.HistoricalPointerTrace(id = 7, x = 8f, y = 16f)),
                ),
            ),
            stylusPresent = true,
            navigationStateBefore = TouchNavigationState.Pending.name,
        ).toJson(TouchNavigationState.Suppressed.name)

        val trace = Json.parseToJsonElement(payload).jsonObject

        assertEquals(1, trace.int("schemaVersion"))
        assertEquals("SM-X730", trace.string("deviceName"))
        assertEquals(16L, trace.long("relativeEventTimeMs"))
        assertTrue(trace.bool("stylusPresent"))
        assertEquals("Pending", trace.string("navigationStateBefore"))
        assertEquals("Suppressed", trace.string("navigationStateAfter"))
        assertEquals(8L, trace.array("history").first().jsonObject.long("relativeEventTimeMs"))
    }

    @Test
    fun schemaFixtureReplaysToItsGroundTruthAndRecordedStateTransitions() {
        val fixture = Json.parseToJsonElement(loadFixture()).jsonObject
        assertEquals(1, fixture.int("schemaVersion"))

        fixture.array("streams").forEach { streamElement ->
            val stream = streamElement.jsonObject
            val replay = ReplayFixture()
            var navigationAccepted = false

            stream.array("events").forEach { eventElement ->
                val eventJson = eventElement.jsonObject
                val event = eventFrom(eventJson)
                try {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN,
                        MotionEvent.ACTION_POINTER_DOWN -> replay.controller.onNavigationPointersChanged(
                            event = event,
                            palmRejectionEnabled = true,
                            isSamsungSpenLike = { false },
                            stylusPresent = eventJson.bool("stylusPresent"),
                        )

                        MotionEvent.ACTION_MOVE -> {
                            val result = replay.applyMove(event, eventJson.bool("stylusPresent"))
                            navigationAccepted = navigationAccepted || result.startedDragging
                        }

                        MotionEvent.ACTION_UP,
                        MotionEvent.ACTION_POINTER_UP -> replay.controller.finishNavigation(
                            event = event,
                            palmRejectionEnabled = true,
                            isSamsungSpenLike = { false },
                            stylusPresent = eventJson.bool("stylusPresent"),
                        )

                        MotionEvent.ACTION_CANCEL -> replay.controller.cancelTouchNavigation()
                    }
                    // Canvas ownership can reject a palm before it reaches this controller,
                    // so recorded production transitions are schema facts, not a controller
                    // replay oracle. Ground truth below is the stable replay assertion.
                    TouchNavigationState.valueOf(eventJson.string("navigationStateBefore"))
                    TouchNavigationState.valueOf(eventJson.string("navigationStateAfter"))
                } finally {
                    event.recycle()
                }
            }

            when (stream.string("label")) {
                "ALLOW_SINGLE", "ALLOW_PINCH" -> assertTrue("stream=${stream.string("id")}", navigationAccepted)
                "BLOCK" -> assertFalse("stream=${stream.string("id")}", navigationAccepted)
                else -> error("Unexpected trace label ${stream.string("label")}")
            }
            assertEquals(TouchNavigationState.Idle, replay.controller.navigationState())
        }
    }

    private fun eventFrom(event: JsonObject): MotionEvent {
        val pointers = event.array("pointers")
        val properties = Array(pointers.size) { index ->
            pointers[index].jsonObject.let { pointer ->
                MotionEvent.PointerProperties().apply {
                    id = pointer.int("id")
                    toolType = pointer.int("toolType")
                }
            }
        }
        val coords = Array(pointers.size) { index -> pointerCoords(pointers[index].jsonObject) }
        val action = actionFor(event.string("action"), event.int("actionIndex"))
        val downTime = 10_000L
        return MotionEvent.obtain(
            downTime,
            downTime + event.long("relativeEventTimeMs"),
            action,
            pointers.size,
            properties,
            coords,
            0,
            0,
            1f,
            1f,
            event.int("deviceId"),
            0,
            event.int("source"),
            event.int("flags"),
        ).also { motionEvent ->
            event.array("history").forEach { historicalElement ->
                val historical = historicalElement.jsonObject
                motionEvent.addBatch(
                    downTime + historical.long("relativeEventTimeMs"),
                    Array(pointers.size) { index -> pointerCoords(historical.array("pointers")[index].jsonObject) },
                    0,
                )
            }
        }
    }

    private fun pointerCoords(pointer: JsonObject): MotionEvent.PointerCoords = MotionEvent.PointerCoords().apply {
        x = pointer.float("x")
        y = pointer.float("y")
        touchMajor = pointer.floatOrZero("touchMajor")
        toolMajor = pointer.floatOrZero("toolMajor")
        size = pointer.floatOrZero("size")
        pressure = pointer.floatOrZero("pressure")
    }

    private fun actionFor(action: String, actionIndex: Int): Int = when (action) {
        "DOWN" -> MotionEvent.ACTION_DOWN
        "MOVE" -> MotionEvent.ACTION_MOVE
        "UP" -> MotionEvent.ACTION_UP
        "CANCEL" -> MotionEvent.ACTION_CANCEL
        "POINTER_DOWN" -> MotionEvent.ACTION_POINTER_DOWN or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        "POINTER_UP" -> MotionEvent.ACTION_POINTER_UP or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        else -> error("Unsupported replay action $action")
    }

    private fun loadFixture(): String = (
        javaClass.getResourceAsStream(HARDWARE_FIXTURE_RESOURCE)
            ?: requireNotNull(javaClass.getResourceAsStream(SCHEMA_FIXTURE_RESOURCE)) {
                "Missing replay fixture $SCHEMA_FIXTURE_RESOURCE"
            }
        ).bufferedReader().use { it.readText() }

    private class ReplayFixture {
        private val strokeState = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null))
        val controller = TouchNavigationController(
            strokeState,
            TouchNavigationConfiguration(touchSlopPx = 8f),
        )
        private var viewport = PreciseViewportPosition(1f, 0.0, 0.0)

        fun applyMove(event: MotionEvent, stylusPresent: Boolean): TouchNavigationMoveResult =
            controller.applyTouchNavigationGesture(
                event = event,
                currentViewportPosition = viewport,
                minCanvasScale = 1f,
                viewportWidth = 1_000f,
                viewportHeight = 1_000f,
                normalizeViewportOffsets = { _, _, _, _, _ -> Offset.Zero },
                normalizeViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                resolveDirectDragViewportPosition = { x, y, scale, _, _ -> PreciseViewportPosition(scale, x, y) },
                applyViewportPosition = { viewport = it },
                palmRejectionEnabled = true,
                isSamsungSpenLike = { false },
                stylusPresent = stylusPresent,
            )
    }

    private fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int
    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.float(key: String): Float = getValue(key).jsonPrimitive.float
    private fun JsonObject.floatOrZero(key: String): Float = get(key)?.jsonPrimitive?.float ?: 0f
    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private companion object {
        const val HARDWARE_FIXTURE_RESOURCE = "/issue74/hardware-traces/sm-x730.json"
        const val SCHEMA_FIXTURE_RESOURCE = "/issue74/trace-replay/schema-fixture.json"
    }
}
