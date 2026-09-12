package com.lavacrafter.notes.automation

import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityPalmRejectionE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) }
        }
    }

    @Test
    fun normalSingleFingerDragAndPinchNavigate() {
        val harness = openCanvas("PALM-E2E-NORMAL")

        injectSingleFingerDrag(harness.center, Offset(0f, -220f))
        val afterDrag = awaitViewportChange(harness, harness.baseline) { current, previous ->
            kotlin.math.abs(current.originY - previous.originY) > VIEWPORT_EPSILON
        }
        assertNotEquals(harness.baseline.originY, afterDrag.originY, VIEWPORT_EPSILON)

        injectPinch(harness.center)
        val afterPinch = awaitViewportChange(harness, afterDrag) { current, previous ->
            current.scale > previous.scale + SCALE_EPSILON
        }
        assertTrue(afterPinch.scale > afterDrag.scale + SCALE_EPSILON)
    }

    @Test
    fun stylusHoverBlocksFingerAndNavigationRecoversAfterExit() {
        val harness = openCanvas("PALM-E2E-HOVER")

        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_MOVE, harness.center + Offset(4f, 2f))
        injectSingleFingerDrag(harness.center, Offset(0f, -220f))
        assertViewportRemains(harness, harness.baseline)

        injectHover(MotionEvent.ACTION_HOVER_EXIT, harness.center + Offset(4f, 2f))
        injectSingleFingerDrag(harness.center, Offset(0f, -220f))
        val recovered = awaitViewportChange(harness, harness.baseline) { current, previous ->
            kotlin.math.abs(current.originY - previous.originY) > VIEWPORT_EPSILON
        }
        assertNotEquals(harness.baseline.originY, recovered.originY, VIEWPORT_EPSILON)
    }

    @Test
    fun stylusContactAndStylusSourceFingerStayOnInkPath() {
        val harness = openCanvas("PALM-E2E-STYLUS")

        injectStylusStrokeWithFingerContact(harness.center)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching { harness.fixture.strokeCount(harness.noteId) }.getOrDefault(0) == 1
        }
        assertViewportRemains(harness, harness.baseline)

        injectPath(
            start = harness.center + Offset(-80f, 80f),
            end = harness.center + Offset(80f, 100f),
            toolType = MotionEvent.TOOL_TYPE_FINGER,
            source = InputDevice.SOURCE_STYLUS,
        )
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching { harness.fixture.strokeCount(harness.noteId) }.getOrDefault(0) == 2
        }
        assertEquals(2, harness.fixture.strokeCount(harness.noteId))
        assertViewportRemains(harness, harness.baseline)
    }

    @Test
    fun threeFingerAndCanceledPointerUpCannotContinueAsNavigation() {
        val harness = openCanvas("PALM-E2E-SUPPRESSION")

        injectThreeFingerSuppressedStream(harness.center)
        assertViewportRemains(harness, harness.baseline)

        injectCanceledPointerUpStream(harness.center)
        assertViewportRemains(harness, harness.baseline)
    }

    private fun openCanvas(testId: String): Harness {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Palm rejection E2E", pageCount = 4)
        val baseline = CanvasViewportSnapshot(scale = 1f, originX = 0.0, originY = 400.0)
        runBlocking {
            fixture.database.workspaceDao().upsertNoteLastSession(
                NoteLastSessionEntity(
                    noteId = noteId,
                    updatedAtUtcMillis = 1_700_000_000_000L,
                    stateBlob = WorkspaceSnapshotCodec.encodeTabViewState(
                        PaneDocumentViewState(branchInitialized = true, canvasViewport = baseline),
                    ),
                ),
            )
        }

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        composeRule.waitForIdle()
        val center = surface.fetchSemanticsNode().boundsInRoot.center.let(::screenPoint)
        return Harness(fixture, noteId, baseline, center)
    }

    private fun injectSingleFingerDrag(center: Offset, delta: Offset) {
        val injector = GestureInjector()
        injector.send(MotionEvent.ACTION_DOWN, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center)))
        // A continuous drag must include motion after the navigation confirmation frame.
        for (step in 1..10) {
            injector.send(
                MotionEvent.ACTION_MOVE,
                listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + delta * (step / 10f))),
            )
        }
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + delta)),
            delayMillis = 120L,
        )
        injector.send(
            MotionEvent.ACTION_UP,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + delta)),
        )
        composeRule.waitForIdle()
    }

    private fun injectPinch(center: Offset) {
        val injector = GestureInjector()
        injector.send(
            MotionEvent.ACTION_DOWN,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-50f, 0f))),
        )
        injector.send(
            MotionEvent.ACTION_POINTER_DOWN,
            listOf(
                Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-50f, 0f)),
                Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(50f, 0f)),
            ),
            actionIndex = 1,
        )
        for (step in 1..10) {
            val halfSpan = 50f + step * 6.5f
            injector.send(
                MotionEvent.ACTION_MOVE,
                listOf(
                    Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-halfSpan, 0f)),
                    Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(halfSpan, 0f)),
                ),
            )
        }
        injector.send(
            MotionEvent.ACTION_POINTER_UP,
            listOf(
                Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-115f, 0f)),
                Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(115f, 0f)),
            ),
            actionIndex = 1,
        )
        injector.send(
            MotionEvent.ACTION_UP,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-115f, 0f))),
        )
        composeRule.waitForIdle()
    }

    private fun injectStylusStrokeWithFingerContact(center: Offset) {
        val injector = GestureInjector()
        injector.send(
            MotionEvent.ACTION_DOWN,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center + Offset(-100f, -40f))),
        )
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center + Offset(-60f, -20f))),
        )
        injector.send(
            MotionEvent.ACTION_POINTER_DOWN,
            listOf(
                Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center + Offset(-60f, -20f)),
                Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(120f, 120f)),
            ),
            actionIndex = 1,
        )
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(
                Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center),
                Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(120f, -180f)),
            ),
        )
        injector.send(
            MotionEvent.ACTION_POINTER_UP,
            listOf(
                Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center),
                Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(120f, -180f)),
            ),
            actionIndex = 1,
        )
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center + Offset(60f, 20f))),
        )
        injector.send(
            MotionEvent.ACTION_UP,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, center + Offset(100f, 40f))),
        )
        composeRule.waitForIdle()
    }

    private fun injectPath(start: Offset, end: Offset, toolType: Int, source: Int) {
        val injector = GestureInjector(source = source)
        injector.send(MotionEvent.ACTION_DOWN, listOf(Pointer(0, toolType, start)))
        injector.send(MotionEvent.ACTION_MOVE, listOf(Pointer(0, toolType, (start + end) / 2f)))
        injector.send(MotionEvent.ACTION_UP, listOf(Pointer(0, toolType, end)))
        composeRule.waitForIdle()
    }

    private fun injectThreeFingerSuppressedStream(center: Offset) {
        val injector = GestureInjector()
        val first = Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-60f, 0f))
        val second = Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center)
        val third = Pointer(2, MotionEvent.TOOL_TYPE_FINGER, center + Offset(60f, 0f))
        injector.send(MotionEvent.ACTION_DOWN, listOf(first))
        injector.send(MotionEvent.ACTION_POINTER_DOWN, listOf(first, second), actionIndex = 1)
        injector.send(MotionEvent.ACTION_POINTER_DOWN, listOf(first, second, third), actionIndex = 2)
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(
                first.copy(position = first.position + Offset(0f, -160f)),
                second.copy(position = second.position + Offset(0f, -160f)),
                third.copy(position = third.position + Offset(0f, -160f)),
            ),
        )
        injector.send(MotionEvent.ACTION_POINTER_UP, listOf(first, second, third), actionIndex = 2)
        injector.send(MotionEvent.ACTION_POINTER_UP, listOf(first, second), actionIndex = 1)
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(first.copy(position = first.position + Offset(0f, -260f))),
        )
        injector.send(
            MotionEvent.ACTION_UP,
            listOf(first.copy(position = first.position + Offset(0f, -260f))),
        )
        composeRule.waitForIdle()
    }

    private fun injectCanceledPointerUpStream(center: Offset) {
        val injector = GestureInjector()
        val first = Pointer(0, MotionEvent.TOOL_TYPE_FINGER, center + Offset(-50f, 0f))
        val second = Pointer(1, MotionEvent.TOOL_TYPE_FINGER, center + Offset(50f, 0f))
        injector.send(MotionEvent.ACTION_DOWN, listOf(first))
        injector.send(MotionEvent.ACTION_POINTER_DOWN, listOf(first, second), actionIndex = 1)
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(
                first.copy(position = first.position + Offset(0f, -30f)),
                second.copy(position = second.position + Offset(0f, -30f)),
            ),
        )
        injector.send(
            MotionEvent.ACTION_POINTER_UP,
            listOf(
                first.copy(position = first.position + Offset(0f, -30f)),
                second.copy(position = second.position + Offset(0f, -30f)),
            ),
            actionIndex = 1,
            flags = MotionEvent.FLAG_CANCELED,
        )
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(first.copy(position = first.position + Offset(0f, -260f))),
        )
        injector.send(
            MotionEvent.ACTION_UP,
            listOf(first.copy(position = first.position + Offset(0f, -260f))),
        )
        composeRule.waitForIdle()
    }

    private fun injectHover(action: Int, point: Offset) {
        GestureInjector(source = InputDevice.SOURCE_STYLUS).send(
            action = action,
            pointers = listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, point)),
            delayMillis = 0L,
        )
        composeRule.waitForIdle()
    }

    private fun awaitViewportChange(
        harness: Harness,
        previous: CanvasViewportSnapshot,
        changed: (CanvasViewportSnapshot, CanvasViewportSnapshot) -> Boolean,
    ): CanvasViewportSnapshot {
        var current = previous
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            current = readViewport(harness) ?: current
            changed(current, previous)
        }
        return current
    }

    private fun assertViewportRemains(harness: Harness, expected: CanvasViewportSnapshot) {
        SystemClock.sleep(900L)
        composeRule.waitForIdle()
        val actual = requireNotNull(readViewport(harness))
        assertEquals(expected.scale, actual.scale, SCALE_EPSILON)
        assertEquals(expected.originX, actual.originX, VIEWPORT_EPSILON)
        assertEquals(expected.originY, actual.originY, VIEWPORT_EPSILON)
    }

    private fun readViewport(harness: Harness): CanvasViewportSnapshot? = runBlocking {
        harness.fixture.database.workspaceDao().getNoteLastSession(harness.noteId)
            ?.stateBlob
            ?.let(WorkspaceSnapshotCodec::decodeTabViewState)
            ?.canvasViewport
    }

    private fun screenPoint(pointInRoot: Offset): Offset {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return Offset(location[0] + pointInRoot.x, location[1] + pointInRoot.y)
    }

    private data class Harness(
        val fixture: DeviceTestFixture,
        val noteId: Long,
        val baseline: CanvasViewportSnapshot,
        val center: Offset,
    )

    private data class Pointer(val id: Int, val toolType: Int, val position: Offset)

    private class GestureInjector(
        private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation(),
        private val source: Int = InputDevice.SOURCE_TOUCHSCREEN,
    ) {
        private val downTime = SystemClock.uptimeMillis()

        fun send(
            action: Int,
            pointers: List<Pointer>,
            actionIndex: Int = 0,
            flags: Int = 0,
            delayMillis: Long = 16L,
        ) {
            if (delayMillis > 0L) SystemClock.sleep(delayMillis)
            val properties = Array(pointers.size) { index ->
                MotionEvent.PointerProperties().apply {
                    id = pointers[index].id
                    toolType = pointers[index].toolType
                }
            }
            val coordinates = Array(pointers.size) { index ->
                MotionEvent.PointerCoords().apply {
                    x = pointers[index].position.x
                    y = pointers[index].position.y
                    pressure = when {
                        action == MotionEvent.ACTION_HOVER_ENTER ||
                            action == MotionEvent.ACTION_HOVER_MOVE ||
                            action == MotionEvent.ACTION_HOVER_EXIT -> 0f
                        (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) &&
                            index == actionIndex -> 0f
                        else -> 0.7f
                    }
                    size = 0.1f
                }
            }
            val encodedAction = when (action) {
                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_POINTER_UP -> action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                else -> action
            }
            val event = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                encodedAction,
                pointers.size,
                properties,
                coordinates,
                0,
                0,
                1f,
                1f,
                0,
                0,
                source,
                flags,
            )
            try {
                val injected = instrumentation.uiAutomation.injectInputEvent(event, true)
                // Samsung's input dispatcher may synthesize HOVER_EXIT when a touchscreen
                // stream interrupts stylus hover. A later explicit exit is then rejected as
                // an inconsistent duplicate; the following navigation assertion still proves
                // that stylus presence was cleared and input recovered.
                if (action != MotionEvent.ACTION_HOVER_EXIT) assertTrue(injected)
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val SCALE_EPSILON = 0.01f
        const val VIEWPORT_EPSILON = 0.01
    }
}
