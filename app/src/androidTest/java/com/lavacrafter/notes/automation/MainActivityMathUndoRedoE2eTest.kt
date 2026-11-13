package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * C3-2: canvas Undo/Redo with the toolbar buttons for math placed on a note page. Adding a page
 * function (canvas math editor) and placing an embed (math page Embed selection) are undoable;
 * an embed's move, rotation, resize and deletion (lasso) undo and redo exactly, and the embed keeps
 * following its source's exact values. History belongs to the focused pane's note.
 */
@LargeTest
class MainActivityMathUndoRedoE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-undo")

    private fun MathE2eDriver.endSelection() {
        tapNode(compose.onNodeWithTag(AutomationTags.canvasActionPen))
        compose.waitUntil(5_000) { !selectionShown() }
    }

    @Test fun addingAPageFunctionUndoesAndRedoes() = with(driver) {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "MATH-C3-UNDO-01")
        val noteId = fixture.seedNote(TestRun.runId, "MATH-C3-UNDO-01", "Math undo function")
        val toolbar = showMathEditorOnToolbar()
        try {
            openNote(noteId)
            addFunctionWithCanvasEditor(CANVAS_FUNCTION)
            compose.waitUntil(30_000) { runCatching { savedCanvasMath(noteId).size == 1 }.getOrDefault(false) }
            val added = savedCanvasMath(noteId).single()
            waitCanvasCurveShown()

            undo()
            compose.waitUntil(15_000) { runCatching { savedCanvasMath(noteId).isEmpty() }.getOrDefault(false) }
            waitCanvasCurveShown(false)
            screenshot("1-undone.png")

            redo()
            compose.waitUntil(15_000) { runCatching { savedCanvasMath(noteId).singleOrNull()?.id == added.id }.getOrDefault(false) }
            assertEquals(added.function().rawInput, savedCanvasMath(noteId).single().function().rawInput)
            waitCanvasCurveShown()
            screenshot("2-redone.png")
        } finally {
            restoreToolbar(toolbar)
        }
    }

    @Test fun embedPlacementTransformsAndDeletionUndoAndRedo() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-UNDO-02", "Math undo embed", "1/3", "1/2")
        openNote(s.noteId)
        val placed = embedFromMathPage(fixture, s)
        fun embed() = fixture.mathWidgets(s.noteId).singleOrNull()
        fun waitEmbed(what: String, condition: (com.lavacrafter.notes.math.MathWidget?) -> Boolean) =
            try { compose.waitUntil(15_000) { runCatching { condition(embed()) }.getOrDefault(false) } }
            catch (e: Throwable) { throw AssertionError("$what: ${embed()?.let { "${it.bounds} rot=${it.rotationDegrees}" }}", e) }
        screenshot("1-placed.png")

        // Placing the embed is one undo step.
        undo()
        waitEmbed("placement undone") { it == null }
        redo()
        waitEmbed("placement redone") { it?.id == placed.id && it.bounds == placed.bounds }
        compose.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }

        // Move.
        lasso(canvasWidgetScreenBounds(placed.id))
        val centre = selectionHandle(SelectionHandle.MOVE)
        drag(listOf(centre, Offset(centre.x + 160f, centre.y + 90f)))
        waitEmbed("moved") { it!!.bounds.centerX() > placed.bounds.centerX() + 20f }
        val moved = embed()!!
        endSelection()
        undo()
        waitEmbed("move undone") { it!!.bounds == placed.bounds }
        redo()
        waitEmbed("move redone") { it!!.bounds == moved.bounds }

        // Rotate.
        lasso(canvasWidgetScreenBounds(placed.id))
        val handle = selectionHandle(SelectionHandle.ROTATE)
        val pivot = selectionHandle(SelectionHandle.MOVE)
        val radius = hypot(handle.x - pivot.x, handle.y - pivot.y)
        drag(listOf(handle, Offset(pivot.x + radius / sqrt(2f), pivot.y - radius / sqrt(2f))))
        waitEmbed("rotated") { abs(it!!.rotationDegrees) > 20f }
        val rotated = embed()!!
        endSelection()
        undo()
        waitEmbed("rotation undone") { abs(it!!.rotationDegrees) < 0.01f && it.bounds == moved.bounds }
        redo()
        waitEmbed("rotation redone") { abs(it!!.rotationDegrees - rotated.rotationDegrees) < 0.01f }
        undo()
        waitEmbed("rotation undone again") { abs(it!!.rotationDegrees) < 0.01f }

        // Resize from a corner.
        lasso(canvasWidgetScreenBounds(placed.id))
        val corner = selectionHandle(SelectionHandle.BOTTOM_RIGHT)
        drag(listOf(corner, Offset(corner.x + 120f, corner.y + 120f)))
        waitEmbed("resized") { it!!.bounds.width() > moved.bounds.width() + 10f }
        val resized = embed()!!
        endSelection()
        undo()
        waitEmbed("resize undone") { it!!.bounds == moved.bounds }
        redo()
        waitEmbed("resize redone") { it!!.bounds == resized.bounds }

        // Delete through the selection menu.
        lasso(canvasWidgetScreenBounds(placed.id))
        clickText(R.string.canvas_delete)
        waitEmbed("deleted") { it == null }
        undo()
        waitEmbed("deletion undone") { it?.id == placed.id && it.bounds == resized.bounds }
        redo()
        waitEmbed("deletion redone") { it == null }
        undo()
        waitEmbed("deletion undone again") { it?.id == placed.id }
        compose.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }
        screenshot("2-after-history.png")

        // History changed only placements: the source and its exact values are untouched.
        assertEquals("1/3", source(s).pointExact("x"))
        assertEquals("1/2", source(s).pointExact("y"))
        assertEquals(listOf(s.a.id), embed()!!.embedSourceWidgetIds)
    }

    @Test fun undoActsOnTheFocusedPanesNote() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-UNDO-03", "Math undo panes A", "1/3", "1/2")
        val other = fixture.seedNote(TestRun.runId, "MATH-C3-UNDO-03", "Math undo panes B")
        openNote(s.noteId)
        val placed = embedFromMathPage(fixture, s)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        val root = workspace.state.value.focusedPaneId
        val bottom = runBlocking { workspace.splitPaneWithNote(root, SplitDirection.Bottom, other) }
        assertNotNull(bottom)
        compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == bottom }
        waitCanvas()
        screenshot("panes.png")

        // The toolbar belongs to the bottom pane (note B, no history): A's embed stays.
        undo()
        android.os.SystemClock.sleep(1_500)
        compose.waitForIdle()
        assertEquals(placed.id, fixture.mathWidgets(s.noteId).singleOrNull()?.id)

        // With the top pane focused, Undo removes A's placement.
        compose.runOnIdle { workspace.focusPane(root) }
        compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == root }
        undo()
        compose.waitUntil(15_000) { runCatching { fixture.mathWidgets(s.noteId).isEmpty() }.getOrDefault(false) }
        assertTrue(fixture.mathWidgets(other).isEmpty())
        screenshot("panes-undone.png")
    }
}
