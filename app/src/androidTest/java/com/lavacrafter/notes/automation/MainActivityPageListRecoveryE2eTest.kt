// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.previousFile
import com.lavacrafter.notes.manager.StrokeManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A note whose page manifest and `manifest.bin.prev` are both unreadable opens to a dialog with
 * three choices: go back, copy the note as it is and then recover it, or recover it directly. The
 * recovery lists the pages by ID with default settings, each keeping its ink.
 */
@LargeTest
class MainActivityPageListRecoveryE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val fixture = DeviceTestFixture()
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val title = "Page list recovery"

    private class Damaged(val noteId: Long, val pageIds: List<Long>, val strokes: Int)

    /** Three pages with ink on the first, in the page store, then both manifests damaged. */
    private fun damagedNote(testId: String): Damaged = wholeNote(testId, pageCount = 3).also(::damageManifests)

    private fun damageManifests(note: Damaged) {
        val manifest = fixture.fileStore.branchPageManifestFile(note.noteId, branch)
        manifest.writeText("damaged")
        previousFile(manifest).writeText("damaged too")
    }

    private fun wholeNote(testId: String, pageCount: Int): Damaged {
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, title, pageCount = pageCount)
        val strokes = fixture.seedStrokes(
            noteId,
            List(4) { index -> listOf(Offset(100f, 100f + index * 40f), Offset(300f, 100f + index * 40f)) },
        )
        // Opening migrates the note to the page store.
        runBlocking { NoteContentRepository(fixture.context, StrokeManager()).loadNote(noteId, branch) }
        val pageIds = pageStore().readManifest(noteId, branch).pages.sortedBy { it.pageIndex }.map { it.pageId }
        return Damaged(noteId, pageIds, strokes)
    }

    private fun pageStore() = BranchPageStore(fixture.fileStore, StrokeManager(), ProtoBuf)

    private fun openToDialog(noteId: Long) {
        composeRule.waitUntil(15_000L) { exists("library-entry:note:$noteId") }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) { exists(ROOT) }
        composeRule.waitForIdle()
        // The dialog window's own fade-in is not Compose's to wait for.
        android.os.SystemClock.sleep(1_000L)
        screenshot("dialog")
    }

    /** Kept under `files/test-artifacts/`, which the device-test runner collects. */
    private fun screenshot(name: String) {
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        java.io.File(fixture.context.filesDir, "test-artifacts/page-list-recovery-$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun exists(tag: String) = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun assertRecovered(note: Damaged) {
        composeRule.waitUntil(30_000L) { !exists(ROOT) && exists("canvas-surface") }
        val manifest = pageStore().readManifest(note.noteId, branch)
        assertEquals("pages in ID order", note.pageIds.sorted(), manifest.pages.sortedBy { it.pageIndex }.map { it.pageId })
        assertTrue("default page settings", manifest.pages.all { it.background == PageContentData().background })
        val first = manifest.pages.minBy { it.pageIndex }
        val strokes = manifest.pages.sumOf { pageStore().readPageStrokeData(note.noteId, branch, it.pageId).size }
        assertEquals("every stroke kept (first page ${first.pageId})", note.strokes, strokes)
        assertTrue(
            "the damaged files are kept",
            fixture.fileStore.quarantineDir(note.noteId).listFiles().orEmpty().any { "page-store-repair" in it.name },
        )
    }

    @Test
    fun backLeavesTheNoteAsItIs() {
        val note = damagedNote("PAGE-LIST-RECOVERY-BACK")
        openToDialog(note.noteId)

        composeRule.onNodeWithTag(BACK).performClick()

        composeRule.waitUntil(15_000L) { !exists(ROOT) && !exists("canvas-surface") }
        assertEquals("damaged", fixture.fileStore.branchPageManifestFile(note.noteId, branch).readText())
        assertEquals(1, runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }.size)
    }

    @Test
    fun openAnywayRecoversThePageList() {
        val note = damagedNote("PAGE-LIST-RECOVERY-OPEN")
        openToDialog(note.noteId)

        composeRule.onNodeWithTag(OPEN_ANYWAY).performClick()

        assertRecovered(note)
        assertEquals(1, runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }.size)
    }

    @Test
    fun copyAndOpenKeepsACopyAsItWasThenRecovers() {
        val note = damagedNote("PAGE-LIST-RECOVERY-COPY")
        openToDialog(note.noteId)

        composeRule.onNodeWithTag(COPY_AND_OPEN).performClick()

        assertRecovered(note)
        val copy = runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }.single { it.id != note.noteId }
        assertEquals(composeRule.activity.getString(R.string.canvas_page_list_recovery_copy_title, title), copy.title)
        assertEquals("the copy keeps the damaged manifest", "damaged", fixture.fileStore.branchPageManifestFile(copy.id, branch).readText())
    }

    /** Pages that come into view ask for the page list again. */
    @Test
    fun aPageListDamagedWhileTheNoteIsOpenOffersTheRecovery() {
        val note = wholeNote("PAGE-LIST-RECOVERY-WHILE-OPEN", pageCount = 8)
        composeRule.waitUntil(15_000L) { exists("library-entry:note:${note.noteId}") }
        composeRule.onNodeWithTag("library-entry:note:${note.noteId}").performClick()
        composeRule.waitUntil(30_000L) { exists("canvas-surface") }
        composeRule.waitForIdle()
        damageManifests(note)

        val start = android.os.SystemClock.uptimeMillis()
        while (!exists(ROOT) && android.os.SystemClock.uptimeMillis() - start < 30_000L) {
            // Two fingers: one could draw.
            // The pager keeps neighbouring pages composed, each with its own surface.
            composeRule.onAllNodesWithTag("canvas-surface")[0].performTouchInput {
                val (left, right) = Offset(centerX - 60f, bottom - 200f) to Offset(centerX + 60f, bottom - 200f)
                down(0, left)
                down(1, right)
                repeat(10) { step ->
                    updatePointerTo(0, left - Offset(0f, (step + 1) * height * 0.06f))
                    updatePointerTo(1, right - Offset(0f, (step + 1) * height * 0.06f))
                    move()
                }
                up(0)
                up(1)
            }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag(OPEN_ANYWAY).performClick()

        assertRecovered(note)
    }

    private companion object {
        const val ROOT = "canvas-page-list-recovery-root"
        const val BACK = "canvas-page-list-recovery-action-back"
        const val COPY_AND_OPEN = "canvas-page-list-recovery-action-copy-and-open"
        const val OPEN_ANYWAY = "canvas-page-list-recovery-action-open-anyway"
    }
}
