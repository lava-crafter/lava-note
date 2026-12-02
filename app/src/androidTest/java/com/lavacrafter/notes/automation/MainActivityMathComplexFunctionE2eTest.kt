// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.math.mathAddReady
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/**
 * Complicated functions typed on the math page as a user types them (every prefix is read and
 * previewed): the ones the plugin reads are added and drawn, the others can only be cancelled, and
 * the app keeps running. A long equation's label is wider than the screen; drawing it threw before.
 */
@LargeTest
class MainActivityMathComplexFunctionE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-complex-functions")

    @Test fun complicatedFunctionsAreAddedOrRefusedWithoutStoppingTheApp() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-COMPLEX-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math complex")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
        fun nest(f: String, n: Int) = (1..n).fold("x") { a, _ -> "$f($a)" }
        val inputs = listOf(
            "y=\\frac{\\sin(x^2)}{x}+\\sqrt{\\left|x\\right|}\\cos(3x)-\\ln(x^2+1)+\\tan(x)\\cdot e^{\\sin(x)}",
            "y=\\sum_{k=1}^{100}\\frac{\\sin(kx)}{k}",
            "y=" + nest("\\sin", 40),
            "y=x^{x^{x^{x^{x^{x^{x}}}}}}",
            "y=" + (1..20).fold("x") { a, _ -> "\\frac{1}{1+$a}" },
            "y=\\begin{cases}" + (1..10).joinToString("\\\\") { "x^{$it} & x<$it" } + "\\end{cases}",
            "y=" + (1..60).joinToString("+") { "${it}x^{$it}" },
            "y=\\sqrt{\\sqrt{\\sqrt{\\sqrt{\\sqrt{\\sqrt{x^2+1}+1}+1}+1}+1}+1}\\cdot\\frac{\\sin(\\frac{1}{x})}{\\cos(x)^2}")
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        val added = mutableListOf<String>()
        for ((i, raw) in inputs.withIndex()) {
            clickText(R.string.math_toolbar_function)
            waitText(R.string.math_latex_equation)
            // Typed as a user would: every prefix is read and previewed.
            for (end in (3..raw.length step 7) + raw.length) { type(R.string.math_latex_equation, raw.substring(0, end)); compose.waitForIdle() }
            hideKeyboard()
            android.os.SystemClock.sleep(1500)
            screenshot("input-$i.png")
            val addable = compose.mathAddReady()
            if (addable) clickText(R.string.math_add_to_page) else clickText(R.string.math_cancel)
            android.os.SystemClock.sleep(1500)
            screenshot("page-$i.png")
            if (addable) added += raw
        }
        fun drawn() = saved().mapNotNull { (it.geoObjects.singleOrNull() as? com.lavacrafter.notes.math.GeoObject.FunctionGraph)?.rawInput }
        compose.waitUntil(30_000) { drawn().toSet() == added.toSet() }
        // The long equation, the power tower and the nested roots are read; the 100-term sum and the
        // 40 nested sines exceed the plugin's limits and are refused.
        org.junit.Assert.assertTrue(inputs[0] in added && inputs[3] in added && inputs[7] in added)
        org.junit.Assert.assertTrue(inputs[1] !in added && inputs[2] !in added)
        compose.waitUntil(30_000) { !mathFunctionState().first }
        screenshot("all.png")
    }
}
