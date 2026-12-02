// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
            classification = 2,
            edgeFlags = MotionEvent.EDGE_TOP,
            buttonState = MotionEvent.BUTTON_PRIMARY,
            metaState = 1,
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
                    touchMinor = 2f,
                    toolMajor = 4f,
                    toolMinor = 3f,
                    size = 0.1f,
                    pressure = 0.5f,
                    orientation = 0.25f,
                    stylusLike = true,
                ),
            ),
            history = listOf(
                PalmInputDiagnostics.HistoricalTrace(
                    relativeEventTimeMs = 8L,
                    pointers = listOf(
                        PalmInputDiagnostics.HistoricalPointerTrace(
                            id = 7,
                            x = 8f,
                            y = 16f,
                            touchMajor = 2.5f,
                            touchMinor = 1.5f,
                            toolMajor = 3.5f,
                            toolMinor = 2.5f,
                            size = 0.2f,
                            pressure = 0.4f,
                            orientation = 0.125f,
                        ),
                    ),
                ),
            ),
            stylusPresent = true,
            navigationStateBefore = TouchNavigationState.Pending.name,
        ).toJson(TouchNavigationState.Suppressed.name)

        val trace = Json.parseToJsonElement(payload).jsonObject

        assertEquals(2, trace.int("schemaVersion"))
        assertEquals("SM-X730", trace.string("deviceName"))
        assertEquals(16L, trace.long("relativeEventTimeMs"))
        assertEquals(2, trace.int("classification"))
        assertEquals(MotionEvent.EDGE_TOP, trace.int("edgeFlags"))
        assertEquals(MotionEvent.BUTTON_PRIMARY, trace.int("buttonState"))
        assertEquals(1, trace.int("metaState"))
        assertEquals(2f, trace.array("pointers").first().jsonObject.float("touchMinor"))
        assertEquals(3f, trace.array("pointers").first().jsonObject.float("toolMinor"))
        assertEquals(0.25f, trace.array("pointers").first().jsonObject.float("orientation"))
        assertTrue(trace.bool("stylusPresent"))
        assertEquals("Pending", trace.string("navigationStateBefore"))
        assertEquals("Suppressed", trace.string("navigationStateAfter"))
        assertEquals(8L, trace.array("history").first().jsonObject.long("relativeEventTimeMs"))
        val historicalPointer = trace.array("history").first().jsonObject.array("pointers").first().jsonObject
        assertEquals(2.5f, historicalPointer.float("touchMajor"))
        assertEquals(1.5f, historicalPointer.float("touchMinor"))
        assertEquals(3.5f, historicalPointer.float("toolMajor"))
        assertEquals(2.5f, historicalPointer.float("toolMinor"))
        assertEquals(0.2f, historicalPointer.float("size"))
        assertEquals(0.4f, historicalPointer.float("pressure"))
        assertEquals(0.125f, historicalPointer.float("orientation"))
    }

    @Test
    fun nonFiniteGeometryIsSerializedAsJsonNull() {
        val payload = PalmInputDiagnostics.EventTrace(
            streamId = "nonfinite",
            relativeEventTimeMs = 0L,
            action = "DOWN",
            classification = null,
            edgeFlags = 0,
            buttonState = 0,
            metaState = 0,
            flags = 0,
            source = InputDevice.SOURCE_TOUCHSCREEN,
            deviceId = 1,
            deviceName = null,
            actionIndex = 0,
            pointerCount = 1,
            pointers = listOf(
                PalmInputDiagnostics.PointerTrace(
                    id = 0,
                    toolType = MotionEvent.TOOL_TYPE_FINGER,
                    x = Float.NaN,
                    y = Float.POSITIVE_INFINITY,
                    touchMajor = 0f,
                    touchMinor = 0f,
                    toolMajor = 0f,
                    toolMinor = 0f,
                    size = 0f,
                    pressure = 0f,
                    orientation = Float.NEGATIVE_INFINITY,
                    stylusLike = false,
                ),
            ),
            history = emptyList(),
            stylusPresent = false,
            navigationStateBefore = TouchNavigationState.Idle.name,
        ).toJson(TouchNavigationState.Idle.name)

        val pointer = Json.parseToJsonElement(payload).jsonObject.array("pointers").first().jsonObject

        assertEquals(JsonNull, pointer["x"])
        assertEquals(JsonNull, pointer["y"])
        assertEquals(JsonNull, pointer["orientation"])
    }

    @Test
    fun unsupportedTouchscreenRangeIsNullWhileSupportedZeroRangeIsAnObject() {
        val trace = PalmInputDiagnostics.TouchscreenRangesTrace(
            deviceId = 42,
            deviceName = "fixture",
            ranges = linkedMapOf(
                "touchMajor" to PalmInputDiagnostics.TouchscreenMotionRangeTrace(
                    axis = MotionEvent.AXIS_TOUCH_MAJOR,
                    source = InputDevice.SOURCE_TOUCHSCREEN,
                    min = 0f,
                    max = 0f,
                    flat = 0f,
                    fuzz = 0f,
                    resolution = 0f,
                ),
                "touchMinor" to null,
            ),
        ).toJson()

        val ranges = Json.parseToJsonElement(trace).jsonObject["ranges"]!!.jsonObject

        assertEquals(0f, ranges["touchMajor"]!!.jsonObject.float("min"))
        assertEquals(0f, ranges["touchMajor"]!!.jsonObject.float("max"))
        assertEquals(JsonNull, ranges["touchMinor"])
    }

    @Test
    fun schemaFixtureParsesAndReplaysToItsGroundTruth() {
        // The schema fixture uses deliberately compressed timestamps; timing behavior is
        // covered by the unmodified hardware capture and navigation intent tests.
        assertFixtureReplays(loadFixture(SCHEMA_FIXTURE_RESOURCE), palmConfirmationTimeMs = 0L)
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
    fun compareConfirmationWindowsOnUnmodifiedSamsungCapture() {
        assumeTrue(javaClass.getResource(HARDWARE_FIXTURE_RESOURCE) != null)
        val fixture = Json.parseToJsonElement(loadFixture(HARDWARE_FIXTURE_RESOURCE)).jsonObject
        val streams = fixture.array("streams").map { it.jsonObject }
        for (window in listOf(0L, 8L, 16L, 24L, 32L, 40L, 48L)) {
            val results = streams.map { replayStream(it, window) }
            val allow = results.filter { it.label.startsWith("ALLOW") }
            val blocked = results.filter { it.label == "BLOCK" }
            println("WINDOW windowMs=$window allowed=${allow.count { it.finalViewport != it.initialViewport }}/${allow.size} " +
                "blockedActivated=${blocked.filter { it.everDragged }.map { it.id }} " +
                "blockedMoved=${blocked.filter { it.firstViewportChangeTimeMs != null }.map { it.id }} " +
                "firstVisibleMs=${allow.map { it.id to it.firstViewportChangeTimeMs }}")
            assertTrue("$window ms must retain intentional navigation", allow.all { it.finalViewport != it.initialViewport })
            if (window >= 48L) {
                assertTrue("$window ms must avoid visible palm movement", blocked.all {
                    it.firstViewportChangeTimeMs == null &&
                        (it.everSuppressed || it.transactionRolledBack) && !it.flingStarted
                })
            }
        }
    }

    @Test
    fun hardwareStream23IsSuppressedBeforeNavigationAndCannotFling() {
        assumeTrue(
            "SM-X730 hardware fixture is absent; collect it with tools/device-test/issue74_trace.py",
            javaClass.getResource(HARDWARE_FIXTURE_RESOURCE) != null,
        )
        val fixture = Json.parseToJsonElement(loadFixture(HARDWARE_FIXTURE_RESOURCE)).jsonObject
        val stream = fixture.array("streams").map { it.jsonObject }.firstOrNull {
            it.string("id") == "23"
        }
        assumeTrue("SM-X730 fixture has no stream 23 regression", stream != null)
        assertEquals("BLOCK", requireNotNull(stream).string("label"))
        assertEquals("palm", requireNotNull(stream).string("subtype"))

        val replay = replayStream(requireNotNull(stream))

        assertEquals("BLOCK", replay.label)
        assertFalse("stream=23 must not activate before suppression", replay.everDragged)
        assertTrue("stream=23 must be suppressed", replay.everSuppressed)
        assertTrue("stream=23 must roll back its accepted candidate", replay.transactionRolledBack)
        assertEquals("stream=23 must roll back exactly", replay.initialViewport, replay.finalViewport)
        assertFalse("stream=23 must not revive after suppression", replay.revivedAfterSuppression)
        assertFalse("stream=23 must not start a fling", replay.flingStarted)
        assertNull("stream=23 must not return a release fling", replay.releaseVelocity)
        assertEquals(TouchNavigationState.Idle, replay.finalState)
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
    fun v2EventReconstructionPreservesMetadataAndHistoricalGeometry() {
        val recorded = Json.parseToJsonElement(
            PalmInputDiagnostics.EventTrace(
                streamId = "v2-history",
                relativeEventTimeMs = 16L,
                action = "MOVE",
                classification = 1,
                edgeFlags = MotionEvent.EDGE_LEFT,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                metaState = 2,
                flags = MotionEvent.FLAG_CANCELED,
                source = InputDevice.SOURCE_TOUCHSCREEN,
                deviceId = 1,
                deviceName = "fixture",
                actionIndex = 0,
                pointerCount = 1,
                pointers = listOf(
                    PalmInputDiagnostics.PointerTrace(
                        id = 4,
                        toolType = MotionEvent.TOOL_TYPE_FINGER,
                        x = 40f,
                        y = 140f,
                        touchMajor = 3f,
                        touchMinor = 2f,
                        toolMajor = 4f,
                        toolMinor = 3f,
                        size = 0.1f,
                        pressure = 0.5f,
                        orientation = 0.4f,
                        stylusLike = false,
                    ),
                ),
                history = listOf(
                    PalmInputDiagnostics.HistoricalTrace(
                        relativeEventTimeMs = 8L,
                        pointers = listOf(
                            PalmInputDiagnostics.HistoricalPointerTrace(
                                id = 4,
                                x = 20f,
                                y = 120f,
                                touchMajor = 1f,
                                touchMinor = 0.5f,
                                toolMajor = 2f,
                                toolMinor = 1.5f,
                                size = 0.2f,
                                pressure = 0.25f,
                                orientation = 0.1f,
                            ),
                        ),
                    ),
                ),
                stylusPresent = false,
                navigationStateBefore = TouchNavigationState.Pending.name,
            ).toJson(TouchNavigationState.Pending.name),
        ).jsonObject

        val replayed = eventFrom(recorded)
        try {
            assertEquals(MotionEvent.EDGE_LEFT, replayed.edgeFlags)
            assertEquals(MotionEvent.BUTTON_SECONDARY, replayed.buttonState)
            assertEquals(2, replayed.metaState)
            assertEquals(2f, replayed.getTouchMinor(0), 0f)
            assertEquals(3f, replayed.getToolMinor(0), 0f)
            assertEquals(0.4f, replayed.getOrientation(0), 0f)
            assertEquals(0.5f, replayed.getHistoricalTouchMinor(0, 0), 0f)
            assertEquals(1.5f, replayed.getHistoricalToolMinor(0, 0), 0f)
            assertEquals(0.1f, replayed.getHistoricalOrientation(0, 0), 0f)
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

    private fun assertFixtureReplays(fixtureJson: String, palmConfirmationTimeMs: Long = 48L) {
        val fixture = Json.parseToJsonElement(fixtureJson).jsonObject
        assertTrue(fixture.int("schemaVersion") == 1 || fixture.int("schemaVersion") == 2)

        val failures = mutableListOf<String>()
        fixture.array("streams").forEach { streamElement ->
            val stream = streamElement.jsonObject
            try {
                val replay = replayStream(stream, palmConfirmationTimeMs)
                println(validateReplay(replay, failures))
            } catch (failure: Throwable) {
                val reason = "${failure::class.simpleName}: ${failure.message ?: "no message"}"
                    .replace(Regex("\\s+"), " ")
                val report = "stream=${stream.stringOrNull("id") ?: "<missing>"} " +
                    "label=${stream.stringOrNull("label") ?: "<missing>"} " +
                    "subtype=${stream.stringOrNull("subtype")} outcome=FAILURE " +
                    "classification=replay-error finalOutcomeFacts=unavailable reason=$reason"
                println(report)
                failures += report
            }
        }

        assertTrue(failures.joinToString(separator = "\n"), failures.isEmpty())
    }

    private fun replayStream(stream: JsonObject, palmConfirmationTimeMs: Long = 48L): ReplayResult {
        val replay = ReplayFixture(palmConfirmationTimeMs)
        var releaseVelocity: Velocity? = null
        var flingStarted = false
        val events = stream.array("events").map { it.jsonObject }
        val recordedStylusPresent = events.any { it.bool("stylusPresent") }
        val maxRecordedPointerCount = events.maxOfOrNull { it.int("pointerCount") } ?: 0
        val terminalAndroidCancellationFlag = events.lastOrNull()?.let { event ->
            (event.int("flags") and MotionEvent.FLAG_CANCELED) != 0
        } ?: false

        events.forEach { eventJson ->
            val event = eventFrom(eventJson)
            val recordedStylusLike = eventJson.hasStylusLikePointer()
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN,
                    MotionEvent.ACTION_POINTER_DOWN -> replay.onNavigationPointersChanged(
                        event = event,
                        palmRejectionEnabled = true,
                        isSamsungSpenLike = { recordedStylusLike },
                        stylusPresent = eventJson.bool("stylusPresent"),
                    )

                    MotionEvent.ACTION_MOVE -> replay.applyMove(
                        event = event,
                        stylusPresent = eventJson.bool("stylusPresent"),
                        recordedStylusLike = recordedStylusLike,
                    )

                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_POINTER_UP -> {
                        releaseVelocity = replay.finishNavigation(
                            event = event,
                            palmRejectionEnabled = true,
                            isSamsungSpenLike = { recordedStylusLike },
                            stylusPresent = eventJson.bool("stylusPresent"),
                        )
                        flingStarted = flingStarted || releaseVelocity != null
                    }

                    MotionEvent.ACTION_CANCEL -> replay.cancelTouchNavigation()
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

        return ReplayResult(
            id = stream.string("id"),
            label = stream.string("label"),
            subtype = stream.stringOrNull("subtype"),
            everDragged = replay.everDragged,
            everSuppressed = replay.everSuppressed,
            initialViewport = replay.initialViewport,
            finalViewport = replay.finalViewport,
            flingStarted = flingStarted,
            releaseVelocity = releaseVelocity,
            finalState = replay.controller.navigationState(),
            revivedAfterSuppression = replay.revivedAfterSuppression,
            transactionCommitted = replay.transactionCommitted,
            transactionRolledBack = replay.transactionRolledBack,
            recordedStylusPresent = recordedStylusPresent,
            terminalAndroidCancellationFlag = terminalAndroidCancellationFlag,
            maxRecordedPointerCount = maxRecordedPointerCount,
            firstViewportChangeTimeMs = replay.firstViewportChangeTimeMs,
        )
    }

    private fun validateReplay(
        replay: ReplayResult,
        failures: MutableList<String>,
    ): String {
        val streamFailures = mutableListOf<String>()

        fun requireFact(condition: Boolean, detail: String) {
            if (!condition) streamFailures += detail
        }

        requireFact(
            replay.finalState == TouchNavigationState.Idle,
            "final navigation state must be Idle",
        )
        val classification = when (replay.label) {
            "ALLOW_SINGLE", "ALLOW_PINCH" -> {
                requireFact(replay.everDragged, "allow stream never activated navigation")
                requireFact(
                    replay.finalViewport != replay.initialViewport,
                    "allow stream did not change the final viewport",
                )
                requireFact(replay.transactionCommitted, "accepted terminal stream was not committed")
                requireFact(!replay.transactionRolledBack, "accepted stream rolled back")
                "accepted"
            }

            "BLOCK" -> {
                requireFact(
                    replay.everSuppressed || replay.transactionRolledBack,
                    "blocked contact was neither suppressed nor rejected at pointer admission",
                )
                requireFact(replay.firstViewportChangeTimeMs == null, "blocked stream moved the viewport before suppression")
                requireFact(replay.finalViewport == replay.initialViewport, "blocked stream changed the viewport")
                requireFact(!replay.flingStarted && replay.releaseVelocity == null, "blocked stream produced a fling")
                requireFact(!replay.revivedAfterSuppression, "blocked stream revived after suppression")
                "rejected-before-viewport-movement"
            }

            else -> {
                streamFailures += "unexpected trace label"
                "invalid-label"
            }
        }

        streamFailures.forEach { detail ->
            failures += "${replay.summary()}: $detail"
        }

        val outcome = when {
            streamFailures.isNotEmpty() -> "FAILURE"
            else -> "PASS"
        }
        return replay.outcomeLine(outcome, classification, streamFailures)
    }

    private data class ReplayResult(
        val id: String,
        val label: String,
        val subtype: String?,
        val everDragged: Boolean,
        val everSuppressed: Boolean,
        val initialViewport: PreciseViewportPosition,
        val finalViewport: PreciseViewportPosition,
        val flingStarted: Boolean,
        val releaseVelocity: Velocity?,
        val finalState: TouchNavigationState,
        val revivedAfterSuppression: Boolean,
        val transactionCommitted: Boolean,
        val transactionRolledBack: Boolean,
        val recordedStylusPresent: Boolean,
        val terminalAndroidCancellationFlag: Boolean,
        val maxRecordedPointerCount: Int,
        val firstViewportChangeTimeMs: Long?,
    ) {
        fun summary(): String =
            "stream=$id label=$label subtype=$subtype everDragged=$everDragged everSuppressed=$everSuppressed " +
                "initialViewport=$initialViewport finalViewport=$finalViewport " +
                "flingStarted=$flingStarted releaseVelocity=$releaseVelocity finalState=$finalState " +
                "revivedAfterSuppression=$revivedAfterSuppression " +
                "transactionCommitted=$transactionCommitted transactionRolledBack=$transactionRolledBack " +
                "recordedStylusPresent=$recordedStylusPresent " +
                "terminalAndroidCancellationFlag=$terminalAndroidCancellationFlag " +
                "maxRecordedPointerCount=$maxRecordedPointerCount"

        fun outcomeLine(outcome: String, classification: String, reasons: List<String>): String =
            summary() + " outcome=$outcome classification=$classification" +
                reasons.takeIf { it.isNotEmpty() }?.let { " reason=${it.joinToString("; ")}" }.orEmpty()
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
            event.intOrZero("metaState"),
            event.intOrZero("buttonState"),
            1f,
            1f,
            event.int("deviceId"),
            event.intOrZero("edgeFlags"),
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
        x = pointer.requiredFloat("x")
        y = pointer.requiredFloat("y")
        pointer.floatOrNull("touchMajor")?.let { touchMajor = it }
        pointer.floatOrNull("touchMinor")?.let { touchMinor = it }
        pointer.floatOrNull("toolMajor")?.let { toolMajor = it }
        pointer.floatOrNull("toolMinor")?.let { toolMinor = it }
        pointer.floatOrNull("size")?.let { size = it }
        pointer.floatOrNull("pressure")?.let { pressure = it }
        pointer.floatOrNull("orientation")?.let { orientation = it }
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

    private class ReplayFixture(palmConfirmationTimeMs: Long = 32L) {
        private val strokeState = StrokeInputState(CanvasUiState(initialSavedCanvasPageHeight = null))
        val controller = TouchNavigationController(
            strokeState,
            TouchNavigationConfiguration(touchSlopPx = 8f, palmConfirmationTimeMs = palmConfirmationTimeMs),
        )
        private var viewport = INITIAL_VIEWPORT
        private var speculativeViewportCheckpoint: PreciseViewportPosition? = null
        private var _everDragged = false
        private var _everSuppressed = false
        private var _revivedAfterSuppression = false
        private var _transactionCommitted = false
        private var _transactionRolledBack = false
        var firstViewportChangeTimeMs: Long? = null
            private set

        val initialViewport: PreciseViewportPosition = viewport
        val finalViewport: PreciseViewportPosition get() = viewport
        val everDragged: Boolean get() = _everDragged
        val everSuppressed: Boolean get() = _everSuppressed
        val revivedAfterSuppression: Boolean get() = _revivedAfterSuppression
        val transactionCommitted: Boolean get() = _transactionCommitted
        val transactionRolledBack: Boolean get() = _transactionRolledBack

        fun onNavigationPointersChanged(
            event: MotionEvent,
            palmRejectionEnabled: Boolean,
            isSamsungSpenLike: (MotionEvent) -> Boolean,
            stylusPresent: Boolean,
        ) {
            val hadPendingAdmission = controller.hasPendingContactAdmission()
            val stateBefore = controller.navigationState()
            controller.onNavigationPointersChanged(
                event = event,
                palmRejectionEnabled = palmRejectionEnabled,
                isSamsungSpenLike = isSamsungSpenLike,
                stylusPresent = stylusPresent,
            )
            observe(stateBefore, viewport)
            if (!hadPendingAdmission && controller.hasPendingContactAdmission()) {
                beginSpeculativeViewportTransaction()
            }
        }

        fun applyMove(
            event: MotionEvent,
            stylusPresent: Boolean,
            recordedStylusLike: Boolean,
        ): TouchNavigationMoveResult {
            val stateBefore = controller.navigationState()
            val viewportBefore = viewport
            val result = controller.applyTouchNavigationGesture(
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
            observe(stateBefore, viewportBefore, result)
            if (result.acceptedPendingInput) commitSpeculativeViewportTransaction()
            if (result.rejectedPendingInput) rollbackSpeculativeViewportTransaction()
            if (viewport != viewportBefore && firstViewportChangeTimeMs == null) {
                firstViewportChangeTimeMs = event.eventTime - event.downTime
            }
            return result
        }

        fun finishNavigation(
            event: MotionEvent,
            palmRejectionEnabled: Boolean,
            isSamsungSpenLike: (MotionEvent) -> Boolean,
            stylusPresent: Boolean,
        ): Velocity? {
            val stateBefore = controller.navigationState()
            val viewportBefore = viewport
            val releaseVelocity = controller.finishNavigation(
                event = event,
                palmRejectionEnabled = palmRejectionEnabled,
                isSamsungSpenLike = isSamsungSpenLike,
                stylusPresent = stylusPresent,
            )
            observe(stateBefore, viewportBefore)
            if (controller.latestFinishRejectedPendingInput()) rollbackSpeculativeViewportTransaction()
            if (controller.latestFinishAcceptedPendingInput()) commitSpeculativeViewportTransaction()
            return releaseVelocity
        }

        fun cancelTouchNavigation() {
            val stateBefore = controller.navigationState()
            val viewportBefore = viewport
            controller.cancelTouchNavigation()
            observe(stateBefore, viewportBefore)
            rollbackSpeculativeViewportTransaction()
        }

        private fun beginSpeculativeViewportTransaction() {
            if (speculativeViewportCheckpoint == null) {
                speculativeViewportCheckpoint = viewport
            }
        }

        private fun commitSpeculativeViewportTransaction() {
            if (speculativeViewportCheckpoint != null) {
                _transactionCommitted = true
            }
            speculativeViewportCheckpoint = null
        }

        private fun rollbackSpeculativeViewportTransaction() {
            val checkpoint = speculativeViewportCheckpoint ?: return
            speculativeViewportCheckpoint = null
            viewport = checkpoint
            _transactionRolledBack = true
        }

        private fun observe(
            stateBefore: TouchNavigationState,
            viewportBefore: PreciseViewportPosition,
            result: TouchNavigationMoveResult? = null,
        ) {
            val stateAfter = controller.navigationState()
            _everDragged = _everDragged ||
                stateBefore == TouchNavigationState.Dragging ||
                stateAfter == TouchNavigationState.Dragging ||
                result?.startedDragging == true
            _everSuppressed = _everSuppressed ||
                stateBefore == TouchNavigationState.Suppressed ||
                stateAfter == TouchNavigationState.Suppressed
            if (stateBefore == TouchNavigationState.Suppressed &&
                (stateAfter == TouchNavigationState.Dragging || viewport != viewportBefore)
            ) {
                _revivedAfterSuppression = true
            }
        }
    }

    private fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int
    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.float(key: String): Float = getValue(key).jsonPrimitive.float
    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.requiredFloat(key: String): Float =
        get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.float
            ?: error("Missing finite replay coordinate $key")
    private fun JsonObject.floatOrNull(key: String): Float? =
        get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.float
    private fun JsonObject.intOrZero(key: String): Int = get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.int ?: 0
    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private data class ReplaySample(
        val eventTime: Long,
        val coords: Array<MotionEvent.PointerCoords>,
    )

    private companion object {
        const val REPLAY_DOWN_TIME_MS = 10_000L
        const val HARDWARE_FIXTURE_RESOURCE = "/issue74/hardware-traces/sm-x730.json"
        const val SCHEMA_FIXTURE_RESOURCE = "/issue74/trace-replay/schema-fixture.json"
        val INITIAL_VIEWPORT = PreciseViewportPosition(1f, 0.0, 0.0)
    }
}
