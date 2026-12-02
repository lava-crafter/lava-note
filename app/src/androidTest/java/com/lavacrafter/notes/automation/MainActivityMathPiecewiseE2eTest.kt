// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.GeoObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * P7-A: a piecewise function typed on the production math page (`\begin{cases}`), previewed as rows,
 * drawn with both pieces and no vertical line up the jump between them.
 */
@LargeTest
class MainActivityMathPiecewiseE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-piecewise")

    private fun light(pixel: Int) = Color.red(pixel) > 200 && Color.green(pixel) > 200 && Color.blue(pixel) > 200
    /** The curve's black stroke (grid lines, P7-B2, are mid grey and do not count). */
    private fun dark(pixel: Int) = Color.red(pixel) < 110 && Color.green(pixel) < 110 && Color.blue(pixel) < 110

    @Test fun aPiecewiseJumpIsDrawnWithoutARiser() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-PIECEWISE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math piecewise")
        val repository = NoteContentRepository(context, StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        val pageId = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first().workspacePageId
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, pageId) }

        // x up to 1.5, then x + 2: a jump from 1.5 to 3.5 (off the integer grid lines).
        val raw = "y=\\begin{cases} x & x<1.5 \\\\ x+2 & x \\ge 1.5 \\end{cases}"
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        type(R.string.math_latex_equation, raw)
        hideKeyboard()
        waitEnabled(R.string.math_add_to_page)
        screenshot("1-preview.png")
        clickText(R.string.math_add_to_page)
        compose.waitUntil(30_000) { runCatching { saved().any { (it.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == raw } }.getOrDefault(false) }
        waitKeyboardClosed()
        val widget = saved().single { (it.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == raw }
        // Both pieces are drawn ...
        val left = screenOf(widget, 0.5, 0.5)
        val right = screenOf(widget, 2.5, 4.5)
        compose.waitUntil(30_000) { screenBitmap().let { !light(it.getPixel(left.x.toInt(), left.y.toInt())) && !light(it.getPixel(right.x.toInt(), right.y.toInt())) } }
        android.os.SystemClock.sleep(500)
        screenshot("2-page.png")
        // ... and nothing up the jump between 1.5 and 3.5 (a uniform sampler drew a riser there).
        val screen = screenBitmap()
        for (y in listOf(2.0, 2.5, 3.0)) {
            val p = screenOf(widget, 1.5, y)
            for (dx in -2..2) assertTrue("no riser at y=$y", !dark(screen.getPixel(p.x.toInt() + dx, p.y.toInt())))
        }
    }
}
