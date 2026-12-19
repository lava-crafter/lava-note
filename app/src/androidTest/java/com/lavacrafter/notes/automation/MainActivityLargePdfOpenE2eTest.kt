// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DocumentPageDemandDebugDiagnostics
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import com.lavacrafter.notes.data.WorkspaceBackAction
import com.lavacrafter.notes.data.importBlocking
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Opens a PDF of [PAGE_COUNT] pages, leaves it and opens it again. The main thread must keep up, and no
 * more pages than fit on a screen may be asked for. Whenever the main thread is stuck, its stack is logged
 * under [TAG].
 *
 * The freeze this guards against also needed the note to load before the toolbar was measured, which depends
 * on timing: passing here does not prove that order was met.
 */
@LargeTest
@OptIn(ExperimentalSerializationApi::class)
class MainActivityLargePdfOpenE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private val fixture = DeviceTestFixture()
    private val preferences = AppPreferences(fixture.context)
    private var originalBackAction: WorkspaceBackAction? = null
    private var backActionRead = false

    @After
    fun restoreBackAction() {
        if (backActionRead) runBlocking { preferences.setWorkspaceBackAction(originalBackAction) }
    }

    @Test
    fun reopeningAtTheFirstPageKeepsTheMainThreadFree() = openRepeatedly("LARGE-PDF-TOP", saved = null)

    @Test
    fun reopeningDeepInTheDocumentKeepsTheMainThreadFree() =
        openRepeatedly("LARGE-PDF-DEEP", saved = CanvasViewportSnapshot(scale = 2f, originX = 0.0, originY = 300 * 800.0))

    private fun openRepeatedly(testId: String, saved: CanvasViewportSnapshot?) {
        fixture.reset(TestRun.runId, testId)
        originalBackAction = runBlocking { preferences.workspaceBackAction.first() }
        backActionRead = true
        runBlocking { preferences.setWorkspaceBackAction(WorkspaceBackAction.CloseFocusedTab) }
        val noteId = seedLargePdf(testId)
        if (saved != null) savePosition(noteId, saved)

        val problems = mutableListOf<String>()
        repeat(ROUNDS) { round ->
            DocumentPageDemandDebugDiagnostics.clear()
            composeRule.waitUntil(30_000L) { exists("library-entry:note:$noteId") }
            val watch = MainThreadWatch("$testId round=$round").apply { start() }
            val loadedMs: Long
            val readyMs: Long
            try {
                val began = SystemClock.uptimeMillis()
                composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
                composeRule.waitUntil(120_000L) { exists("canvas-surface") && !exists("canvas-note-loading") }
                loadedMs = SystemClock.uptimeMillis() - began
                composeRule.waitUntil(60_000L) {
                    DocumentPageDemandDebugDiagnostics.snapshotsForNote(noteId).any { it.readyPageIds.isNotEmpty() }
                }
                readyMs = SystemClock.uptimeMillis() - began
                // Not a sleep: delays in the app run on the test clock, which only advances while waiting here.
                val settleFrom = SystemClock.uptimeMillis()
                composeRule.waitUntil(SETTLE_MS * 4) { SystemClock.uptimeMillis() - settleFrom >= SETTLE_MS }
                composeRule.waitForIdle()
            } finally {
                watch.finish()
            }
            val longestStallMs = watch.longestStallMs()
            val pagePixels = pagePixelsOnScreen()
            val demands = DocumentPageDemandDebugDiagnostics.snapshotsForNote(noteId)
            val mostPages = demands.maxOf { it.visiblePageIds.size }
            // Page ids follow page order in a fresh import.
            val firstVisiblePageId = demands.last().visiblePageIds.minOrNull()

            InstrumentationRegistry.getInstrumentation().uiAutomation
                .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            composeRule.waitUntil(60_000L) { exists("library-entry:note:$noteId") }
            Log.i(TAG, "result $testId round=$round loadedMs=$loadedMs readyMs=$readyMs " +
                "longestStallMs=$longestStallMs mostPages=$mostPages pagePixels=$pagePixels " +
                "firstVisiblePageId=$firstVisiblePageId")
            if (longestStallMs > MAX_STALL_MS) problems += "round $round: main thread stuck for $longestStallMs ms"
            if (mostPages > MAX_VISIBLE_PAGES) problems += "round $round: $mostPages pages asked for at once"
            // Only the first round: whether later ones come back to the same place is another test's concern.
            if (saved != null && round == 0 && (firstVisiblePageId ?: 0L) < MIN_DEEP_PAGE_ID) {
                problems += "round 0: opened at page id $firstVisiblePageId, not deep in the document"
            }
            if (pagePixels < MIN_PAGE_PIXELS) problems += "round $round: the page is not drawn ($pagePixels pixels)"
        }
        assertEquals(emptyList<String>(), problems)
    }

    private fun exists(tag: String): Boolean = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Sampled pixels of the middle of the screen in [PAGE_COLOR], which nothing but the pages has. */
    private fun pagePixelsOnScreen(): Int {
        val shot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            .copy(Bitmap.Config.ARGB_8888, false)
        var count = 0
        for (y in shot.height / 4 until shot.height * 3 / 4 step 3) for (x in shot.width / 4 until shot.width * 3 / 4 step 3) {
            val pixel = shot.getPixel(x, y)
            val distance = maxOf(
                abs(Color.red(pixel) - Color.red(PAGE_COLOR)),
                abs(Color.green(pixel) - Color.green(PAGE_COLOR)),
                abs(Color.blue(pixel) - Color.blue(PAGE_COLOR)),
            )
            if (distance <= COLOR_TOLERANCE) count++
        }
        return count
    }

    private fun savePosition(noteId: Long, viewport: CanvasViewportSnapshot) = runBlocking {
        fixture.database.workspaceDao().upsertNoteLastSession(
            NoteLastSessionEntity(
                noteId,
                System.currentTimeMillis(),
                WorkspaceSnapshotCodec.encodeTabViewState(PaneDocumentViewState(canvasViewport = viewport)),
            ),
        )
    }

    private fun seedLargePdf(testId: String): Long {
        val noteId = fixture.seedNote(TestRun.runId, testId, "Large PDF")
        val source = File(fixture.context.cacheDir, "generated-large.pdf")
        generatePdf(source)
        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val imported = PdfImportService(
            context = fixture.context,
            fileStore = fixture.fileStore,
            pageMetadataStore = metadataStore,
            branchPageContentStore = BranchPageContentStore(fixture.context, fixture.fileStore, metadataStore, ProtoBuf),
            readPageList = { _, _ -> null },
        ).importBlocking(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0)
        assertEquals(PAGE_COUNT, imported?.insertedPageCount)
        assertTrue(source.delete())
        return noteId
    }

    private fun generatePdf(destination: File) {
        val document = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
            repeat(PAGE_COUNT) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(PAGE_COLOR)
                repeat(30) { line -> page.canvas.drawText("Page ${index + 1}, line $line of some text", 40f, 60f + line * 24f, paint) }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    /** Pings the main thread and logs where it is while a ping stays unanswered. */
    private class MainThreadWatch(private val label: String) : Thread("main-thread-watch") {
        private val handler = Handler(Looper.getMainLooper())
        private val longest = AtomicLong(0L)
        @Volatile private var stopped = false

        override fun run() {
            while (!stopped) {
                val sentAt = SystemClock.uptimeMillis()
                val answeredAt = AtomicLong(0L)
                // At the front, so the delay is one message's length and not a queue of short ones.
                handler.postAtFrontOfQueue { answeredAt.set(SystemClock.uptimeMillis()) }
                var loggedAt = 0L
                while (answeredAt.get() == 0L && !stopped) {
                    sleep(10L)
                    val waited = SystemClock.uptimeMillis() - sentAt
                    if (waited >= REPORT_STALL_MS && waited - loggedAt >= REPORT_STALL_MS) {
                        loggedAt = waited
                        val stack = Looper.getMainLooper().thread.stackTrace.take(40).joinToString("\n  ")
                        Log.w(TAG, "stuck $label for $waited ms at\n  $stack")
                    }
                }
                val end = answeredAt.get().takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                longest.accumulateAndGet(end - sentAt, ::maxOf)
                sleep(20L)
            }
        }

        fun finish() {
            stopped = true
            join()
        }

        fun longestStallMs(): Long = longest.get()
    }

    private companion object {
        const val TAG = "LargePdfOpenE2E"
        const val PAGE_COUNT = 520
        const val ROUNDS = 4
        const val SETTLE_MS = 4_000L
        const val REPORT_STALL_MS = 300L
        const val MAX_STALL_MS = 2_000L
        const val MAX_VISIBLE_PAGES = 20
        const val MIN_PAGE_PIXELS = 500
        const val MIN_DEEP_PAGE_ID = 100L
        const val COLOR_TOLERANCE = 24
        val PAGE_COLOR = Color.rgb(255, 0, 255)
    }
}
