// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_PAGE_HEIGHT_PX
import com.lavacrafter.notes.ink.history.BaseHighInkHistoryRenderer
import com.lavacrafter.notes.ink.history.HistoryMutationKind
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Eraser edge cases on the real app:
 * - an eraser that leaves the page and comes back elsewhere does not erase along the line between;
 * - an undo in another pane during an erase brings back every stroke the gesture erased so far;
 * - an erase right after a zoom-out ends its removal transition once the view settles.
 */
@LargeTest
class MainActivityPr162ReviewE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var originalStylusOnly: Boolean? = null
    private val out: File by lazy {
        File(instrumentation.targetContext.getExternalFilesDir(null), "pr162-review/${TestRun.runId}").apply { mkdirs() }
    }

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    /** Down near page 1's bottom, out into page 2, along it, back into page 1 past the strokes, up. */
    @Test
    fun anEraserThatLeavesThePageDoesNotEraseAlongTheGapWhenItComesBack() {
        val fixture = setUp("PR162-R1-ERASER-OFF-PAGE", pageCount = 2)
        val bottom = DEFAULT_PAGE_HEIGHT_PX
        val xs = (0 until STROKES).map { 300f + it * 40f }
        fixture.seedStrokes(noteId, xs.map { x -> listOf(Offset(x, bottom - 70f), Offset(x, bottom - 40f), Offset(x, bottom - 15f)) },
            width = 3f)
        openNote()
        // Bring page 1's bottom edge to the middle of the screen with a finger pan.
        val target = screenOf(Offset(xs.first(), bottom))
        val screenHeight = screenshot().height
        injectFingerPan(Offset(target.x, screenHeight * 0.8f), Offset(0f, screenHeight * 0.5f - target.y))
        SystemClock.sleep(2_000L)
        val rowY = screenOf(Offset(xs.first(), bottom - 25f)).y.toInt()
        val before = inkRunsAt(screenshot(), rowY, xs)
        Log.i(TAG, "R1 before: row=$rowY runs=$before")
        assertEquals("all seeded strokes visible near page 1's bottom", STROKES, before)

        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performScrollTo().performClick()
        composeRule.waitForIdle()
        val pen = Pen()
        val y = bottom - 25f
        pen.send(MotionEvent.ACTION_DOWN, screenOf(Offset(xs.first() - 120f, y)))
        // Page 2 starts past the gap; 150 units down is outside page 1's input area at any zoom used here.
        pen.send(MotionEvent.ACTION_MOVE, screenOf(Offset(xs.first() - 120f, bottom + 150f)))
        pen.send(MotionEvent.ACTION_MOVE, screenOf(Offset(xs.last() + 120f, bottom + 150f)))
        pen.send(MotionEvent.ACTION_MOVE, screenOf(Offset(xs.last() + 120f, y)))
        pen.send(MotionEvent.ACTION_UP, screenOf(Offset(xs.last() + 120f, y)))
        composeRule.waitForIdle()
        SystemClock.sleep(1_500L)
        val shot = screenshot()
        save(shot, "r1-after.png")
        val after = inkRunsAt(shot, rowY, xs)
        Log.i(TAG, "R1 after: runs=$after")
        assertEquals("no stroke between the exit and re-entry points was erased", STROKES, after)
    }

    /** The pen erases in the top pane; while it is still down, the bottom pane takes focus and undoes. */
    @Test
    fun undoInTheOtherPaneDuringAnEraseRestoresEveryStrokeErasedSoFar() {
        val fixture = setUp("PR162-R2-TWO-PANE-UNDO", pageCount = 1)
        val xs = (0 until STROKES).map { 200f + it * 50f }
        fixture.seedStrokes(noteId, xs.map { x -> listOf(Offset(x, 120f), Offset(x, 200f), Offset(x, 280f)) }, width = 3f)
        openNote()
        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performScrollTo().performClick()
        composeRule.waitForIdle()

        val workspace = composeRule.runOnIdle {
            ViewModelProvider(composeRule.activity, (composeRule.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[
                WorkspaceViewModel::class.java]
        }
        val topPane = workspace.state.value.focusedPaneId
        val bottomPane = runBlocking { workspace.splitPaneWithNote(topPane, SplitDirection.Bottom, noteId) }
        assertNotNull("the note could not be opened in a second pane", bottomPane)
        composeRule.waitUntil(30_000L) { canvasViews().size == 2 }
        composeRule.runOnIdle { workspace.focusPane(topPane) }
        composeRule.waitUntil(15_000L) { workspace.state.value.focusedPaneId == topPane }
        SystemClock.sleep(2_000L)
        // Bring the strokes to the middle of the top pane with finger pans inside it.
        val (paneTop, paneHeight) = canvasViews()[0].let { view ->
            var bounds = 0 to 0
            instrumentation.runOnMainSync { bounds = IntArray(2).also(view::getLocationOnScreen)[1] to view.height }
            bounds
        }
        repeat(4) {
            val target = screenOf(Offset(xs.first(), 200f), pane = 0)
            val delta = (paneTop + paneHeight * 0.5f - target.y).coerceIn(-paneHeight * 0.35f, paneHeight * 0.35f)
            if (kotlin.math.abs(delta) < paneHeight * 0.1f) return@repeat
            val startY = paneTop + paneHeight * (if (delta > 0) 0.3f else 0.7f)
            injectFingerPan(Offset(target.x + 300f, startY), Offset(0f, delta))
            SystemClock.sleep(1_500L)
        }
        composeRule.waitUntil(15_000L) { workspace.state.value.focusedPaneId == topPane }
        val rowY = screenOf(Offset(xs.first(), 200f), pane = 0).y.toInt()
        Log.i(TAG, "R2 panes: top=$paneTop height=$paneHeight")
        val before = inkRunsAt(screenshot(), rowY, xs, pane = 0)
        Log.i(TAG, "R2 before: row=$rowY runs=$before")
        assertEquals("all seeded strokes visible in the top pane", STROKES, before)

        // One stroke per MOVE: the first hit opens the undo entry, the rest are buffered.
        val pen = Pen()
        pen.send(MotionEvent.ACTION_DOWN, screenOf(Offset(xs.first() - 25f, 200f), pane = 0))
        xs.forEach { x -> pen.send(MotionEvent.ACTION_MOVE, screenOf(Offset(x, 200f), pane = 0)) }
        SystemClock.sleep(300L)
        val erased = inkRunsAt(screenshot(), rowY, xs, pane = 0)
        Log.i(TAG, "R2 mid-gesture: runs=$erased")
        assertEquals("the pen erased every stroke before the undo", 0, erased)

        // The other pane undoes while the pen is still down. A semantics click, not a touch, so the pen stream is untouched.
        composeRule.runOnIdle { workspace.focusPane(checkNotNull(bottomPane)) }
        composeRule.waitUntil(15_000L) { workspace.state.value.focusedPaneId == bottomPane }
        composeRule.onNodeWithTag(AutomationTags.canvasActionUndo).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        SystemClock.sleep(1_000L)
        val restoredMidGesture = inkRunsAt(screenshot(), rowY, xs, pane = 0)
        pen.send(MotionEvent.ACTION_UP, screenOf(Offset(xs.last() + 25f, 200f), pane = 0))
        composeRule.waitForIdle()
        SystemClock.sleep(1_500L)
        val shot = screenshot()
        save(shot, "r2-after.png")
        val restored = inkRunsAt(shot, rowY, xs, pane = 0)
        val bottomRow = screenOf(Offset(xs.first(), 200f), pane = 1).y.toInt()
        val restoredBottom = inkRunsAt(shot, bottomRow, xs, pane = 1)
        Log.i(TAG, "R2 after undo: midGesture=$restoredMidGesture top=$restored bottom=$restoredBottom")
        assertEquals("the undo in the other pane restored every erased stroke (top pane)", STROKES, restored)
        assertEquals("the undo in the other pane restored every erased stroke (bottom pane)", STROKES, restoredBottom)
    }

    /** Pinch out, erase at once, let the view settle; the removal transition must end. Several rounds. */
    @Test
    fun aRemovalTransitionEndsAfterAZoomOutOnceTheViewSettles() {
        val fixture = setUp("PR162-R6-ERASE-AFTER-ZOOM-OUT", pageCount = 1)
        fixture.seedStrokes(noteId, (0 until 14).flatMap { row ->
            (0 until 10).map { col ->
                val x = 80f + col * 65f
                val y = 80f + row * 60f
                listOf(Offset(x, y), Offset(x + 25f, y + 20f), Offset(x + 50f, y))
            }
        }, width = 3f)
        openNote()
        composeRule.onNodeWithTag(AutomationTags.canvasActionEraser).performScrollTo().performClick()
        composeRule.waitForIdle()
        val shot = screenshot()
        val center = Offset(shot.width * 0.45f, shot.height * 0.55f)
        val results = mutableListOf<String>()
        // Zoom in and settle, so finer tiles are resident; then zoom out and erase right away. The record's JVM case
        // zooms out by 0.75; the larger step is the one first tried on the device.
        val zoomOuts = listOf(0.75f, 0.75f, 0.6f, 0.75f, 0.4f, 0.75f, 0.85f, 0.75f)
        zoomOuts.forEachIndexed { round, factor ->
            injectPinch(center, fromHalf = 150f, toHalf = 300f)
            SystemClock.sleep(3_000L)
            injectPinch(center, fromHalf = 300f, toHalf = 300f * factor)
            val pen = Pen()
            val start = Offset(center.x - 200f, center.y + (round - zoomOuts.size / 2) * 30f)
            pen.send(MotionEvent.ACTION_DOWN, start)
            for (i in 1..8) pen.send(MotionEvent.ACTION_MOVE, start + Offset(i * 50f, 0f))
            pen.send(MotionEvent.ACTION_UP, start + Offset(400f, 0f))
            composeRule.waitForIdle()
            // Settle, then one more frame so the coordinator acknowledges the settled draws.
            SystemClock.sleep(4_000L)
            instrumentation.runOnMainSync { historyViews().forEach(View::invalidate) }
            SystemClock.sleep(1_000L)
            val (kind, fallback) = transitionState()
            results += "round=$round zoomOut=$factor kind=$kind fallback=$fallback"
            Log.i(TAG, "R6 ${results.last()}")
        }
        save(screenshot(), "r6-after.png")
        File(out, "r6.txt").writeText(results.joinToString("\n"))
        assertTrue("every removal transition ended:\n${results.joinToString("\n")}",
            results.all { it.contains("kind=NONE") && it.endsWith("fallback=0") })
    }

    private var noteId = 0L

    private fun setUp(testId: String, pageCount: Int): DeviceTestFixture {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        noteId = fixture.seedMultiPageNote(TestRun.runId, testId, testId, pageCount = pageCount)
        return fixture
    }

    private fun openNote() {
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(2_000L)
    }

    private fun <T : View> views(root: View, type: Class<T>): List<T> = buildList {
        if (type.isInstance(root)) add(type.cast(root)!!)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(views(root.getChildAt(i), type))
    }

    /** Shown ink history views, top to bottom (one per pane showing a canvas). */
    private fun inkViews(): List<HistoryCanvasView> = historyViews()
        .filter { it.width > 0 && field(it, "historyRenderer") is BaseHighInkHistoryRenderer }
        .sortedBy { IntArray(2).also(it::getLocationOnScreen)[1] }

    private fun canvasViews(): List<HistoryCanvasView> {
        var result = emptyList<HistoryCanvasView>()
        instrumentation.runOnMainSync { result = inkViews() }
        return result
    }

    private fun historyViews(): List<HistoryCanvasView> =
        views(composeRule.activity.window.decorView, HistoryCanvasView::class.java).filter { it.isShown }

    private fun field(target: Any, name: String): Any? =
        generateSequence<Class<*>>(target.javaClass) { it.superclass }
            .firstNotNullOf { runCatching { it.getDeclaredField(name) }.getOrNull() }
            .apply { isAccessible = true }
            .get(target)

    /** Screen position of a document point in [pane]'s canvas, through the transform its ink history draws with. */
    private fun screenOf(document: Offset, pane: Int = 0): Offset {
        var result = Offset.Zero
        instrumentation.runOnMainSync {
            val view = inkViews()[pane]
            val transform = checkNotNull(view.snapshotRenderState()) { "the canvas has no render state yet" }.viewportTransform
            val location = IntArray(2).also(view::getLocationOnScreen)
            val screen = transform.documentToScreen(document)
            result = Offset(screen.x + location[0], screen.y + location[1])
        }
        return result
    }

    /** The shown ink history renderers: the transition kinds (NONE when all are settled) and fallback tiles in all. */
    private fun transitionState(): Pair<String, Int> {
        var result: Pair<String, Int>? = null
        instrumentation.runOnMainSync {
            val states = historyViews().mapNotNull { field(it, "historyRenderer") as? BaseHighInkHistoryRenderer }
                .map { it.mutationTransitionForTest() }
            check(states.isNotEmpty()) { "no ink history renderer is shown" }
            val kinds = states.map { it.first }.distinct()
            result = (if (kinds == listOf(HistoryMutationKind.NONE)) "NONE" else kinds.joinToString("+")) to states.sumOf { it.second.size }
        }
        return checkNotNull(result)
    }

    /** How many seeded strokes at [xs] (document) show ink on screen row [rowY] in [pane]. */
    private fun inkRunsAt(bitmap: Bitmap, rowY: Int, xs: List<Float>, pane: Int = 0): Int = xs.count { x ->
        val sx = screenOf(Offset(x, 0f), pane).x.toInt()
        (sx - 6..sx + 6).any { px -> px in 0 until bitmap.width && rowY in 0 until bitmap.height && luma(bitmap.getPixel(px, rowY)) < DARK }
    }

    private fun luma(color: Int): Int = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    private fun screenshot(): Bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())

    private fun save(bitmap: Bitmap, name: String) {
        FileOutputStream(File(out, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private inner class Pen {
        private val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, point: Offset) {
            SystemClock.sleep(16L)
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = point.x; y = point.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f
            })
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_STYLUS, 0)
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun injectFingerPan(start: Offset, delta: Offset) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, point: Offset) {
            SystemClock.sleep(16L)
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 0.7f; size = 0.1f })
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, start)
        for (i in 1..14) send(MotionEvent.ACTION_MOVE, start + delta * (i / 14f))
        // Hold still before lifting, so the pan ends without a fling.
        repeat(6) { send(MotionEvent.ACTION_MOVE, start + delta) }
        send(MotionEvent.ACTION_UP, start + delta)
        composeRule.waitForIdle()
    }

    private fun injectPinch(center: Offset, fromHalf: Float, toHalf: Float) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, half: Float, count: Int) {
            SystemClock.sleep(16L)
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = center.x + if (i == 0) -half else half; y = center.y; pressure = 0.7f; size = 0.1f } }
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, fromHalf, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fromHalf, 2)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, fromHalf + (toHalf - fromHalf) * i / 12f, 2)
        send(MotionEvent.ACTION_MOVE, toHalf, 2)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), toHalf, 2)
        send(MotionEvent.ACTION_UP, toHalf, 1)
    }

    private companion object {
        const val TAG = "PR162ReviewE2E"
        const val STROKES = 8
        const val DARK = 90
    }
}
