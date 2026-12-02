// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * C3-5: high-frequency editing on the production entry. Twenty inputs are committed into the point
 * form and into the workspace function form one after another without waiting for results; what is
 * confirmed and saved is the last input with its own exact value, never an earlier (late) result.
 */
@LargeTest
class MainActivityMathHighFrequencyE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-burst")

    @Test fun aBurstOfPointInputsSavesOnlyTheLastExactValue() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-BURST-01", "Math burst point", "1/3", "1/2")
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        waitSourceX(s, "1/3")
        tap(settledScreenOf(s.a))
        waitText(R.string.math_confirm_changes)
        for (n in 2..21) type(R.string.math_x, "1/$n+1/${n * n}")
        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        // 1/21 + 1/441 = 22/441
        waitSourceX(s, "22/441")
        android.os.SystemClock.sleep(2_000)
        assertEquals("no late result replaced the saved one", "22/441", source(s).pointExact("x"))
        assertEquals("1/21+1/441", source(s).let { w ->
            (w.geoObjects.single() as com.lavacrafter.notes.math.GeoObject.Point).metadata?.scalarInputs?.get("x")?.raw
                ?: w.dependency?.scalarInputs?.get("pointX")?.raw
        })
        screenshot("point.png")
    }

    @Test fun aBurstOfFunctionInputsPlacesOnlyTheLastFunction() = with(driver) {
        // P7-B1: functions are entered in the math workspace (the note page has no math editor).
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "MATH-C3-BURST-02")
        val noteId = fixture.seedNote(TestRun.runId, "MATH-C3-BURST-02", "Math burst function")
        val repository = com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        val pageId = kotlinx.coroutines.runBlocking {
            repository.loadMathWorkspacePages(noteId, com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID)
        }.first().workspacePageId
        fun saved() = kotlinx.coroutines.runBlocking {
            repository.loadMathWorkspaceWidgets(noteId, com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID, pageId)
        }.filter { it.geoObjects.any { o -> o is com.lavacrafter.notes.math.GeoObject.FunctionGraph } }
        val last = "y=\\frac{x}{20}+1"
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        for (n in 1..19) type(R.string.math_latex_equation, "y=\\frac{x}{$n}+$n")
        type(R.string.math_latex_equation, last)
        hideKeyboard()
        waitEnabled(R.string.math_add_to_page)
        clickText(R.string.math_add_to_page)
        compose.waitUntil(30_000) { runCatching { saved().size == 1 }.getOrDefault(false) }
        android.os.SystemClock.sleep(2_000)
        assertEquals(last, saved().single().function().rawInput)
        screenshot("function.png")
    }
}
