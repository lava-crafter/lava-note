// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.MathSolutionStatus
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.createMathFunctionWidget
import com.lavacrafter.notes.math.displayText
import com.lavacrafter.notes.math.exactValue
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import com.lavacrafter.notes.math.solutionInfo
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Exact solutions on the math page: the crossing of y = x² − 6 and y = x − 7/2 picked with the point tool is
 * exact ((1 − √11)/2) and its settings say the set is complete; a zero of f follows f exactly (√6,
 * then √7 after f changes); a zero of sin(x) is a marked numerical candidate; all of it is saved.
 */
@LargeTest
class MainActivityMathExactSolutionE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-solutions")

    @Test fun crossingsAndZerosAreExactSolutionsAndSaySo() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-SOLUTIONS-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math solutions")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun place(widget: MathWidget, id: Long) = normalizeMathWorkspaceWidget(widget).copy(id = id, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId)
        fun function(id: Long, input: String, body: String, label: String) =
            place(createMathFunctionWidget(input = input, label = label, preparedInput = ParsedGraphInput(body, "x", GraphOrientation.Y_OF_X)), id)
        val f = function(1, "y=x^2-6", "x^2-6", "f")
        val g = function(2, "y=x-\\frac{7}{2}", "x-\\frac{7}{2}", "g")
        val h = function(3, "y=\\sin(x)", "\\sin(x)", "h")
        // Zeros of f (near 2.3) and h (near 3), built by the production construction solver.
        val solver = MathConstructionSolver(MathInputClient(context))
        fun zero(of: MathWidget, near: Double, id: Long) = place(runBlocking { solver.build { s -> buildMathWidgetsFromRequest(
            MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(near, 0.0), selectedWidgetIds = listOf(of.id)),
            listOf(f, g, h), solver = s) } }.single(), id)
        val zf = zero(f, 2.3, 4)
        val zh = zero(h, 3.0, 5)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(f, g, h, zf, zh)) }
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
        fun MathWidget.point() = geoObjects.single() as GeoObject.Point
        fun GeoObject.exact(key: String) = exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value?.displayText()
        fun crossing() = saved().firstOrNull { it.dependency?.operation == MathEditorOperation.POINT && it.id > 5 }
            ?: saved().firstOrNull { w -> w.id > 5 && w.geoObjects.singleOrNull() is GeoObject.Point }
        assertEquals("√6", zf.point().exact("x"))
        assertEquals(MathSolutionStatus.NUMERIC, zh.point().solutionInfo()!!.status)
        assertEquals(Math.PI, zh.point().x, 1e-5)

        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        waitText(R.string.math_toolbar_point)
        android.os.SystemClock.sleep(1500)
        screenshot("1-page.png")

        // The crossing near ((1 − √11)/2, (−6 − √11)/2), below the editor, picked with the point tool in intersection mode.
        val x0 = (1 - sqrt(11.0)) / 2
        clickText(R.string.math_toolbar_point)
        waitText(R.string.math_point_mode_intersection)
        clickText(R.string.math_point_mode_intersection)
        tap(screenOf(f, x0 + .05, x0 - 3.45))
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        compose.waitUntil(30_000) { crossing()?.point()?.solutionInfo()?.status == MathSolutionStatus.COMPLETE }
        val x = crossing()!!.point()
        assertEquals(x0, x.x, 1e-15)
        assertTrue("√11" in x.exact("x")!!)
        assertEquals(2, x.solutionInfo()!!.count)
        waitKeyboardClosed()
        screenshot("2-crossing.png")

        // Its settings say how it was solved.
        tap(screenOf(crossing()!!, x.x, x.y))
        waitText(R.string.math_point_settings_title)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_solution_complete_exact, 2)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithTag("math_point_solution").fetchSemanticsNodes().isNotEmpty())
        screenshot("3-crossing-settings.png")
        clickText(R.string.math_cancel)

        // The zero of sin(x) is a numerical candidate, and says so.
        tap(screenOf(zh, zh.point().x, 0.0))
        waitText(R.string.math_point_settings_title)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_solution_numeric)).fetchSemanticsNodes().isNotEmpty() }
        screenshot("4-numeric.png")
        clickText(R.string.math_cancel)

        // f becomes x² − 7: its zero follows, exactly (√7), and the crossing with g becomes (1 − √15)/2.
        tap(screenOf(f, -2.8, 1.84))
        waitText(R.string.math_function_settings)
        type(R.string.math_latex_equation, "y=x^2-7")
        hideKeyboard()
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        compose.waitUntil(30_000) { saved().single { it.id == 4L }.point().exact("x") == "√7" }
        compose.waitUntil(30_000) { crossing()?.point()?.exact("x")?.contains("√15") == true }
        assertEquals(MathSolutionStatus.COMPLETE, saved().single { it.id == 4L }.point().solutionInfo()!!.status)
        waitKeyboardClosed()
        screenshot("5-followed.png")

        // Saved (source v12): the same after the activity is recreated.
        compose.activityRule.scenario.recreate()
        waitText(R.string.math_toolbar_point)
        tap(screenOf(saved().single { it.id == 4L }, sqrt(7.0), 0.0))
        waitText(R.string.math_point_settings_title)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_solution_complete_exact, 2)).fetchSemanticsNodes().isNotEmpty() }
        screenshot("6-recreated.png")
        clickText(R.string.math_cancel)
    }
}
