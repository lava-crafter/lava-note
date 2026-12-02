// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * C3-1: an embed made through the production path. The math page's Embed selection places it on
 * the canvas; it is lassoed, moved and rotated with the stylus; its source is opened from the
 * selection menu and edited there; the embed keeps its frame, follows the edited source and
 * survives an activity recreation.
 */
@LargeTest
class MainActivityMathEmbedProductionE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-embed")
    private val context get() = driver.context

    private fun GeoObject.text(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.exactDisplayText()

    @Test fun embedFromTheMathPageIsTransformedFollowsItsEditedSourceAndIsRestored() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-C3-EMBED-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math embed production")
        val repository = NoteContentRepository(context, StrokeManager())

        // Source objects typed as on the form: A(1/3, 1/2) and a circle of radius sqrt(2) at the origin.
        val raws = listOf("1/3", "1/2", "sqrt(2)", "0", "1/5")
        val calculations = runBlocking { MathInputClient(context).evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, c) -> raw to MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
        fun v(raw: String) = typed.getValue(raw).projection
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun onPage(widget: MathWidget, id: Long) = normalizeMathWorkspaceWidget(widget).copy(id = id, workspaceId = page.workspaceId,
            workspacePageId = page.workspacePageId, measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        val a = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(v("1/3"), v("1/2")), label = "A",
            scalarInputs = mapOf("pointX" to typed.getValue("1/3"), "pointY" to typed.getValue("1/2"))), emptyList(),
            solver = PureGeometryOnly).single(), 1)
        val circle = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = v("sqrt(2)"), label = "K",
            scalarInputs = mapOf("circleRadius" to typed.getValue("sqrt(2)"), "circleCenterX" to typed.getValue("0"),
                "circleCenterY" to typed.getValue("0"))), emptyList(), solver = PureGeometryOnly).single(), 2)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(a, circle)) }
        fun source() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }.associateBy { it.id }
        fun waitSource(what: String, condition: (Map<Long, MathWidget>) -> Boolean) = try {
            compose.waitUntil(30_000) { runCatching { condition(source()) }.getOrDefault(false) }
        } catch (e: Throwable) { screenshot("stuck-$what.png"); throw AssertionError("$what: ${source().values.map { it.geoObjects }}", e) }

        // Canvas -> math page; the page computes the exact values.
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        waitSource("exact source") { it.getValue(1).geoObjects.single().text("x") == "1/3" && it.getValue(2).geoObjects.single().text("radius") == "√2" }

        // Embed: the page's own Embed selection, a stylus rectangle around the objects, Confirm.
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOf(a, -2.5, 2.5), screenOf(a, 2.5, -2.5)))
        waitEnabled(R.string.math_confirm)
        screenshot("1-embed-selection.png")
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        val placed = fixture.mathWidgets(noteId).single()
        assertEquals(page.workspacePageId, placed.workspacePageId)
        assertTrue("embed shows both sources: ${placed.embedSourceWidgetIds}", placed.embedSourceWidgetIds.containsAll(listOf(1L, 2L)))
        compose.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }
        screenshot("2-embed-placed.png")

        // Lasso, move and rotate with the stylus.
        lasso(canvasWidgetScreenBounds(placed.id))
        val centre = selectionHandle(SelectionHandle.MOVE)
        drag(listOf(centre, Offset(centre.x + 120f, centre.y + 60f)))
        compose.waitUntil(15_000) { runCatching { fixture.mathWidgets(noteId).single().bounds.centerX() > placed.bounds.centerX() + 20f }.getOrDefault(false) }
        val moved = fixture.mathWidgets(noteId).single()
        val handle = selectionHandle(SelectionHandle.ROTATE)
        val pivot = selectionHandle(SelectionHandle.MOVE)
        val radius = hypot(handle.x - pivot.x, handle.y - pivot.y)
        drag(listOf(handle, Offset(pivot.x + radius / sqrt(2f), pivot.y - radius / sqrt(2f))))
        compose.waitUntil(15_000) { runCatching { abs(fixture.mathWidgets(noteId).single().rotationDegrees) > 20f }.getOrDefault(false) }
        val transformed = fixture.mathWidgets(noteId).single()
        assertEquals(moved.bounds.width(), transformed.bounds.width(), 0.01f)
        screenshot("3-embed-transformed.png")

        // The selection menu opens the embed's source; A is edited there with a real tap and typing.
        clickText(R.string.canvas_open_source_workspace)
        waitText(R.string.math_toolbar_point)
        // The page zooms to the embed's region first: tap A once its position has settled.
        val shownA = source().getValue(1)
        fun settledA(): Offset {
            var last = screenOf(shownA, v("1/3"), v("1/2"))
            repeat(30) { android.os.SystemClock.sleep(200); val now = screenOf(shownA, v("1/3"), v("1/2")); if (now == last) return now; last = now }
            return last
        }
        val atA = settledA(); java.io.File(out, "tap-a.txt").writeText(atA.toString())
        tap(atA)
        waitText(R.string.math_confirm_changes)
        type(R.string.math_x, "1/5")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        waitSource("edited source") { it.getValue(1).geoObjects.single().text("x") == "1/5" }
        screenshot("4-source-edited.png")
        waitKeyboardClosed()
        tapNode(compose.onNodeWithContentDescription(label(R.string.math_back)))
        waitCanvas()

        // Back on the canvas: same embed, same frame, now drawing the edited source.
        compose.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }
        val after = fixture.mathWidgets(noteId).single()
        assertEquals(placed.id, after.id)
        assertEquals(transformed.bounds, after.bounds)
        assertEquals(transformed.rotationDegrees, after.rotationDegrees, 0.01f)
        screenshot("5-canvas-after-edit.png")

        // Recreated activity: the embed and its source are restored as saved.
        compose.activityRule.scenario.recreate()
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }
        val restored = fixture.mathWidgets(noteId).single()
        assertEquals(after.bounds, restored.bounds)
        assertEquals(after.rotationDegrees, restored.rotationDegrees, 0.01f)
        assertEquals("1/5", source().getValue(1).geoObjects.single().text("x"))
        assertEquals("√2", source().getValue(2).geoObjects.single().text("radius"))
        screenshot("6-restored.png")
    }
}
