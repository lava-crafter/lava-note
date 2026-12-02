// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.MathStepKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt

/**
 * P7-B2: the math workspace's Coordinates button sets the current page's x/y steps and rectangular or
 * polar grid. Steps are math input read by the plugin; the setting is saved with the page, survives a
 * recreation and reaches the page's embeds on the note.
 */
@LargeTest
class MainActivityMathCoordinatesE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-coordinates")

    /** A grid line near [at] on the paper: grid colours are cool (blue over red), paper is warm. */
    private fun gridNear(screen: Bitmap, at: Offset): Boolean = (-2..2).any { dx -> (-2..2).any { dy ->
        val p = screen.getPixel(at.x.toInt() + dx, at.y.toInt() + dy); Color.blue(p) > Color.red(p) + 6 } }

    @Test fun coordinatesAreSetOnThePageSavedAndDrawnInItsEmbeds() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-COORDINATES-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math coordinates")
        val repository = NoteContentRepository(context, StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        fun page() = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first()

        // Rectangular, x every π/2 and y every 1.
        clickText(R.string.math_toolbar_coordinates)
        waitText(R.string.math_coordinates_title)
        type(R.string.math_coordinates_x_step, "\\pi/2")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("= π/2").fetchSemanticsNodes().isNotEmpty() }
        type(R.string.math_coordinates_y_step, "1")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("= 1").fetchSemanticsNodes().isNotEmpty() }
        waitEnabled(R.string.math_coordinates_apply)
        screenshot("1-settings.png")
        clickText(R.string.math_coordinates_apply)
        compose.waitUntil(15_000) { runCatching { page().coordinates?.xStep?.kind == MathStepKind.PI }.getOrDefault(false) }
        val rectangular = page().coordinates!!
        assertEquals(false, rectangular.polar)
        assertEquals(1L to 2L, rectangular.xStep!!.numerator to rectangular.xStep!!.denominator)
        assertEquals(1.0, rectangular.yStep!!.value, 0.0)
        android.os.SystemClock.sleep(500)
        screenshot("2-rectangular.png")
        var screen = screenBitmap()
        assertTrue("a grid line at x = π/2", gridNear(screen, screenOfDocument((PI / 2).toFloat(), 1.5f)))

        // Polar, radius every 1 (x step) and an angle step of π/6.
        clickText(R.string.math_toolbar_coordinates)
        waitText(R.string.math_coordinates_title)
        clickText(R.string.math_coordinates_polar)
        type(R.string.math_coordinates_radius_step, "1")
        type(R.string.math_coordinates_angle_step, "\\pi/6")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("= π/6").fetchSemanticsNodes().isNotEmpty() }
        waitEnabled(R.string.math_coordinates_apply)
        clickText(R.string.math_coordinates_apply)
        compose.waitUntil(15_000) { runCatching { page().coordinates?.polar == true }.getOrDefault(false) }
        assertEquals(1L to 6L, page().coordinates!!.angleStep!!.let { it.numerator to it.denominator })
        android.os.SystemClock.sleep(500)
        screenshot("3-polar.png")
        screen = screenBitmap()
        // The circle of radius 2 crosses the 45° diagonal at (√2, √2).
        assertTrue("a circle of radius 2", gridNear(screen, screenOfDocument(sqrt(2.0).toFloat(), sqrt(2.0).toFloat())))

        // Saved with the page: still polar after the activity is recreated.
        compose.activityRule.scenario.recreate()
        waitText(R.string.math_toolbar_coordinates)
        android.os.SystemClock.sleep(1_000)
        screenshot("4-recreated.png")
        assertTrue(gridNear(screenBitmap(), screenOfDocument(sqrt(2.0).toFloat(), sqrt(2.0).toFloat())))

        // An embed of the page draws the page's polar grid on the note.
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOfDocument(-3f, 3f), screenOfDocument(3f, -3f)))
        waitEnabled(R.string.math_confirm)
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        compose.waitUntil(15_000) {
            runCatching { runBlocking { repository.loadMathWidgets(noteId) }.single { it.isEmbedWidget() }.embedCoordinates?.polar == true }
                .getOrDefault(false)
        }
        // The page holds nothing but its coordinate system: the embed is not a missing source.
        assertTrue(!runBlocking { repository.loadMathWidgets(noteId) }.single { it.isEmbedWidget() }.embedSourceMissing)
        android.os.SystemClock.sleep(800)
        screenshot("5-embed.png")
    }

    /** Review: the coordinate save ran on the page's own scope, so leaving right after Apply could cancel it. */
    @Test fun coordinatesAppliedJustBeforeLeavingThePageAreSaved() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-COORDINATES-02"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math coordinates leave")
        val repository = NoteContentRepository(context, StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        fun page() = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first()

        clickText(R.string.math_toolbar_coordinates)
        waitText(R.string.math_coordinates_title)
        clickText(R.string.math_coordinates_polar)
        type(R.string.math_coordinates_radius_step, "1")
        type(R.string.math_coordinates_angle_step, "\\pi/6")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("= π/6").fetchSemanticsNodes().isNotEmpty() }
        waitEnabled(R.string.math_coordinates_apply)
        clickText(R.string.math_coordinates_apply)
        // Straight back to the note, as a user leaving at once.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitCanvas()
        compose.waitUntil(15_000) { runCatching { page().coordinates?.polar == true }.getOrDefault(false) }
    }
}
