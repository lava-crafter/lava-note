// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Color
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The sidebar's page list in the real app, for a long note of which the editor loads only the first pages. */
@LargeTest
class MainActivityPageThumbnailE2eTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val fixture = DeviceTestFixture()

    @Test
    fun pagesFarFromTheOpenOneShowTheirInk() {
        val noteId = seedLongNote("THUMBNAIL-FAR-01")
        val pages = fixture.pageIds(noteId)
        openNoteAndSidebar(noteId)
        val list = composeRule.onNodeWithTag("pages-list")
        // The page without ink gives what the frame, the button and the label count for.
        list.performScrollToNode(hasTestTag("page-thumbnail:${pages[BLANK]}"))
        // Not a sleep: the thumbnail is drawn by coroutines on the test's clock.
        runCatching { composeRule.waitUntil(2_000L) { false } }
        val blank = darkPixels(pages[BLANK])
        for (index in listOf(BLANK + 1, PAGES - 1)) {
            list.performScrollToNode(hasTestTag("page-thumbnail:${pages[index]}"))
            val shown = runCatching { composeRule.waitUntil(8_000L) { darkPixels(pages[index]) > blank + 500 } }.isSuccess
            Log.i(TAG, "page=$index shown=$shown dark=${darkPixels(pages[index])} blank=$blank")
            assertTrue("page $index shows no ink", shown)
        }
    }

    private fun seedLongNote(testId: String): Long {
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Long note", pageCount = PAGES)
        runBlocking {
            val dao = fixture.database.noteDao()
            dao.updateNote(requireNotNull(dao.getNoteById(noteId)).copy(canvasWidth = 794f, canvasHeight = 1123f, canvasPageHeight = 1123f))
        }
        fixture.writeStrokes(noteId, fixture.pages(noteId).filter { it.pageIndex != BLANK }.flatMap { page ->
            (0 until STROKES_PER_PAGE).map { i ->
                val x = 80f + (i % 5) * 120f
                val y = 100f + (i / 5) * 40f
                StrokeData(
                    id = 10_000 + page.pageIndex * 1_000 + i,
                    points = (0..15).map { PointData(x + it * 6f, y + (it % 4) * 6f, 0.7f, it * 12L) },
                    color = Color.BLACK, width = 8f, toolType = 0,
                    pageIndex = page.pageIndex, pageId = page.pageId, coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            }
        })
        return noteId
    }

    private fun openNoteAndSidebar(noteId: Long) {
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.canvas_toggle_sidebar)).performClick()
        composeRule.waitUntil(5_000L) { composeRule.onAllNodesWithTag("pages-list").fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
    }

    private fun darkPixels(pageId: Long): Int {
        val picture = composeRule.onNodeWithTag("page-thumbnail:$pageId").captureToImage().asAndroidBitmap()
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        return pixels.count { Color.red(it) < 110 && Color.green(it) < 110 && Color.blue(it) < 110 }
    }

    private companion object {
        const val TAG = "PageThumbnailE2e"
        const val PAGES = 40
        const val BLANK = 20
        const val STROKES_PER_PAGE = 120
    }
}
