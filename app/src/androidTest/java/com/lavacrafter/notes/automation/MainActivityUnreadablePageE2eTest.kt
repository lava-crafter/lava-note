// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * #141 PR3 (A3) in the real canvas: a note whose first page cannot be read opens without a crash
 * (a crash kills the instrumentation process and fails the run). When the legacy files can rebuild
 * the page it simply shows; when they cannot, the page shows the "cannot be read" placeholder.
 */
@LargeTest
class MainActivityUnreadablePageE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun openWithDamagedFirstPage(damageLegacyToo: Boolean, testId: String) {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Unreadable page $testId")
        val branch = DEFAULT_NOTE_BRANCH_ID
        runBlocking {
            val strokeManager = StrokeManager()
            val repository = NoteContentRepository(fixture.context, strokeManager)
            repository.loadNote(noteId, branch)
            repository.addStandardPage(noteId, branch, null)
            val first = repository.loadPageContents(noteId, branch).minBy { it.pageIndex }
            repository.appendMutations(noteId, (1..10).map { i ->
                BranchNoteMutation(
                    branch, OpType.ADD,
                    requireNotNull(strokeManager.buildStrokeFromData(StrokeData(
                        id = i,
                        points = (0..10).map { PointData(100f + it * 30f, 80f + i * 60f, 1f, 1L + it) },
                        color = 0xFF000000.toInt(), width = 4f, toolType = 0,
                        pageIndex = first.pageIndex, pageId = first.pageId,
                        coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    ))),
                )
            })
            repository.compact(noteId, branch, emptyList())
            val pageDir = File(fixture.fileStore.branchPageShardsDir(noteId, branch), first.pageId.toString())
            val generation = pageDir.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g") }
            File(generation, "strokes.snapshot").writeText("not a snapshot")
            if (damageLegacyToo) fixture.fileStore.branchSnapshotFile(noteId, branch).writeText("not a legacy snapshot")
        }
        val placeholder = fixture.context.getString(R.string.canvas_page_unreadable)

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithContentDescription(moreOptionsLabel()).fetchSemanticsNodes().isNotEmpty()
        }
        if (damageLegacyToo) {
            composeRule.waitUntil(timeoutMillis = 30_000L) {
                composeRule.onAllNodesWithText(placeholder).fetchSemanticsNodes().isNotEmpty()
            }
        } else {
            // Rebuilt from the legacy files: the page loads, so no placeholder ever appears.
            composeRule.waitUntil(timeoutMillis = 30_000L) {
                fixture.fileStore.quarantineDir(noteId).list().orEmpty().isNotEmpty()
            }
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText(placeholder).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(composeRule.onAllNodesWithContentDescription(moreOptionsLabel()).fetchSemanticsNodes().isNotEmpty())
        DebugTestDiagnostics.record(
            fixture.context, TestRun.runId, testId, "unreadable-page", "opened",
            mapOf("noteId" to noteId, "legacyDamaged" to damageLegacyToo),
        )
    }

    @Test fun firstPageRebuiltFromLegacyOpensNormally() = openWithDamagedFirstPage(false, "UNREADABLE-PAGE-E2E-01")
    @Test fun firstPageNoCopyCanRebuildShowsPlaceholder() = openWithDamagedFirstPage(true, "UNREADABLE-PAGE-E2E-02")
}
