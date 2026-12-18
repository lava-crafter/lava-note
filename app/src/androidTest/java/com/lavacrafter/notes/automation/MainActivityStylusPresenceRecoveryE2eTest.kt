// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.app.Instrumentation
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * After hover, lasso, eraser or two-finger-only use, fingers must
 * still navigate. Each case ends with a finger gesture that must move the viewport.
 */
@LargeTest
class MainActivityStylusPresenceRecoveryE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) }
        }
    }

    /** Control: hover that ends over the canvas releases fingers. */
    @Test
    fun hoverExitOnCanvasThenFingerNavigates() {
        val harness = openCanvas("P10-HOVER-EXIT-CANVAS")
        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_MOVE, harness.center + Offset(6f, 4f))
        injectHover(MotionEvent.ACTION_HOVER_EXIT, harness.center + Offset(6f, 4f))
        assertFingerDragNavigates(harness)
    }

    /** Control at the palm test's zoom (1.0). */
    @Test
    fun hoverExitOnCanvasThenFingerNavigatesAtScale1() {
        val harness = openCanvas("P10-HOVER-EXIT-CANVAS-S1", scale = 1f)
        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_EXIT, harness.center + Offset(6f, 4f))
        assertFingerDragNavigates(harness)
    }

    /** The pen leaves hover range while over the toolbar, not over the canvas. */
    @Test
    fun hoverLeavingOverToolbarThenFingerNavigates() {
        val harness = openCanvas("P10-HOVER-EXIT-TOOLBAR")
        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_MOVE, harness.center + Offset(6f, 4f))
        injectHover(MotionEvent.ACTION_HOVER_MOVE, harness.toolbarCenter)
        injectHover(MotionEvent.ACTION_HOVER_EXIT, harness.toolbarCenter)
        assertFingerDragNavigates(harness)
    }

    /** Hover over the canvas, then the pen taps a toolbar button (tool switch while hovering). */
    @Test
    fun hoverThenStylusTapsToolbarThenFingerNavigates() {
        val harness = openCanvas("P10-HOVER-TOOL-SWITCH")
        val penButton = nodeCenter("canvas-action-highlighter")
        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_MOVE, penButton)
        injectStylusTap(penButton)
        injectHover(MotionEvent.ACTION_HOVER_ENTER, penButton)
        injectHover(MotionEvent.ACTION_HOVER_EXIT, penButton)
        assertFingerDragNavigates(harness)
    }

    /** Lasso stroke that starts outside every page is declined by the lasso handler. */
    @Test
    fun lassoStylusTapOffPageThenFingerNavigates() {
        val harness = openCanvas("P10-LASSO-OFF-PAGE")
        composeRule.onNodeWithTag("canvas-action-lasso").performScrollTo().performClick()
        composeRule.waitForIdle()
        injectStylusTap(harness.offPagePoint)
        assertFingerDragNavigates(harness)
    }

    /** Lasso stroke on the page (accepted path); control for the off-page case. */
    @Test
    fun lassoStylusStrokeOnPageThenFingerNavigates() {
        val harness = openCanvas("P10-LASSO-ON-PAGE")
        composeRule.onNodeWithTag("canvas-action-lasso").performScrollTo().performClick()
        composeRule.waitForIdle()
        injectStylusPath(
            listOf(
                harness.center + Offset(-80f, -60f),
                harness.center + Offset(80f, -60f),
                harness.center + Offset(80f, 60f),
                harness.center + Offset(-80f, -60f),
            ),
        )
        assertFingerDragNavigates(harness)
    }

    /** Eraser DOWN outside every page is declined by the dispatcher. */
    @Test
    fun eraserStylusTapOffPageThenFingerNavigates() {
        val harness = openCanvas("P10-ERASER-OFF-PAGE")
        composeRule.onNodeWithTag("canvas-action-eraser").performScrollTo().performClick()
        composeRule.waitForIdle()
        injectStylusTap(harness.offPagePoint)
        assertFingerDragNavigates(harness)
    }

    /** Two-finger-only mode: after hover, two fingers must still scroll. */
    @Test
    fun twoFingerModeAfterHoverTwoFingerDragNavigates() {
        val harness = openCanvas("P10-TWO-FINGER-HOVER")
        composeRule.onNodeWithTag("canvas-action-two-finger-scroll").performScrollTo().performClick()
        composeRule.waitForIdle()
        injectHover(MotionEvent.ACTION_HOVER_ENTER, harness.center)
        injectHover(MotionEvent.ACTION_HOVER_MOVE, harness.toolbarCenter)
        injectHover(MotionEvent.ACTION_HOVER_EXIT, harness.toolbarCenter)
        assertTwoFingerDragNavigates(harness)
    }

    /** Two-finger-only mode with lasso off page. */
    @Test
    fun twoFingerModeAfterLassoOffPageTwoFingerDragNavigates() {
        val harness = openCanvas("P10-TWO-FINGER-LASSO")
        composeRule.onNodeWithTag("canvas-action-two-finger-scroll").performScrollTo().performClick()
        composeRule.onNodeWithTag("canvas-action-lasso").performScrollTo().performClick()
        composeRule.waitForIdle()
        injectStylusTap(harness.offPagePoint)
        assertTwoFingerDragNavigates(harness)
    }

    private fun assertFingerDragNavigates(harness: Harness) {
        val before = settledScreenshot()
        injectSingleFingerDrag(harness.center, Offset(0f, -260f))
        assertContentMoved(harness, before)
    }

    private fun assertTwoFingerDragNavigates(harness: Harness) {
        val before = settledScreenshot()
        injectTwoFingerDrag(harness.center, Offset(0f, -260f))
        assertContentMoved(harness, before)
    }

    private fun settledScreenshot(): android.graphics.Bitmap {
        SystemClock.sleep(600L)
        composeRule.waitForIdle()
        return requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    }

    /**
     * The persisted viewport is not a reliable readback here (it stayed unchanged although the
     * navigation trace reached Dragging), so the canvas pixels below the toolbar are compared.
     */
    private fun assertContentMoved(harness: Harness, before: android.graphics.Bitmap) {
        SystemClock.sleep(1_200L)
        composeRule.waitForIdle()
        val after = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        var changed = 0
        var total = 0
        var y = harness.compareTop
        while (y < before.height - 20) {
            var x = 20
            while (x < before.width - 20) {
                total++
                if (kotlin.math.abs(luma(before.getPixel(x, y)) - luma(after.getPixel(x, y))) > 40) changed++
                x += 8
            }
            y += 8
        }
        val fraction = changed.toFloat() / total
        Log.i(TAG, "content changed fraction=$fraction ($changed/$total)")
        assertTrue("finger gesture did not move the canvas (changed=$fraction)", fraction > MOVED_FRACTION)
    }

    private fun luma(color: Int): Int =
        (android.graphics.Color.red(color) * 299 + android.graphics.Color.green(color) * 587 +
            android.graphics.Color.blue(color) * 114) / 1000

    private fun openCanvas(testId: String, scale: Float = BASELINE_SCALE): Harness {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Stylus presence E2E", pageCount = 4)
        fixture.seedStrokes(noteId, (0 until 30).map { row ->
            val y = 300f + row * 40f
            listOf(Offset(100f, y), Offset(500f, y + 15f), Offset(900f, y))
        }, width = 10f)
        // Zoomed out so the canvas shows space beside the page for off-page stylus taps.
        val baseline = CanvasViewportSnapshot(scale = scale, originX = 0.0, originY = 400.0)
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
        SystemClock.sleep(800L)
        val surfaceBounds = surface.fetchSemanticsNode().boundsInRoot
        val center = surfaceBounds.center.let(::screenPoint)
        val toolbar = nodeBounds("canvas-toolbar")
        val offPage = screenPoint(Offset(surfaceBounds.left + OFF_PAGE_INSET_PX, surfaceBounds.center.y))
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { shot ->
            val row = (0 until shot.width step 80).joinToString(",") { x -> luma(shot.getPixel(x, center.y.toInt())).toString() }
            Log.i(TAG, "layout $testId lumaRowAtCenter(step80)=$row")
        }
        Log.i(TAG, "harness $testId surface=$surfaceBounds toolbar=$toolbar offPage=$offPage")
        return Harness(fixture, noteId, baseline, center, screenPoint(toolbar.center), offPage, screenPoint(toolbar.bottomCenter).y.toInt() + 20)
    }

    private fun nodeBounds(tag: String): Rect =
        composeRule.onAllNodesWithTag(tag)[0].fetchSemanticsNode().boundsInRoot

    private fun nodeCenter(tag: String): Offset = screenPoint(nodeBounds(tag).center)

    private fun injectSingleFingerDrag(start: Offset, delta: Offset) {
        val injector = GestureInjector()
        injector.send(MotionEvent.ACTION_DOWN, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, start)))
        for (step in 1..10) {
            injector.send(
                MotionEvent.ACTION_MOVE,
                listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, start + delta * (step / 10f))),
            )
        }
        injector.send(MotionEvent.ACTION_MOVE, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, start + delta)), delayMillis = 120L)
        injector.send(MotionEvent.ACTION_UP, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, start + delta)))
        composeRule.waitForIdle()
    }

    private fun injectTwoFingerDrag(center: Offset, delta: Offset) {
        val injector = GestureInjector()
        val a = center + Offset(-60f, 0f)
        val b = center + Offset(60f, 0f)
        injector.send(MotionEvent.ACTION_DOWN, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a)))
        injector.send(
            MotionEvent.ACTION_POINTER_DOWN,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a), Pointer(1, MotionEvent.TOOL_TYPE_FINGER, b)),
            actionIndex = 1,
        )
        for (step in 1..10) {
            val d = delta * (step / 10f)
            injector.send(
                MotionEvent.ACTION_MOVE,
                listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a + d), Pointer(1, MotionEvent.TOOL_TYPE_FINGER, b + d)),
            )
        }
        injector.send(
            MotionEvent.ACTION_MOVE,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a + delta), Pointer(1, MotionEvent.TOOL_TYPE_FINGER, b + delta)),
            delayMillis = 120L,
        )
        injector.send(
            MotionEvent.ACTION_POINTER_UP,
            listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a + delta), Pointer(1, MotionEvent.TOOL_TYPE_FINGER, b + delta)),
            actionIndex = 1,
        )
        injector.send(MotionEvent.ACTION_UP, listOf(Pointer(0, MotionEvent.TOOL_TYPE_FINGER, a + delta)))
        composeRule.waitForIdle()
    }

    private fun injectStylusTap(point: Offset) {
        injectStylusPath(listOf(point, point + Offset(2f, 1f)))
    }

    private fun injectStylusPath(points: List<Offset>) {
        val injector = GestureInjector(source = InputDevice.SOURCE_STYLUS)
        points.forEachIndexed { index, point ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            injector.send(action, listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, point)))
        }
        composeRule.waitForIdle()
    }

    private fun injectHover(action: Int, point: Offset) {
        GestureInjector(source = InputDevice.SOURCE_STYLUS).send(
            action = action,
            pointers = listOf(Pointer(0, MotionEvent.TOOL_TYPE_STYLUS, point)),
            delayMillis = 16L,
            requireInjected = false,
        )
        composeRule.waitForIdle()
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
        val toolbarCenter: Offset,
        val offPagePoint: Offset,
        val compareTop: Int,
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
            delayMillis: Long = 16L,
            requireInjected: Boolean = true,
        ) {
            if (delayMillis > 0L) SystemClock.sleep(delayMillis)
            val isHover = action == MotionEvent.ACTION_HOVER_ENTER ||
                action == MotionEvent.ACTION_HOVER_MOVE ||
                action == MotionEvent.ACTION_HOVER_EXIT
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
                        isHover -> 0f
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
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(
                if (isHover) now else downTime,
                now,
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
                0,
            )
            try {
                val injected = instrumentation.uiAutomation.injectInputEvent(event, true)
                if (!injected) Log.w(TAG, "injectInputEvent rejected action=$action")
                if (requireInjected) assertTrue("inject rejected action=$action", injected)
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "P10StylusPresenceE2E"
        const val BASELINE_SCALE = 0.5f
        const val OFF_PAGE_INSET_PX = 40f
        const val MOVED_FRACTION = 0.01f
    }
}
