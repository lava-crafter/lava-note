// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.constraintLineOrNull
import com.lavacrafter.notes.math.exactCoordinateKeys
import com.lavacrafter.notes.math.exactDisplayText
import com.lavacrafter.notes.math.exactFieldValue
import com.lavacrafter.notes.math.exactValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C3-1: the production entry. From the library, a note's canvas opens the math workspace through
 * its menu; the math toolbar and tools menu create objects with real stylus taps on the page and
 * text committed through the focused field's input connection, and the page computes exact values
 * in the plugin and saves them. A second paper keeps its own objects.
 */
@LargeTest
class MainActivityMathProductionEntryE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-entry")
    private val context get() = driver.context

    private fun GeoObject.text(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.exactDisplayText()

    @Test fun mathWorkspaceFromTheCanvasMenuCreatesExactObjectsWithRealInput() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-C3-ENTRY-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math production entry")
        val repository = NoteContentRepository(context, StrokeManager())

        // Library -> note -> canvas menu -> Math Workspace.
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        screenshot("0-math-page.png")

        val pageId = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first().workspacePageId
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, pageId) }
        fun points() = saved().filter { it.geoObjects.singleOrNull() is GeoObject.Point }
        fun waitSaved(what: String, condition: (List<MathWidget>) -> Boolean) = try {
            compose.waitUntil(30_000) { runCatching { condition(saved()) }.getOrDefault(false) }
        } catch (e: Throwable) {
            screenshot("stuck-$what.png")
            throw AssertionError("$what: " + saved().joinToString { w ->
                "${w.id}:${w.label}=" + w.geoObjects.joinToString { s -> s.exactCoordinateKeys().associateWith { k -> s.text(k) ?: s.exactFieldValue(k) }.toString() }
            }, e)
        }

        fun addPoint(x: String, y: String) {
            clickText(R.string.math_toolbar_point)
            waitText(R.string.math_x)
            type(R.string.math_x, x); type(R.string.math_y, y)
            waitEnabled(R.string.math_add_to_page)
            screenshot("point-$x-$y.png".replace('/', '_'))
            clickText(R.string.math_add_to_page)
        }
        addPoint("1/3", "-5")
        waitSaved("A") { now -> now.size == 1 }
        addPoint("3", "-8")
        waitSaved("A and B exact") { now -> now.size == 2 && now.all { it.geoObjects.single().text("x") != null } }
        val (a, b) = points().sortedBy { (it.geoObjects.single() as GeoObject.Point).x }
        assertEquals("1/3", a.geoObjects.single().text("x"))
        screenshot("1-points.png")

        fun screenOfPoint(widget: MathWidget) = (widget.geoObjects.single() as GeoObject.Point).let { screenOf(widget, it.x, it.y) }

        // Line segment from two real taps on the placed points.
        clickText(R.string.math_toolbar_line)
        waitText(R.string.math_add_to_page)
        tap(screenOfPoint(a))
        tap(screenOfPoint(b))
        waitEnabled(R.string.math_add_to_page)
        // The editor names the selected points by their exact coordinates, not as decimals.
        compose.onAllNodesWithText("(1/3, -5)", substring = true).fetchSemanticsNodes().let { assertTrue("selected A shown exactly", it.isNotEmpty()) }
        screenshot("2-line-selected.png")
        clickText(R.string.math_add_to_page)
        waitSaved("line") { now -> now.any { it.geoObjects.singleOrNull() is GeoObject.LineSegment } }
        waitSaved("line length exact") { now -> now.single { it.geoObjects.single() is GeoObject.LineSegment }.geoObjects.single().text("length")?.contains("√145") == true }

        val line = saved().single { it.geoObjects.single() is GeoObject.LineSegment }
        // A point on the line: a real tap on the middle of the segment (away from A and B) constrains it; its settings take a typed
        // guess (1, -6), projected exactly onto AB: (163/145, -854/145).
        clickText(R.string.math_toolbar_point)
        waitText(R.string.math_x)
        tap(screenOf(line, 5.0 / 3.0, -6.5))
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        waitSaved("point on line") { now -> now.count { it.geoObjects.singleOrNull() is GeoObject.Point } == 3 }
        val onLine = points().singleOrNull { (it.geoObjects.single() as GeoObject.Point).constraintLineOrNull() != null }
            ?: throw AssertionError("no constrained point: " + points().joinToString { "${it.id}=${it.geoObjects.single()}" })
        tap(screenOfPoint(onLine))
        waitText(R.string.math_point_constrained_hint)
        type(R.string.math_x, "1"); type(R.string.math_y, "-6")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        waitSaved("projection exact") { now -> now.single { it.id == onLine.id }.geoObjects.single().let { it.text("x") == "163/145" && it.text("y") == "-854/145" } }
        screenshot("5-point-on-line.png")

        // Midpoint from the tools menu: two real taps select A and B.
        clickText(R.string.math_toolbar_point)
        waitText(R.string.math_tools)
        // The tools menu trigger shows the current operation ("Point"), below the toolbar button of the same name.
        val trigger = compose.onAllNodesWithText(label(R.string.math_operation_point)).fetchSemanticsNodes()
            .maxBy { it.boundsInWindow.top }
        tapSemantics(trigger)
        waitText(R.string.math_operation_midpoint)
        tapNode(compose.onAllNodesWithText(label(R.string.math_operation_midpoint)).onLast())
        compose.waitForIdle()
        screenshot("3-midpoint-tool.png")
        tap(screenOfPoint(a)); tap(screenOfPoint(b))
        waitEnabled(R.string.math_add_to_page)
        screenshot("3-midpoint-selected.png")
        clickText(R.string.math_add_to_page)
        waitSaved("midpoint exact") { now ->
            now.any { w -> w.geoObjects.singleOrNull()?.let { it.text("x") == "5/3" && it.text("y") == "-13/2" } == true }
        }
        screenshot("4-midpoint.png")
        assertEquals(4, points().size)
        // Circle: a real tap selects A as centre, the radius is typed.
        clickText(R.string.math_toolbar_circle)
        waitText(R.string.math_radius_value)
        tap(screenOfPoint(a))
        type(R.string.math_radius_value, "sqrt(2)")
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        waitSaved("circle exact") { now -> now.any { w -> (w.geoObjects.singleOrNull() as? GeoObject.Circle)?.let {
            w.geoObjects.single().text("radius") == "√2" && w.geoObjects.single().exactValue("area")?.exactDisplayText() == "2π" } == true } }
        screenshot("6-circle.png")

        // Intersection of AB and the circle, from a real tap near it: exact radicals from the plugin
        // (x = 1/3 + 8√290/145, shown over one denominator since P6-2).
        clickText(R.string.math_toolbar_point)
        waitText(R.string.math_point_mode_intersection)
        clickText(R.string.math_point_mode_intersection)
        val near = (1.0 / 3.0 + 8.0 * Math.sqrt(2.0 / 145.0)) to (-5.0 - 9.0 * Math.sqrt(2.0 / 145.0))
        tap(screenOf(line, near.first, near.second))
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        waitSaved("intersection exact") { now -> now.any { w -> w.geoObjects.singleOrNull()?.text("x")?.let { x -> "√290" in x } == true } }
        screenshot("7-intersection.png")

        // A function typed into the equation field.
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        type(R.string.math_latex_equation, "y=x/2-6")
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        waitSaved("function") { now -> now.any { w -> (w.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == "y=x/2-6" } }
        screenshot("8-function.png")
        val firstPaperCount = saved().size

        // A second paper, then back to the first: each keeps its own objects.
        // Page changes wait for the current page's save, like the existing navigation test, and for
        // the keyboard (closing with the editor) to leave the tab bar.
        waitKeyboardClosed()
        waitTagEnabled("math_new_page")
        tapNode(compose.onNodeWithTag("math_new_page"))
        compose.waitUntil(20_000) { runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.size == 2 }
        val second = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.last().workspacePageId
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("math_page_tab_$second").assertIsSelected(); true }.getOrDefault(false) }
        addPoint("5", "1/7")
        compose.waitUntil(30_000) { runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, second) }.size == 1 }
        screenshot("9a-second-paper.png")
        waitKeyboardClosed()
        waitTagEnabled("math_page_tab_$pageId")
        tapNode(compose.onNodeWithTag("math_page_tab_$pageId"))
        try {
            compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("math_page_tab_$pageId").assertIsSelected(); true }.getOrDefault(false) }
        } catch (e: Throwable) { screenshot("stuck-first-tab.png"); throw e }
        assertEquals(firstPaperCount, saved().size)
        screenshot("9-back-to-first-paper.png")
    }
}
