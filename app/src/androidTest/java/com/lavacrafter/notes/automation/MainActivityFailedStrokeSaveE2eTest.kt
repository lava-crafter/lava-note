// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Strokes written in the real canvas while every append to the note's logs fails, as it would on a
 * full disk: they stay on the canvas, the app says so, and they are saved once writing works again.
 */
@LargeTest
class MainActivityFailedStrokeSaveE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private val fixture = DeviceTestFixture()
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val failures = AtomicInteger()
    private var noteId = 0L

    /** The one the canvas uses; a new repository would know nothing of what is not saved. */
    private val appRepository
        get() = (fixture.context.applicationContext as LavaNoteApplication).appContainer.noteContentRepository

    @After
    fun stopFailing() {
        StorageWriteProbe.observer = null
        // Nothing of a failed run may be left for the app's retry to write during the next test.
        if (noteId != 0L) runCatching { runBlocking { appRepository.retryUnsavedStrokes(noteId) } }
    }

    @Test
    fun unsavedStrokesStayOnTheCanvasAndTheRetryButtonSavesThem() {
        writeWhileSavingFails("FAILED-STROKE-SAVE-E2E-01")
        screenshot("notice")

        composeRule.onNodeWithTag(AutomationTags.canvasActionToggleSidebar).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("canvas-sidebar-action-show-pages").let { tabs ->
            if (tabs.fetchSemanticsNodes().isNotEmpty()) tabs[0].performClick()
        }
        // In a narrow window the sidebar is a sheet along the bottom: the notice rises above it
        // instead of covering the page actions in it.
        if (composeRule.onAllNodesWithTag(AutomationTags.canvasSidebarHandle).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.waitUntil(5_000L) {
                val notice = composeRule.onNodeWithTag(NOTICE).fetchSemanticsNode().boundsInRoot
                val sheet = composeRule.onNodeWithTag(AutomationTags.canvasSidebar).fetchSemanticsNode().boundsInRoot
                notice.bottom <= sheet.top
            }
            screenshot("notice-above-sheet")
        }
        val pages = fixture.pageIds(noteId)

        // A copy would miss the strokes the user sees on the page, so there is none.
        duplicatePage(pages.first())
        SystemClock.sleep(3_000L)
        assertEquals("no page is copied", pages, fixture.pageIds(noteId))

        // Going to another page applies what is on disk to the canvas; the strokes are not there.
        scrollTo(pages.last())
        click(hasTestTag("page-thumbnail:${pages.last()}"))
        composeRule.waitUntil(15_000L) { onUi { pages.last() in canvasState().materializedPageIds() } }
        SystemClock.sleep(1_000L)
        assertEquals("strokes on the canvas", 2, strokesOnCanvas())
        assertEquals("strokes of a reopened note", 2, strokesRead(appRepository, pages.first()))
        assertEquals("strokes on disk", 0, fixture.strokeCount(noteId))

        StorageWriteProbe.observer = null
        click(hasTestTag("unsaved-strokes-action-retry"))
        assertAllSaved(timeoutMillis = 10_000L)
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, "FAILED-STROKE-SAVE-E2E-01", "failed-stroke-save", "saved",
            mapOf("noteId" to noteId, "failures" to failures.get()))
    }

    @Test
    fun theAppSavesThemByItselfOnceWritingWorks() {
        writeWhileSavingFails("FAILED-STROKE-SAVE-E2E-02")
        StorageWriteProbe.observer = null
        // Retries are at most 30 seconds apart.
        assertAllSaved(timeoutMillis = 45_000L)
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, "FAILED-STROKE-SAVE-E2E-02", "failed-stroke-save", "saved",
            mapOf("noteId" to noteId, "failures" to failures.get()))
    }

    private fun writeWhileSavingFails(testId: String) {
        fixture.reset(TestRun.runId, testId)
        noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Failed stroke save", pageCount = 3)
        openNote()
        assertNoNotice()

        val noteDir = fixture.fileStore.noteDir(noteId).canonicalFile
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.APPEND && event.phase == StorageWritePhase.BEFORE &&
                event.file.canonicalFile.startsWith(noteDir)
            ) {
                failures.incrementAndGet()
                throw IOException("no space left on device (test)")
            }
        }
        val surface = canvasScreenBounds()
        repeat(2) { index ->
            val y = surface.top + surface.height * (0.25f + index * 0.08f)
            // The first page is centred in landscape; stay well inside it.
            injectStylus(Offset(surface.left + surface.width * 0.42f, y), Offset(surface.left + surface.width * 0.58f, y))
        }
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag(NOTICE).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitUntil(10_000L) { strokesOnCanvas() == 2 }
        assertTrue(failures.get() > 0)
        assertTrue(appRepository.hasUnsavedStrokes(noteId))
        assertEquals("strokes on disk", 0, fixture.strokeCount(noteId))
    }

    private fun assertAllSaved(timeoutMillis: Long) {
        composeRule.waitUntil(timeoutMillis) { composeRule.onAllNodesWithTag(NOTICE).fetchSemanticsNodes().isEmpty() }
        assertTrue(!appRepository.hasUnsavedStrokes(noteId))
        assertEquals("strokes on the canvas", 2, strokesOnCanvas())
        assertEquals("strokes in the stored pages", 2, fixture.strokeCount(noteId))
        assertEquals(
            "strokes on the first page, read by a new repository", 2,
            strokesRead(NoteContentRepository(fixture.context, StrokeManager()), fixture.pageIds(noteId).first()),
        )
    }

    private fun assertNoNotice() = assertTrue(composeRule.onAllNodesWithTag(NOTICE).fetchSemanticsNodes().isEmpty())

    /** The document the open canvas draws. */
    private fun canvasState(): CanvasDocumentState =
        ViewModelProvider(
            composeRule.activity,
            (composeRule.activity.application as LavaNoteApplication).appContainer.viewModelFactory,
        )[WorkspaceViewModel::class.java]
            .sessionRegistry.documentState(noteId).branchDocumentState(branch)

    private fun strokesOnCanvas(): Int = onUi { canvasState().snapshotCurrentStrokes().size }

    private fun <T> onUi(block: () -> T): T = composeRule.runOnUiThread(block)

    private fun strokesRead(repository: NoteContentRepository, pageId: Long): Int = runBlocking {
        val session = repository.openDocumentSession(noteId, branch)
        try {
            session.updateDemand(
                DocumentPageDemand("test", setOf(pageId), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0),
            ).readyPages.single().strokes.size
        } finally {
            session.close()
        }
    }

    private fun duplicatePage(pageId: Long) {
        scrollTo(pageId)
        composeRule.onNodeWithTag("page-thumbnail:$pageId").performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitUntil(5_000L) { composeRule.onAllNodesWithTag("lava-menu-item:duplicate").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("lava-menu-item:duplicate").performClick()
    }

    private fun scrollTo(pageId: Long) {
        composeRule.waitUntil(10_000L) { composeRule.onAllNodesWithTag("pages-list").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page-thumbnail:$pageId"))
    }

    /** Through semantics: the notice may cover part of the sidebar on a small screen. */
    private fun click(matcher: SemanticsMatcher) {
        composeRule.onNode(matcher).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openNote() {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("canvas-note-loading").fetchSemanticsNodes().isEmpty()
        }
    }

    private data class ScreenRect(val left: Float, val top: Float, val width: Float, val height: Float)

    private fun canvasScreenBounds(): ScreenRect {
        val bounds = composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().first().boundsInWindow
        val origin = IntArray(2)
        onUi { composeRule.activity.window.decorView.getLocationOnScreen(origin) }
        return ScreenRect(bounds.left + origin[0], bounds.top + origin[1], bounds.width, bounds.height)
    }

    private fun injectStylus(from: Offset, to: Offset) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = from.x + (to.x - from.x) * step / 12f
                y = from.y + (to.y - from.y) * step / 12f
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
                size = 0.1f
            }
            val event = MotionEvent.obtain(downTime, downTime + step * 12L, action, 1, arrayOf(properties), arrayOf(coordinates),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
        }
        SystemClock.sleep(200L)
    }

    private fun screenshot(name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(fixture.context.filesDir, "test-artifacts/failed-stroke-save-$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private companion object {
        const val NOTICE = "unsaved-strokes-notice"
    }
}
