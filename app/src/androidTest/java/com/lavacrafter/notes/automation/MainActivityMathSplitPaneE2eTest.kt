package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.PureGeometryOnly
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.exactDisplayText
import com.lavacrafter.notes.math.exactValue
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * C3-1: two panes of one note. The top pane shows the canvas with an embed (made through the math
 * page's Embed selection); the bottom pane opens the same note's math page and edits the embed's
 * source. The top pane's embed redraws with the edited source and keeps its frame.
 */
@LargeTest
class MainActivityMathSplitPaneE2eTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val driver by lazy { MathE2eDriver(compose, "math-c3-split") }
    private val context get() = driver.context

    @Before fun keepScreenOn() = driver.keepScreenOn()

    private fun GeoObject.text(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.exactDisplayText()

    private fun crop(bitmap: Bitmap, bounds: RectF): Bitmap = Bitmap.createBitmap(bitmap,
        bounds.left.toInt().coerceAtLeast(0), bounds.top.toInt().coerceAtLeast(0),
        bounds.width().toInt().coerceAtMost(bitmap.width - bounds.left.toInt().coerceAtLeast(0)),
        bounds.height().toInt().coerceAtMost(bitmap.height - bounds.top.toInt().coerceAtLeast(0)))

    @Test fun editingTheSourceInOnePaneRedrawsTheEmbedInTheOther() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-C3-SPLIT-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math split panes")
        val repository = NoteContentRepository(context, StrokeManager())
        val raws = listOf("1/3", "1/2")
        val calculations = runBlocking { MathInputClient(context).evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, c) -> raw to MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        val a = normalizeMathWorkspaceWidget(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(typed.getValue("1/3").projection, typed.getValue("1/2").projection), label = "A",
            scalarInputs = mapOf("pointX" to typed.getValue("1/3"), "pointY" to typed.getValue("1/2"))), emptyList(),
            solver = PureGeometryOnly).single()).copy(id = 1, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId,
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(a)) }
        fun source(): Map<Long, MathWidget> = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }.associateBy { it.id }

        // An embed through the production path, in the single pane.
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        compose.waitUntil(30_000) { runCatching { source().getValue(1).geoObjects.single().text("x") == "1/3" }.getOrDefault(false) }
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOf(a, -1.5, 1.5), screenOf(a, 1.5, -1.5)))
        waitEnabled(R.string.math_confirm)
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        val embed = fixture.mathWidgets(noteId).single()

        // Split: the same note in a second pane below (the model call the tab drag-and-drop makes).
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        val newPane = runBlocking { workspace.splitPaneWithNote(workspace.state.value.focusedPaneId, SplitDirection.Bottom, noteId) }
        assertNotNull("the note could not be opened in a second pane", newPane)
        compose.waitUntil(30_000) { shownCanvasCount() == 2 }
        compose.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(embed.id, pane = 0).width() > 0f }.getOrDefault(false) }
        screenshot("1-split.png")
        val topBounds = canvasWidgetScreenBounds(embed.id, pane = 0)
        val before = crop(screenBitmap(), topBounds)

        // The bottom pane is focused with a finger tap on an empty spot of it, opens the math page
        // through its own menu, and A is edited there with a real tap and typing.
        val bottom = canvasWidgetScreenBounds(embed.id, pane = 1)
        tap(androidx.compose.ui.geometry.Offset(120f, bottom.top - 200f), android.view.MotionEvent.TOOL_TYPE_FINGER)
        android.os.SystemClock.sleep(1_000)
        File(out, "focus.txt").writeText("new=$newPane focused=${workspace.state.value.focusedPaneId} panes=${workspace.state.value.panes.keys} tap=${bottom.top - 200f}")
        compose.waitUntil(15_000) { runCatching { workspace.state.value.focusedPaneId == newPane }.getOrDefault(false) }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag(AutomationTags.canvasActionMore).fetchSemanticsNodes()
                .any { it.layoutInfo.coordinates.positionOnScreen().y > topBounds.bottom }
        }
        screenshot("2-bottom-focused.png")
        openMathWorkspaceFromCanvasMenu()
        try { compose.waitUntil(30_000) { shownCanvasCount() == 1 } } catch (e: Throwable) { screenshot("stuck-bottom-math.png"); throw e }
        var last = screenOf(a, a.firstPoint().x, a.firstPoint().y)
        for (i in 0 until 30) {
            android.os.SystemClock.sleep(200)
            val now = screenOf(a, a.firstPoint().x, a.firstPoint().y)
            if (now == last) break
            last = now
        }
        tap(last)
        waitText(R.string.math_confirm_changes)
        type(R.string.math_x, "1/5")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        compose.waitUntil(30_000) { runCatching { source().getValue(1).geoObjects.single().text("x") == "1/5" }.getOrDefault(false) }
        waitKeyboardClosed()

        // The top pane's embed redraws with the moved point; its frame is unchanged.
        compose.waitUntil(15_000) {
            runCatching { !crop(screenBitmap(), canvasWidgetScreenBounds(embed.id, pane = 0)).sameAs(before) }.getOrDefault(false)
        }
        assertEquals(topBounds, canvasWidgetScreenBounds(embed.id, pane = 0))
        assertEquals(embed.bounds, fixture.mathWidgets(noteId).single().bounds)
        screenshot("3-edited-in-other-pane.png")
        File(out, "result.txt").writeText("embed=${embed.id} topBounds=$topBounds source.x=${source().getValue(1).geoObjects.single().text("x")}")
    }

    private fun MathWidget.firstPoint() = geoObjects.single() as GeoObject.Point
}
