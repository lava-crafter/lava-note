// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.GeoObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * P6-3: a function typed on the production math page gets its real-domain condition and removable
 * hole from the plugin (math2/6). The hole is drawn as an open circle on the curve, a hovering pen
 * previews its exact coordinates, and the function settings list the domain and the hole.
 */
@LargeTest
class MainActivityMathFunctionHoleE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p6-hole")

    private fun light(pixel: Int) = Color.red(pixel) > 200 && Color.green(pixel) > 200 && Color.blue(pixel) > 200

    @Test fun aRemovableHoleIsOpenPreviewedOnHoverAndListedInSettings() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P6-HOLE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math function hole")
        val repository = NoteContentRepository(context, StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        val pageId = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first().workspacePageId
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, pageId) }

        // (x²−1)/(x−1) − 6 = x − 5 except at x = 1: a hole at (1, −4), below the editor panel.
        val raw = "y=\\frac{x^2-1}{x-1}-6"
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        type(R.string.math_latex_equation, raw)
        hideKeyboard()
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        compose.waitUntil(30_000) { runCatching { saved().any { (it.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == raw } }.getOrDefault(false) }
        waitKeyboardClosed()
        val widget = saved().single { (it.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == raw }
        compose.waitUntil(30_000) { runCatching { functionAnalysis(widget) != null }.getOrDefault(false) }
        val analysis = functionAnalysis(widget)!!
        assertEquals("x ≠ 1", analysis.conditionsText())
        assertEquals("(1, -4)", analysis.holes.single().let { "(${it.axisApproximate.toInt()}, ${it.valueApproximate.toInt()})" })
        assertTrue(analysis.complete)
        screenshot("1-hole.png")

        // Open at the hole, drawn on the curve next to it.
        val hole = screenOf(widget, 1.0, -4.0)
        val onCurve = screenOf(widget, 2.0, -3.0)
        val screen = screenBitmap()
        assertTrue("the hole's centre is open", light(screen.getPixel(hole.x.toInt(), hole.y.toInt())))
        assertTrue("the curve is drawn beside it", !light(screen.getPixel(onCurve.x.toInt(), onCurve.y.toInt())))

        // A hovering pen previews the exact coordinates; leaving clears them.
        hover(hole)
        compose.waitUntil(5_000) { hoveredHoleText() == "(1, -4)" }
        screenshot("2-hover.png")
        hoverExit(hole)
        compose.waitUntil(5_000) { hoveredHoleText() == null }

        // The function settings list the domain and the hole.
        tap(screenOf(widget, 3.0, -2.0))
        val domain = context.getString(R.string.math_function_domain, "x ≠ 1")
        val holes = context.getString(R.string.math_function_holes, "(1, -4)")
        compose.waitUntil(10_000) { compose.onAllNodesWithText(domain).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(holes).fetchSemanticsNodes().isNotEmpty())
        screenshot("3-settings.png")
        clickText(R.string.math_cancel)

        // Embedded on the canvas, the hole and the condition are drawn there too.
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOf(widget, -2.0, 0.0), screenOf(widget, 5.0, -8.0)))
        waitEnabled(R.string.math_confirm)
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        // The embed's curve is prepared for the canvas (sampled by the plugin for the canvas viewport).
        compose.waitUntil(30_000) { runCatching { (canvasPreparedFunctionCounts().firstOrNull() ?: 0) >= 1 }.getOrDefault(false) }
        android.os.SystemClock.sleep(500)
        screenshot("4-canvas-embed.png")
    }
}
