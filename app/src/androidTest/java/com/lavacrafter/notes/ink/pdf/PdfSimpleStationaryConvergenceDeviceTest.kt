package com.lavacrafter.notes.ink.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real canvas acceptance coverage for the Phase 6.1 stationary convergence contract. It relies
 * only on renderer-owned read-only diagnostics during its no-input windows.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfSimpleStationaryConvergenceDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun selectSimpleRenderer() {
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)
    }

    @After
    fun restoreRendererMode() {
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)
    }

    @Test
    fun settledAndPanStoppedViewportsConvergeWithoutFurtherInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-SIMPLE-STATIONARY-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Simple stationary convergence")
        val source = File(fixture.context.cacheDir, "pdf-simple-stationary-convergence.pdf")
        createFixture(source)
        importFixture(fixture, noteId, source)

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("note-card:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("note-card:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()

        val initial = awaitSettledSnapshot(noteId)
        awaitComplete(noteId, initial)

        // Workload B: one small pan followed by an entirely input-free convergence window.
        surface.performTouchInput {
            down(center)
            moveBy(Offset(0f, -96f), delayMillis = 180L)
            advanceEventTime(120L)
            up()
        }
        val afterPan = awaitSettledSnapshot(noteId)
        awaitComplete(noteId, afterPan)

        val final = requireNotNull(DebugTestDiagnostics.latestPdfRenderSnapshot(noteId))
        assertEquals("SIMPLE", final.rendererMode)
        assertEquals(0, final.missingVisibleTileCount)
        assertEquals(0L, final.protectedEvictionAttemptCount)
        assertTrue(final.coordinatorVisibleRequiredCount ?: 0 > 0)
        assertEquals(0, final.coordinatorMissingVisibleCount)
        assertEquals(false, final.pressureReplanAwaitingRepublish)
        DebugTestDiagnostics.record(
            fixture.context,
            TestRun.runId,
            testId,
            "pdf-simple",
            "stationary-converged",
            mapOf(
                "rendererMode" to final.rendererMode,
                "pageIndex" to final.pageIndex,
                "viewportGeneration" to final.viewportGeneration,
                "effectiveScale" to final.effectiveScale,
                "demandRevision" to final.demandRevision,
                "visibleTileCount" to final.visibleTileCount,
                "protectedEvictionAttemptCount" to final.protectedEvictionAttemptCount,
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-simple-stationary-convergence")
    }

    private fun awaitSettledSnapshot(noteId: Long): PdfRenderDebugSnapshot {
        var result: PdfRenderDebugSnapshot? = null
        var last: PdfRenderDebugSnapshot? = null
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val snapshot = DebugTestDiagnostics.pdfRenderSnapshots(noteId)
                .filter { it.rendererMode == "SIMPLE" }
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
            last = snapshot
            if (snapshot?.rendererMode == "SIMPLE" &&
                snapshot.visibleTileCount > 0 &&
                snapshot.viewportGeneration != null &&
                snapshot.effectiveScale != null
            ) {
                result = snapshot
                break
            }
            Thread.sleep(50L)
        }
        assertTrue(
            "No settled SIMPLE snapshot; last=$last",
            result != null,
        )
        return requireNotNull(result)
    }

    private fun awaitComplete(noteId: Long, settled: PdfRenderDebugSnapshot) {
        composeRule.waitUntil(10_000L) {
            DebugTestDiagnostics.pdfRenderSnapshots(noteId).any { snapshot ->
                snapshot.rendererMode == "SIMPLE" &&
                snapshot.pageIndex == settled.pageIndex &&
                    snapshot.viewportGeneration == settled.viewportGeneration &&
                    snapshot.effectiveScale == settled.effectiveScale &&
                    snapshot.missingVisibleTileCount == 0 &&
                    snapshot.coordinatorMissingVisibleCount == 0 &&
                    snapshot.protectedEvictionAttemptCount == 0L
            }
        }
    }

    private fun importFixture(fixture: DeviceTestFixture, noteId: Long, source: File) {
        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val pageStore = BranchPageContentStore(fixture.context, fixture.fileStore, metadataStore, ProtoBuf)
        val result = requireNotNull(
            PdfImportService(
                context = fixture.context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageContentStore = pageStore,
            ).import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0),
        )
        assertEquals(2, result.insertedPageCount)
    }

    private fun createFixture(destination: File) {
        val document = PdfDocument()
        try {
            repeat(2) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText(
                    "Simple page ${index + 1}",
                    48f,
                    84f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 60, 120); textSize = 30f },
                )
                page.canvas.drawRect(40f, 120f, 120f, 200f, Paint().apply { color = Color.RED })
                page.canvas.drawRect(492f, 590f, 572f, 670f, Paint().apply { color = Color.BLUE })
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

}
