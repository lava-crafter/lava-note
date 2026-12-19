// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.AppNotIdleException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import com.lavacrafter.notes.data.importBlocking
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugSnapshot
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fixed PDF viewport workload. It is opt-in so ordinary connected tests stay short. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfViewportPerformanceE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun importedPdfSurvivesFixedSlowFastZoomSettleAndRevisitWorkload() {
        assumeTrue(
            "PDF performance workload is opt-in",
            InstrumentationRegistry.getArguments().getString("pdfPerformance") == "true",
        )

        val fixture = DeviceTestFixture()
        val testId = "PDF-VIEWPORT-PERFORMANCE-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF viewport performance note")
        val source = File(fixture.context.cacheDir, "generated-pdf-viewport-performance.pdf")
        generatePdf(source)
        assertTrue("generated PDF must contain bytes", source.isFile && source.length() > 0L)

        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val pageStore = com.lavacrafter.notes.data.TestPageList(fixture.fileStore)
        val result = requireNotNull(
            PdfImportService(
                context = fixture.context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageStore = com.lavacrafter.notes.data.BranchPageStore(fixture.fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf),
                readPageList = { _, _ -> null },
            ).importBlocking(
                noteId = noteId,
                branchId = DEFAULT_NOTE_BRANCH_ID,
                sourceUri = Uri.fromFile(source),
                insertAtPageIndex = 0,
            )
        )
        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(PDF_PAGE_COUNT, result.insertedPageCount)
        assertEquals(PDF_PAGE_COUNT + 1, pages.size)
        assertEquals(
            PDF_PAGE_COUNT,
            pages.take(PDF_PAGE_COUNT).count { it.pageKind == NotePageKind.PDF },
        )
        record(fixture, testId, "seeded", mapOf("noteId" to noteId, "pdfPages" to PDF_PAGE_COUNT))

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        record(fixture, testId, "opened", mapOf("noteId" to noteId))

        var inputFlushTimeouts = 0
        repeat(SLOW_PANS) {
            if (!performPan(surface, -SLOW_PAN_DISTANCE_PX, 240L)) inputFlushTimeouts++
        }
        record(fixture, testId, "slow-scroll", mapOf("gestures" to SLOW_PANS, "inputFlushTimeouts" to inputFlushTimeouts))

        repeat(FAST_PANS) {
            if (!performPan(surface, -FAST_PAN_DISTANCE_PX, 0L)) inputFlushTimeouts++
        }
        record(fixture, testId, "fast-scroll", mapOf("gestures" to FAST_PANS, "inputFlushTimeouts" to inputFlushTimeouts))

        var highZoomScale = readPersistedViewportScale(fixture, noteId) ?: 1f
        var pinchCount = 0
        while (highZoomScale < MIN_ACCEPTED_HIGH_ZOOM_SCALE && pinchCount < MAX_HIGH_ZOOM_PINCHES) {
            pinchCount++
            val requestedFactor = if (highZoomScale > TARGET_HIGH_ZOOM_SCALE / PINCH_FACTOR) {
                TARGET_HIGH_ZOOM_SCALE / highZoomScale
            } else {
                PINCH_FACTOR
            }
            val completed = performPinch(surface, requestedFactor)
            Thread.sleep(PINCH_SETTLE_WAIT_MS)
            highZoomScale = awaitPersistedScaleAfterGesture(fixture, noteId, highZoomScale)
            record(
                fixture,
                testId,
                "pinch",
                mapOf(
                    "pinchIndex" to pinchCount,
                    "requestedFactor" to requestedFactor,
                    "persistentViewportScale" to highZoomScale,
                    "gestureCompleted" to completed,
                ),
            )
            if (highZoomScale > MAX_ACCEPTED_HIGH_ZOOM_SCALE) break
        }
        highZoomScale = readPersistedViewportScale(fixture, noteId) ?: highZoomScale
        val withinScaleTolerance = highZoomScale in MIN_ACCEPTED_HIGH_ZOOM_SCALE..MAX_ACCEPTED_HIGH_ZOOM_SCALE
        record(
            fixture,
            testId,
            "high-zoom-final-scale",
            mapOf(
                "targetScale" to TARGET_HIGH_ZOOM_SCALE,
                "actualScale" to highZoomScale,
                "minAcceptedScale" to MIN_ACCEPTED_HIGH_ZOOM_SCALE,
                "maxAcceptedScale" to MAX_ACCEPTED_HIGH_ZOOM_SCALE,
                "withinTolerance" to withinScaleTolerance,
                "pinchCount" to pinchCount,
                "persistentViewportScale" to highZoomScale,
            ),
        )
        if (!withinScaleTolerance) {
            record(
                fixture,
                testId,
                "benchmark-invalid",
                mapOf(
                    "benchmarkValid" to false,
                    "reason" to "representative_scale_out_of_range",
                    "actualScale" to highZoomScale,
                ),
            )
            fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-viewport-performance-e2e-invalid")
            throw AssertionError("Representative PDF scale $highZoomScale is outside the accepted range")
        }

        repeat(HIGH_ZOOM_FORWARD_PANS) {
            if (!performPan(surface, -HIGH_ZOOM_PAN_DISTANCE_PX, 280L)) inputFlushTimeouts++
        }
        val finalAnchorPanCompleted = performPan(
            surface = surface,
            verticalDistance = -SMALL_SCROLL_DISTANCE_PX,
            delayMillis = 240L,
        )
        if (!finalAnchorPanCompleted) inputFlushTimeouts++
        val inputEndedAt = android.os.SystemClock.elapsedRealtime()
        record(
            fixture,
            testId,
            "high-zoom-input-ended",
            mapOf(
                "forwardPans" to HIGH_ZOOM_FORWARD_PANS,
                "finalAnchorPan" to finalAnchorPanCompleted,
                "targetScale" to TARGET_HIGH_ZOOM_SCALE,
                "persistentViewportScale" to highZoomScale,
                "inputEndedAt" to inputEndedAt,
                "inputFlushTimeouts" to inputFlushTimeouts,
            ),
        )

        val settleWaitStartedAt = android.os.SystemClock.elapsedRealtime()
        var settledSnapshot: PdfRenderDebugSnapshot? = null
        runCatching {
            composeRule.waitUntil(timeoutMillis = WAIT_FOR_SETTLED_TIMEOUT_MS) {
                val snapshot = DebugTestDiagnostics.pdfRenderSnapshots(noteId)
                    .asSequence()
                    .filter { it.observedUptimeMs >= inputEndedAt }
                    .filter { it.isEligibleSettledSnapshot(noteId, highZoomScale) }
                    .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                if (snapshot != null
                ) {
                    settledSnapshot = snapshot
                    true
                } else {
                    false
                }
            }
        }
        val waitToSettledMs = android.os.SystemClock.elapsedRealtime() - settleWaitStartedAt
        if (settledSnapshot == null) {
            record(
                fixture,
                testId,
                "benchmark-invalid",
                mapOf(
                    "benchmarkValid" to false,
                    "reason" to "renderer_did_not_enter_settled",
                    "waitedMs" to waitToSettledMs,
                    "lastMotionState" to DebugTestDiagnostics.latestPdfRenderSnapshot(noteId)?.motionState,
                    "lastViewportGeneration" to DebugTestDiagnostics.latestPdfRenderSnapshot(noteId)?.viewportGeneration,
                    "lastDemandRevision" to DebugTestDiagnostics.latestPdfRenderSnapshot(noteId)?.demandRevision,
                    "lastEffectiveScale" to DebugTestDiagnostics.latestPdfRenderSnapshot(noteId)?.effectiveScale,
                ),
            )
            fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-viewport-performance-e2e-invalid")
            throw AssertionError("PDF renderer did not enter SETTLED within ${waitToSettledMs}ms")
        }

        val settled = requireNotNull(settledSnapshot)
        record(
            fixture,
            testId,
            "high-zoom-settled-start",
            mapOf(
                "forwardPans" to HIGH_ZOOM_FORWARD_PANS,
                "finalAnchorPan" to finalAnchorPanCompleted,
                "targetScale" to TARGET_HIGH_ZOOM_SCALE,
                "persistentViewportScale" to highZoomScale,
                "noteId" to settled.noteId,
                "pageIndex" to settled.pageIndex,
                "viewportId" to settled.viewportId,
                "viewportGeneration" to settled.viewportGeneration,
                "demandRevision" to settled.demandRevision,
                "motionState" to settled.motionState,
                "effectiveScale" to settled.effectiveScale,
                "pressureReplanCount" to settled.pressureReplanCount,
                "pressureReplanAwaitingRepublish" to settled.pressureReplanAwaitingRepublish,
                "visibleTileCount" to settled.visibleTileCount,
                "cachedVisibleTileCount" to settled.cachedVisibleTileCount,
                "missingVisibleTileCount" to settled.missingVisibleTileCount,
                "coordinatorVisibleRequiredCount" to settled.coordinatorVisibleRequiredCount,
                "coordinatorMissingVisibleCount" to settled.coordinatorMissingVisibleCount,
                "snapshotUptimeMs" to settled.observedUptimeMs,
                "inputEndedAt" to inputEndedAt,
                "waitToSettledMs" to waitToSettledMs,
                "inputFlushTimeouts" to inputFlushTimeouts,
            ),
        )
        Thread.sleep(SETTLED_OBSERVATION_MS)
        record(
            fixture,
            testId,
            "high-zoom-settled-end",
            mapOf(
                "observationWindowMs" to SETTLED_OBSERVATION_MS,
                "targetScale" to TARGET_HIGH_ZOOM_SCALE,
                "persistentViewportScale" to readPersistedViewportScale(fixture, noteId),
                "inputFlushTimeouts" to inputFlushTimeouts,
            ),
        )

        repeat(HIGH_ZOOM_REVERSE_PANS) {
            if (!performPan(surface, HIGH_ZOOM_PAN_DISTANCE_PX, 280L)) inputFlushTimeouts++
        }
        repeat(REVISIT_PANS) {
            if (!performPan(surface, -HIGH_ZOOM_PAN_DISTANCE_PX, 280L)) inputFlushTimeouts++
        }
        waitForSettled(REVISIT_SETTLED_PAUSE_MS)
        record(
            fixture,
            testId,
            "revisit-and-small-scroll",
            mapOf(
                "reversePans" to HIGH_ZOOM_REVERSE_PANS,
                "revisitPans" to REVISIT_PANS,
                "smallScroll" to performPan(surface, SMALL_SCROLL_DISTANCE_PX, 240L),
                "inputFlushTimeouts" to inputFlushTimeouts,
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-viewport-performance-e2e")
    }

    private fun waitForSettled(waitMillis: Long) {
        Thread.sleep(waitMillis)
    }

    private fun performPan(
        surface: SemanticsNodeInteraction,
        verticalDistance: Float,
        delayMillis: Long,
    ): Boolean {
        return try {
            surface.performTouchInput {
                down(center)
                val stepDelayMillis = maxOf(
                    MIN_PAN_STEP_DELAY_MS,
                    delayMillis / PAN_MOVE_STEPS,
                )
                repeat(PAN_MOVE_STEPS) {
                    moveBy(
                        Offset(0f, verticalDistance / PAN_MOVE_STEPS),
                        delayMillis = stepDelayMillis,
                    )
                }
                advanceEventTime(160L)
                up()
            }
            true
        } catch (_: AppNotIdleException) {
            false
        }
    }

    private fun performPinch(surface: SemanticsNodeInteraction, factor: Float): Boolean {
        return try {
            surface.performTouchInput {
                val anchor = center
                val initialHalfSpan = PINCH_INITIAL_HALF_SPAN_PX
                val finalHalfSpan = initialHalfSpan * factor
                down(0, anchor + Offset(-initialHalfSpan, 0f))
                down(1, anchor + Offset(initialHalfSpan, 0f))
                advanceEventTime(80L)

                // Touch navigation intentionally does not replay the movement that passes
                // palm/contact admission. Establish an active stream with a small two-finger
                // pan first, then apply the measured pinch in subsequent MOVE frames.
                val admittedAnchor = anchor + Offset(0f, PINCH_ADMISSION_PAN_PX)
                moveTo(0, admittedAnchor + Offset(-initialHalfSpan, 0f))
                advanceEventTime(PINCH_ADMISSION_WAIT_MS)
                moveTo(1, admittedAnchor + Offset(initialHalfSpan, 0f))
                advanceEventTime(PINCH_MOVE_STEP_DELAY_MS)
                repeat(PINCH_MOVE_STEPS) { step ->
                    val progress = (step + 1f) / PINCH_MOVE_STEPS
                    val halfSpan = initialHalfSpan + (finalHalfSpan - initialHalfSpan) * progress
                    moveTo(0, admittedAnchor + Offset(-halfSpan, 0f))
                    advanceEventTime(PINCH_MOVE_STEP_DELAY_MS)
                    moveTo(1, admittedAnchor + Offset(halfSpan, 0f))
                    advanceEventTime(PINCH_MOVE_STEP_DELAY_MS)
                }
                advanceEventTime(120L)
                up(1)
                up(0)
            }
            true
        } catch (_: AppNotIdleException) {
            false
        }
    }

    private fun readPersistedViewportScale(fixture: DeviceTestFixture, noteId: Long): Float? = runBlocking {
        SQLiteDatabase.openDatabase(
            fixture.context.getDatabasePath("lava_note_database").path,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { database ->
            database.query(
                "note_last_sessions",
                arrayOf("stateBlob"),
                "noteId = ?",
                arrayOf(noteId.toString()),
                null,
                null,
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                WorkspaceSnapshotCodec.decodeTabViewState(cursor.getBlob(0))?.canvasViewport?.scale
            }
        }
    }

    private fun awaitPersistedScaleAfterGesture(
        fixture: DeviceTestFixture,
        noteId: Long,
        previousScale: Float,
    ): Float {
        var observed = readPersistedViewportScale(fixture, noteId) ?: previousScale
        runCatching {
            composeRule.waitUntil(timeoutMillis = PINCH_PERSISTENCE_TIMEOUT_MS) {
                observed = readPersistedViewportScale(fixture, noteId) ?: observed
                observed > previousScale + SCALE_CHANGE_EPSILON || observed > MAX_ACCEPTED_HIGH_ZOOM_SCALE
            }
        }
        return observed
    }

    private fun record(fixture: DeviceTestFixture, testId: String, event: String, values: Map<String, Any?> = emptyMap()) {
        DebugTestDiagnostics.record(
            context = fixture.context,
            runId = TestRun.runId,
            testId = testId,
            step = "pdf-viewport-performance",
            event = event,
            values = values,
        )
    }

    private fun PdfRenderDebugSnapshot.isEligibleSettledSnapshot(
        noteId: Long,
        persistentViewportScale: Float,
    ): Boolean {
        val effectiveScaleIsEligible = effectiveScale != null && (
            effectiveScale in MIN_ACCEPTED_HIGH_ZOOM_SCALE..MAX_ACCEPTED_HIGH_ZOOM_SCALE ||
                (pressureReplanCount == 1 && !pressureReplanAwaitingRepublish)
            )
        return this.noteId == noteId &&
            motionState == "SETTLED" &&
            persistentViewportScale in MIN_ACCEPTED_HIGH_ZOOM_SCALE..MAX_ACCEPTED_HIGH_ZOOM_SCALE &&
            effectiveScaleIsEligible &&
            visibleTileCount > 4 &&
            pageIndex != null &&
            viewportId != null &&
            viewportGeneration != null &&
            demandRevision != null
    }

    private fun generatePdf(destination: File) {
        val document = PdfDocument()
        try {
            repeat(PDF_PAGE_COUNT) { index ->
                val page = document.startPage(
                    PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, index + 1).create(),
                )
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText(
                    "PDF benchmark page ${index + 1}",
                    48f,
                    84f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(30, 70, 120)
                        textSize = 32f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    },
                )
                val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(50, 120, 80)
                    style = Paint.Style.STROKE
                    strokeWidth = 8f
                }
                page.canvas.drawRect(48f, 128f, PAGE_WIDTH - 48f, PAGE_HEIGHT - 64f, border)
                val content = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(180, 60 + index * 18, 60)
                    strokeWidth = 12f
                }
                repeat(8) { line ->
                    val y = 190f + line * 58f
                    page.canvas.drawLine(96f, y, PAGE_WIDTH - 96f - line * 14f, y, content)
                }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private companion object {
        const val PDF_PAGE_COUNT = 8
        const val PAGE_WIDTH = 612
        const val PAGE_HEIGHT = 792
        const val SLOW_PANS = 2
        const val FAST_PANS = 2
        const val SLOW_PAN_DISTANCE_PX = 420f
        const val FAST_PAN_DISTANCE_PX = 620f
        const val PAN_MOVE_STEPS = 8
        const val MIN_PAN_STEP_DELAY_MS = 16L
        const val TARGET_HIGH_ZOOM_SCALE = 6.75f
        const val MIN_ACCEPTED_HIGH_ZOOM_SCALE = 6.50f
        const val MAX_ACCEPTED_HIGH_ZOOM_SCALE = 7.00f
        const val MAX_HIGH_ZOOM_PINCHES = 24
        const val PINCH_FACTOR = 1.10f
        const val PINCH_INITIAL_HALF_SPAN_PX = 110f
        const val PINCH_ADMISSION_PAN_PX = 64f
        const val PINCH_ADMISSION_WAIT_MS = 64L
        const val PINCH_MOVE_STEPS = 4
        const val PINCH_MOVE_STEP_DELAY_MS = 16L
        const val PINCH_SETTLE_WAIT_MS = 350L
        const val PINCH_PERSISTENCE_TIMEOUT_MS = 3_000L
        const val SCALE_CHANGE_EPSILON = 0.001f
        const val HIGH_ZOOM_PAN_DISTANCE_PX = 1_200f
        const val HIGH_ZOOM_FORWARD_PANS = 8
        const val HIGH_ZOOM_REVERSE_PANS = 8
        const val REVISIT_PANS = 3
        const val SMALL_SCROLL_DISTANCE_PX = 180f
        const val SETTLED_OBSERVATION_MS = 15_000L
        const val WAIT_FOR_SETTLED_TIMEOUT_MS = 5_000L
        const val REVISIT_SETTLED_PAUSE_MS = 1_000L
    }
}
