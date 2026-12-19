// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.automation.createFreshMainActivityComposeRule
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import com.lavacrafter.notes.data.importBlocking
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real canvas acceptance coverage for the stationary convergence contract. It relies
 * only on renderer-owned read-only diagnostics during its no-input windows.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfStationaryConvergenceDeviceTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    @Test
    fun settledAndPanStoppedViewportsConvergeWithoutFurtherInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-STATIONARY-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF stationary convergence")
        val source = File(fixture.context.cacheDir, "pdf-stationary-convergence.pdf")
        createFixture(source)
        importFixture(fixture, noteId, source)

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(
            hasClickAction() and
                SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and
                hasAnyAncestor(hasTestTag("library-entry:note:$noteId")),
            useUnmergedTree = true,
        )
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("note row should invoke its open action", action())
            }
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()

        val initial = awaitSettledSnapshot(noteId)
        awaitComplete(noteId, initial)

        // Workload B: one small pan followed by an entirely input-free convergence window.
        // Palm-safe navigation needs sustained MOVE evidence across real frames: a whole
        // gesture injected in one performTouchInput block is admitted as no navigation.
        surface.performTouchInput {
            down(center)
            moveBy(Offset(0f, -24f), delayMillis = 40L)
        }
        repeat(3) { surface.performTouchInput { moveBy(Offset(0f, -24f), delayMillis = 40L) } }
        surface.performTouchInput {
            advanceEventTime(120L)
            up()
        }
        val panReleasedAt = SystemClock.elapsedRealtime()
        val afterPan = awaitSettledSnapshot(
            noteId = noteId,
            notBeforeUptimeMs = panReleasedAt,
            newerThanDemandRevision = initial.demandRevision,
        )
        awaitComplete(noteId, afterPan)

        val final = requireNotNull(DebugTestDiagnostics.latestPdfRenderSnapshot(noteId))
        assertExactHighConvergence(final)
        assertEquals(0L, final.protectedEvictionAttemptCount)
        DebugTestDiagnostics.record(
            fixture.context,
            TestRun.runId,
            testId,
            "pdf",
            "stationary-converged",
            mapOf(
                "pageIndex" to final.pageIndex,
                "viewportGeneration" to final.viewportGeneration,
                "effectiveScale" to final.effectiveScale,
                "demandRevision" to final.demandRevision,
                "visibleTileCount" to final.visibleTileCount,
                "protectedEvictionAttemptCount" to final.protectedEvictionAttemptCount,
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-stationary-convergence")
    }

    private fun awaitSettledSnapshot(
        noteId: Long,
        notBeforeUptimeMs: Long = Long.MIN_VALUE,
        newerThanDemandRevision: Long? = null,
    ): PdfRenderDebugSnapshot {
        var result: PdfRenderDebugSnapshot? = null
        var last: PdfRenderDebugSnapshot? = null
        composeRule.waitUntil(10_000L) {
            val snapshot = DebugTestDiagnostics.pdfRenderSnapshots(noteId)
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
            last = snapshot
            if (snapshot != null &&
                snapshot.observedUptimeMs >= notBeforeUptimeMs &&
                snapshot.motionState == PdfViewportMotionState.SETTLED.name &&
                snapshot.viewportGeneration != null &&
                (newerThanDemandRevision == null ||
                    (snapshot.demandRevision ?: Long.MIN_VALUE) > newerThanDemandRevision) &&
                snapshot.effectiveScale != null &&
                isCurrentDemandSnapshot(snapshot) &&
                isExactHighConverged(snapshot)
            ) {
                result = snapshot
                true
            } else {
                false
            }
        }
        assertTrue(
            "No settled PDF snapshot; last=$last",
            result != null,
        )
        return requireNotNull(result)
    }

    private fun awaitComplete(noteId: Long, settled: PdfRenderDebugSnapshot) {
        composeRule.waitUntil(10_000L) {
            DebugTestDiagnostics.pdfRenderSnapshots(noteId)
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                ?.let { snapshot ->
                        snapshot.observedUptimeMs >= settled.observedUptimeMs &&
                        snapshot.motionState == PdfViewportMotionState.SETTLED.name &&
                        isCurrentDemandSnapshot(snapshot) &&
                        isExactHighConverged(snapshot)
                } == true
        }
    }

    private fun isExactHighConverged(snapshot: PdfRenderDebugSnapshot): Boolean =
        snapshot.visibleTileCount > 0 &&
            snapshot.cachedVisibleTileCount == snapshot.visibleTileCount &&
            snapshot.missingVisibleTileCount == 0 &&
            (snapshot.coordinatorVisibleRequiredCount ?: 0) > 0 &&
            snapshot.coordinatorMissingVisibleCount == 0 &&
            (snapshot.highCacheEntries ?: 0) > 0 &&
            snapshot.drawnExactHighTileCount == snapshot.visibleTileCount &&
            snapshot.drawnHighBucketPermille == snapshot.targetHighBucketPermille &&
            (snapshot.terminalVisibleFailureCount ?: 0) == 0 &&
            snapshot.pressureReplanAwaitingRepublish == false &&
            snapshot.qualityDegraded == false &&
            (snapshot.allocatorCapBytes ?: 0L) > 0L &&
            (snapshot.allocatorGrantedBytes ?: Long.MAX_VALUE) <= (snapshot.allocatorCapBytes ?: -1L)

    private fun isCurrentDemandSnapshot(snapshot: PdfRenderDebugSnapshot): Boolean =
        snapshot.demandRevision != null &&
            snapshot.coordinatorDemandRevision == snapshot.demandRevision &&
            snapshot.demandViewportGeneration == snapshot.viewportGeneration

    private fun assertExactHighConvergence(snapshot: PdfRenderDebugSnapshot) {
        assertTrue("Stationary PDF must describe the current demand: $snapshot", isCurrentDemandSnapshot(snapshot))
        assertTrue("Stationary PDF must present exact HIGH: $snapshot", isExactHighConverged(snapshot))
    }

    private fun importFixture(fixture: DeviceTestFixture, noteId: Long, source: File) {
        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val pageStore = com.lavacrafter.notes.data.TestPageList(fixture.fileStore)
        val result = requireNotNull(
            PdfImportService(
                context = fixture.context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageStore = com.lavacrafter.notes.data.BranchPageStore(fixture.fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf),
                readPageList = { _, _ -> null },
            ).importBlocking(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0),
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
                    "PDF page ${index + 1}",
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
