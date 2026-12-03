// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.FUNCTION_TANGENT_SLOPE_KEY
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathUndefinedReason
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.createMathFunctionWidget
import com.lavacrafter.notes.math.displayText
import com.lavacrafter.notes.math.exactValue
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Derivatives on the math page: from f(x) = x² the function settings make f′ (drawn, following f) and the
 * tangent at x = 1/3 (exact slope 2/3). Editing f to x³ updates both (3x², slope 1/3); the state is
 * saved; deleting f leaves them undefined and listed.
 */
@LargeTest
class MainActivityMathDerivativeE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-derivative")

    private fun near(pixel: Int, color: Int) = abs(Color.red(pixel) - Color.red(color)) < 60 &&
        abs(Color.green(pixel) - Color.green(color)) < 60 && abs(Color.blue(pixel) - Color.blue(color)) < 60
    private fun Bitmap.has(at: Offset, color: Int) = (-4..4).any { dx -> (-4..4).any { dy -> near(getPixel(at.x.toInt() + dx, at.y.toInt() + dy), color) } }

    @Test fun derivativeAndTangentFollowTheirFunction() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-DERIVATIVE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math derivative")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        val seeded = normalizeMathWorkspaceWidget(createMathFunctionWidget(input = "y=x^2", label = "f",
            preparedInput = ParsedGraphInput("x^2", "x", GraphOrientation.Y_OF_X))).copy(id = 1, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(seeded)) }
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
        fun f() = saved().single { it.id == 1L }
        fun derivative() = saved().firstOrNull { it.dependency?.operation == MathEditorOperation.DERIVATIVE }
        fun tangent() = saved().firstOrNull { it.dependency?.operation == MathEditorOperation.TANGENT }
        fun MathWidget.graph() = geoObjects.single() as GeoObject.FunctionGraph
        fun MathWidget.line() = geoObjects.single() as GeoObject.LineSegment
        fun MathWidget.exact(key: String) = line().exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value?.displayText()
        fun openSettings(widget: MathWidget, x: Double, y: Double) {
            tap(screenOf(widget, x, y))
            waitText(R.string.math_function_settings)
        }

        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        compose.waitUntil(30_000) { screenBitmap().has(screenOf(seeded, -1.5, 2.25), Color.BLACK) }
        screenshot("1-function.png")

        // f′ from f's settings: a function y = 2x in another colour, following f.
        openSettings(seeded, -1.5, 2.25)
        tapNode(compose.onNodeWithTag("math_function_derivative").performScrollTo())
        compose.waitUntil(30_000) { derivative() != null }
        val fPrime = derivative()!!
        assertEquals("y=2x", fPrime.graph().rawInput)
        assertEquals("f'", fPrime.graph().label)
        assertEquals(listOf(1L), fPrime.dependency!!.sourceWidgetIds)
        // A colour that looks different from f's black.
        val c = fPrime.graph().color
        assertTrue("derivative colour ${Integer.toHexString(c)}", Color.red(c) + Color.green(c) + Color.blue(c) > 150)
        compose.waitUntil(30_000) { screenBitmap().has(screenOf(fPrime, -1.0, -2.0), fPrime.graph().color) }
        screenshot("2-derivative.png")

        // The tangent at x = 1/3, typed: through (1/3, 1/9) with slope 2/3, both exact.
        openSettings(seeded, -1.5, 2.25)
        compose.onNodeWithTag("math_function_tangent_at").performScrollTo()
        type(context.getString(R.string.math_tangent_at, "x"), "1/3")
        hideKeyboard()
        waitTagEnabled("math_function_tangent")
        screenshot("3-tangent-field.png")
        tapNode(compose.onNodeWithTag("math_function_tangent").performScrollTo())
        compose.waitUntil(30_000) { tangent() != null }
        assertEquals("2/3", tangent()!!.exact(FUNCTION_TANGENT_SLOPE_KEY))
        assertEquals("1/3", tangent()!!.exact("startX"))
        assertEquals("1/9", tangent()!!.exact("startY"))
        waitKeyboardClosed()
        android.os.SystemClock.sleep(600)
        screenshot("4-tangent.png")

        // f becomes x³: f′ is 3x² and the tangent at 1/3 has slope 1/3, through (1/3, 1/27); same widgets.
        val ids = saved().map { it.id }
        openSettings(seeded, -1.5, 2.25)
        type(R.string.math_latex_equation, "y=x^3")
        hideKeyboard()
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        compose.waitUntil(30_000) { derivative()?.graph()?.rawInput == "y=3x^{2}" && tangent()?.exact(FUNCTION_TANGENT_SLOPE_KEY) == "1/3" }
        assertEquals("1/27", tangent()!!.exact("startY"))
        // Still named in the app's language after the rebuild.
        val tangentName = context.getString(R.string.math_default_label_tangent)
        assertEquals(tangentName, tangent()!!.line().label ?: tangent()!!.label)
        assertEquals(ids, saved().map { it.id })
        compose.waitUntil(30_000) { screenBitmap().has(screenOf(fPrime, -1.0, 3.0), fPrime.graph().color) }
        waitKeyboardClosed()
        screenshot("5-cubic.png")

        // f′'s settings say what it follows; its text is not edited there.
        openSettings(derivative()!!, -1.0, 3.0)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_derivative_of, "f")).fetchSemanticsNodes().isNotEmpty() }
        screenshot("6-derivative-settings.png")
        clickText(R.string.math_cancel)

        // Saved: drawn again after the activity is recreated.
        compose.activityRule.scenario.recreate()
        waitText(R.string.math_toolbar_function)
        compose.waitUntil(30_000) { screenBitmap().has(screenOf(fPrime, -1.0, 3.0), fPrime.graph().color) }
        screenshot("7-recreated.png")

        // Deleting f: f′ and the tangent stay, undefined, and are listed.
        openSettings(f(), -1.4, -2.744)
        clickText(R.string.math_delete)
        compose.waitUntil(30_000) { saved().none { it.id == 1L } }
        compose.waitUntil(30_000) { derivative()?.undefinedReason == MathUndefinedReason.SOURCE_MISSING &&
            tangent()?.undefinedReason == MathUndefinedReason.SOURCE_MISSING }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("math_undefined_chip").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.math_undefined_chip, 2)).fetchSemanticsNodes().isNotEmpty())
        screenshot("8-source-deleted.png")
    }
}
