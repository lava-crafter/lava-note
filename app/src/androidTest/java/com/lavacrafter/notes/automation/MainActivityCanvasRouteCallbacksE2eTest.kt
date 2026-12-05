// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.scene.CanvasDocumentContentView
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Callbacks in the canvas route that read the viewport must read the current value when they run, not the value of
 * the last composition. Each test pulls past the bottom of the last
 * page with a finger, which only adds a page when the release callback sees the last page as current, and then uses a
 * second callback that must see the new page as current after the scroll to it:
 * - reading mode opens on the current page;
 * - the math workspace return target carries the current page, so the embed lands on it and is visible.
 */
@LargeTest
class MainActivityCanvasRouteCallbacksE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()
    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) }
        }
    }

    @Test
    fun pullPastTheLastPageAddsOnePageAndReadingOpensOnIt() {
        val fixture = DeviceTestFixture()
        val testId = "ROUTE-CALLBACKS-E2E-01"
        val noteId = openSeededNote(fixture, testId)

        pullUntilAPageIsAdded(fixture, noteId)

        composeRule.onNodeWithContentDescription(moreOptionsLabel()).performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:reading-mode").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lava-menu-item:reading-mode").performClick()
        val expected = "$ADDED_PAGE_COUNT / $ADDED_PAGE_COUNT"
        // The reading surface states the page position; the page indicator is hidden with the controls.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reading-surface").fetchSemanticsNodes().singleOrNull()
                ?.config?.getOrNull(SemanticsProperties.StateDescription) == expected
        }
        // A centre tap shows the controls once the double tap timeout has passed.
        composeRule.onNodeWithTag("reading-surface").performTouchInput { click(center) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reading-action-exit").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("reading-page-indicator").assertTextEquals(expected)
        composeRule.onNodeWithTag("reading-action-exit").performClick()
        fixture.writeStateSnapshot(TestRun.runId, testId, "route-callbacks-reading")
    }

    @Test
    fun mathEmbedFromTheCanvasLandsOnTheCurrentPageAndIsVisible() {
        val fixture = DeviceTestFixture()
        val testId = "ROUTE-CALLBACKS-E2E-02"
        val noteId = openSeededNote(fixture, testId)

        pullUntilAPageIsAdded(fixture, noteId)
        val newPageId = fixture.pageIds(noteId).last()

        composeRule.onNodeWithContentDescription(moreOptionsLabel()).performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:math-workspace").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lava-menu-item:math-workspace").performClick()
        val embed = text(R.string.math_toolbar_embed)
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithText(embed).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("math_paper_canvas").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(embed).performClick()
        composeRule.onNodeWithTag("math_paper_canvas").performTouchInput {
            down(Offset(width * 0.35f, height * 0.35f))
            repeat(8) { moveBy(Offset(width * 0.3f / 8f, height * 0.3f / 8f), delayMillis = 16L) }
            up()
        }
        composeRule.onNodeWithText(text(R.string.math_confirm)).performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                fixture.mathWidgets(noteId).isNotEmpty()
        }
        val widget = fixture.mathWidgets(noteId).single()
        assertTrue(
            "embed page id ${widget.notePageId} / index, expected the added page $newPageId (index ${ADDED_PAGE_COUNT - 1})",
            widget.matchesCanvasNotePage(newPageId, ADDED_PAGE_COUNT - 1),
        )
        composeRule.waitUntil(timeoutMillis = 10_000L) { visibleOnSurface(widget.id) }
        fixture.writeStateSnapshot(TestRun.runId, testId, "route-callbacks-math")
    }

    private fun openSeededNote(fixture: DeviceTestFixture, testId: String): Long {
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Route callbacks note", pageCount = SEEDED_PAGE_COUNT)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithContentDescription(moreOptionsLabel()).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        return noteId
    }

    /**
     * Finger drags upward, each held still before release so it does not fling. Drags before the bottom only pan;
     * the first drag that pulls past the bottom of the last page adds exactly one page and scrolls to it.
     */
    private fun pullUntilAPageIsAdded(fixture: DeviceTestFixture, noteId: Long) {
        var drags = 0
        while (fixture.pageCount(noteId) == SEEDED_PAGE_COUNT && drags < MAX_DRAGS) {
            composeRule.onAllNodesWithTag("canvas-surface")[0].performTouchInput {
                down(Offset(width * 0.5f, height * 0.8f))
                repeat(12) { moveBy(Offset(0f, -height * 0.6f / 12f), delayMillis = 16L) }
                advanceEventTime(300L)
                up()
            }
            composeRule.waitForIdle()
            drags++
        }
        assertEquals("pages after $drags drags", ADDED_PAGE_COUNT, fixture.pageCount(noteId))
        assertTrue("the first drag cannot reach the bottom of page $SEEDED_PAGE_COUNT (drags=$drags)", drags >= 2)
        awaitSettledViewport(fixture, noteId)
        assertEquals("only one page is added", ADDED_PAGE_COUNT, fixture.pageCount(noteId))
    }

    /** The persisted viewport is written on settle; three equal reads 300 ms apart mean the scroll to the page ended. */
    private fun awaitSettledViewport(fixture: DeviceTestFixture, noteId: Long) {
        var last: CanvasViewportSnapshot? = null
        var stableReads = 0
        val deadline = System.currentTimeMillis() + 15_000L
        while (stableReads < 3 && System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            val current = runBlocking {
                fixture.database.workspaceDao().getNoteLastSession(noteId)
                    ?.let { WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport }
            }
            stableReads = if (current != null && current == last) stableReads + 1 else 0
            last = current
            Thread.sleep(300L)
        }
        assertTrue("viewport did not settle", stableReads >= 3)
    }

    private fun visibleOnSurface(widgetId: Long): Boolean {
        var visible = false
        composeRule.runOnUiThread {
            val view = findDocumentContentView(composeRule.activity.window.decorView) ?: return@runOnUiThread
            val bounds = view.mathWidgetScreenBounds(widgetId) ?: return@runOnUiThread
            visible = RectF.intersects(bounds, RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()))
        }
        return visible
    }

    private fun findDocumentContentView(root: View): CanvasDocumentContentView? {
        if (root is CanvasDocumentContentView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findDocumentContentView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)

    private companion object {
        const val SEEDED_PAGE_COUNT = 3
        const val ADDED_PAGE_COUNT = 4
        const val MAX_DRAGS = 20
    }
}
