package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
    fun schemaFixtureParsesAndReplaysToItsGroundTruth() {
        assertFixtureReplays(loadFixture(SCHEMA_FIXTURE_RESOURCE))
    }

    @Test
    fun smX730HardwareFixtureReplaysToItsGroundTruthWhenCaptured() {
        assumeTrue(
            "SM-X730 hardware fixture is absent; collect it with tools/device-test/issue74_trace.py",
            javaClass.getResource(HARDWARE_FIXTURE_RESOURCE) != null,
        )
        assertFixtureReplays(loadFixture(HARDWARE_FIXTURE_RESOURCE))
    }

    @Test
    fun eventReconstructionPreservesHistoricalSamplesBeforeCurrentSample() {
        val recorded = Json.parseToJsonElement(
            """
            {"schemaVersion":1,"streamId":"history","relativeEventTimeMs":16,"action":"MOVE","flags":0,"source":4098,"deviceId":1,"deviceName":"fixture","actionIndex":0,"pointerCount":2,"pointers":[{"id":4,"toolType":1,"x":40.0,"y":140.0,"touchMajor":3.0,"toolMajor":4.0,"size":0.1,"pressure":0.5,"stylusLike":false},{"id":7,"toolType":1,"x":70.0,"y":170.0,"touchMajor":5.0,"toolMajor":6.0,"size":0.2,"pressure":0.7,"stylusLike":false}],"history":[{"relativeEventTimeMs":5,"pointers":[{"id":7,"x":7.0,"y":107.0},{"id":4,"x":4.0,"y":104.0}]},{"relativeEventTimeMs":10,"pointers":[{"id":7,"x":17.0,"y":117.0},{"id":4,"x":14.0,"y":114.0}]}],"stylusPresent":false,"navigationStateBefore":"Pending","navigationStateAfter":"Pending"}
            """.trimIndent(),
        ).jsonObject

        val replayed = eventFrom(recorded)
        try {
            assertEquals(replayEventTime(recorded), replayed.eventTime)
            assertEquals(recorded.array("history").size, replayed.historySize)
            recorded.array("history").forEachIndexed { historyIndex, historyElement ->
                val history = historyElement.jsonObject
                assertEquals(replayEventTime(history), replayed.getHistoricalEventTime(historyIndex))
                history.array("pointers").forEach { pointerElement ->
                    val pointer = pointerElement.jsonObject
                    val pointerIndex = replayed.findPointerIndex(pointer.int("id"))
                    assertTrue("missing historical pointer ${pointer.int("id")}", pointerIndex >= 0)
                    assertEquals(pointer.float("x"), replayed.getHistoricalX(pointerIndex, historyIndex), 0f)
                    assertEquals(pointer.float("y"), replayed.getHistoricalY(pointerIndex, historyIndex), 0f)
                }
            }
            recorded.array("pointers").forEachIndexed { pointerIndex, pointerElement ->
                val pointer = pointerElement.jsonObject
                assertEquals(pointer.float("x"), replayed.getX(pointerIndex), 0f)
                assertEquals(pointer.float("y"), replayed.getY(pointerIndex), 0f)
            }
        } finally {
            replayed.recycle()
        }
    }

    @Test
    fun fingerToolRecordedAsStylusLikeRemainsStylusLikeDuringReplay() {
        val recorded = Json.parseToJsonElement(
            """
            {"schemaVersion":1,"streamId":"samsung-spen","relativeEventTimeMs":0,"action":"DOWN","flags":0,"source":4098,"deviceId":1,"deviceName":"fixture","actionIndex":0,"pointerCount":1,"pointers":[{"id":0,"toolType":1,"x":100.0,"y":100.0,"touchMajor":150.0,"toolMajor":150.0,"size":0.8,"pressure":1.0,"stylusLike":true}],"history":[],"stylusPresent":false,"navigationStateBefore":"Idle","navigationStateAfter":"Pending"}
            """.trimIndent(),
        ).jsonObject
        val replayed = eventFrom(recorded)
        try {
            assertEquals(MotionEvent.TOOL_TYPE_FINGER, replayed.getToolType(0))
            assertTrue(StylusInputPolicy.isStylusLike(replayed, 0, { recorded.hasStylusLikePointer() }))

            val replay = ReplayFixture()
            replay.controller.onNavigationPointersChanged(
                event = replayed,
                palmRejectionEnabled = true,
                isSamsungSpenLike = { recorded.hasStylusLikePointer() },
                stylusPresent = recorded.bool("stylusPresent"),
            )
            assertEquals(TouchNavigationState.Pending, replay.controller.navigationState())
        } finally {
            replayed.recycle()
        }
    }

    private fun assertFixtureReplays(fixtureJson: String) {
        val fixture = Json.parseToJsonElement(fixtureJson).jsonObject
        assertEquals(1, fixture.int("schemaVersion"))

        fixture.array("streams").forEach { streamElement ->
            val stream = streamElement.jsonObject
            val replay = ReplayFixture()
            var navigationAccepted = false
            var releaseVelocity: Velocity? = null

            stream.array("events").forEach { eventElement ->
                val eventJson = eventElement.jsonObject
                val event = eventFrom(eventJson)
                val recordedStylusLike = eventJson.hasStylusLikePointer()
                try {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN,
                        MotionEvent.ACTION_POINTER_DOWN -> replay.controller.onNavigationPointersChanged(
                            event = event,
                            palmRejectionEnabled = true,
                            isSamsungSpenLike = { recordedStylusLike },
                            stylusPresent = eventJson.bool("stylusPresent"),
                        )

                        MotionEvent.ACTION_MOVE -> {
                            val result = replay.applyMove(event, eventJson.bool("stylusPresent"), recordedStylusLike)
                            navigationAccepted = navigationAccepted || result.startedDragging
                        }

                        MotionEvent.ACTION_UP,
                        MotionEvent.ACTION_POINTER_UP -> {
                            releaseVelocity = replay.controller.finishNavigation(
                                event = event,
                                palmRejectionEnabled = true,
                                isSamsungSpenLike = { recordedStylusLike },
                                stylusPresent = eventJson.bool("stylusPresent"),
                            )
                        }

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
                "BLOCK" -> {
                    assertFalse("stream=${stream.string("id")}", navigationAccepted)
                    assertNull("stream=${stream.string("id")} must not produce a fling", releaseVelocity)
                }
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
        val pointerIds = properties.map { it.id }
        val currentCoords = Array(pointers.size) { index -> pointerCoords(pointers[index].jsonObject) }
        val action = actionFor(event.string("action"), event.int("actionIndex"))
        val samples = event.array("history").map { historicalElement ->
            val historical = historicalElement.jsonObject
            ReplaySample(
                eventTime = replayEventTime(historical),
                coords = historicalPointerCoords(historical.array("pointers"), pointerIds),
            )
        } + ReplaySample(replayEventTime(event), currentCoords)
        val firstSample = samples.first()
        return MotionEvent.obtain(
            REPLAY_DOWN_TIME_MS,
            firstSample.eventTime,
            action,
            pointers.size,
            properties,
            firstSample.coords,
            0,
            0,
            1f,
            1f,
            event.int("deviceId"),
            0,
            event.int("source"),
            event.int("flags"),
        ).also { motionEvent ->
            samples.drop(1).forEach { sample ->
                motionEvent.addBatch(
                    sample.eventTime,
                    sample.coords,
                    0,
                )
            }
        }
    }

    private fun historicalPointerCoords(
        historicalPointers: JsonArray,
        pointerIds: List<Int>,
    ): Array<MotionEvent.PointerCoords> {
        val pointersById = historicalPointers.associate { pointerElement ->
            val pointer = pointerElement.jsonObject
            pointer.int("id") to pointer
        }
        return Array(pointerIds.size) { index -> pointerCoords(pointersById.getValue(pointerIds[index])) }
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

    private fun replayEventTime(event: JsonObject): Long = REPLAY_DOWN_TIME_MS + event.long("relativeEventTimeMs")

    private fun JsonObject.hasStylusLikePointer(): Boolean = array("pointers").any {
        it.jsonObject.bool("stylusLike")
    }

    private fun loadFixture(resource: String): String = requireNotNull(javaClass.getResourceAsStream(resource)) {
        "Missing replay fixture $resource"
    }.bufferedReader().use { it.readText() }

    private class ReplayFixture {
        private val strokeState = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null))
        val controller = TouchNavigationController(
            strokeState,
            TouchNavigationConfiguration(touchSlopPx = 8f),
        )
        private var viewport = PreciseViewportPosition(1f, 0.0, 0.0)

        fun applyMove(
            event: MotionEvent,
            stylusPresent: Boolean,
            recordedStylusLike: Boolean,
        ): TouchNavigationMoveResult =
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
                isSamsungSpenLike = { recordedStylusLike },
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

    private data class ReplaySample(
        val eventTime: Long,
        val coords: Array<MotionEvent.PointerCoords>,
    )

    private companion object {
        const val REPLAY_DOWN_TIME_MS = 10_000L
        const val HARDWARE_FIXTURE_RESOURCE = "/issue74/hardware-traces/sm-x730.json"
        const val SCHEMA_FIXTURE_RESOURCE = "/issue74/trace-replay/schema-fixture.json"
    }
}
