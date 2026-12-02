// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.createMathFunctionWidget
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A function placed on the note page itself (only the retired canvas editor made these). */
fun MathWidget.function() = geoObjects.filterIsInstance<GeoObject.FunctionGraph>().single()

/**
 * The canvas function plane's unit is one page pixel, its origin the page's top-left corner and y
 * points down the page (existing canvas behaviour), so this line crosses the visible page.
 */
const val CANVAS_FUNCTION = "y=\\frac{x}{2}+\\frac{2000}{7}"

/** The curve of [CANVAS_FUNCTION] is on screen (page area below the toolbar, away from the page edges). */
fun MathE2eDriver.waitCanvasCurveShown(shown: Boolean = true) = composeRule.waitUntil(20_000) {
    (darkPixels(60, 700, 1380, 1700) > 300) == shown
}

/**
 * P7-B1: the note page has no math editor; all math is edited in the math workspace. Math already on
 * a note page (made by the retired canvas editor) is still drawn from its saved source, and the
 * toolbar's math-page action opens the workspace.
 */
@LargeTest
class MainActivityNotePageMathE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-note-page")

    @Test fun theNotePageHasNoMathEditorAndKeepsDrawingItsMath() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-NOTE-PAGE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math on the note page")
        val repository = NoteContentRepository(context, StrokeManager())
        val pageId = runBlocking { repository.loadNote(noteId, DEFAULT_NOTE_BRANCH_ID) }.pageContents.first().pageId
        val placed = createMathFunctionWidget(input = CANVAS_FUNCTION,
            preparedInput = ParsedGraphInput("\\frac{x}{2}+\\frac{2000}{7}", "x", GraphOrientation.Y_OF_X))
            .copy(id = 7_101, storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = pageId,
                pageIndex = notePageIndexToStoredMathPageIndex(0))
        runBlocking { repository.saveMathWidgetsForPages(noteId, DEFAULT_NOTE_BRANCH_ID, setOf(pageId), listOf(placed)) }
        val toolbar = showMathPageOnToolbar()
        try {
            openNote(noteId)
            compose.waitUntil(20_000) { canvasPreparedFunctionCounts().any { (it ?: 0) > 0 } }
            waitCanvasCurveShown()
            assertEquals(CANVAS_FUNCTION, savedCanvasMath(noteId).single().function().rawInput)
            // No math editor: no toolbar control and no editor form anywhere on the note page.
            assertTrue(compose.onAllNodesWithTag("canvas-action-math-editor").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText(label(R.string.math_add_to_page)).fetchSemanticsNodes().isEmpty())
            screenshot("1-note-page.png")
            // The math-page action opens the workspace, where math is edited.
            tapNode(compose.onNodeWithTag(AutomationTags.canvasActionMathPage))
            waitText(R.string.math_toolbar_function)
            screenshot("2-workspace.png")
        } finally {
            restoreToolbar(toolbar)
        }
    }
}
