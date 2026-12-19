// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import com.lavacrafter.notes.data.importBlocking
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real-device convergence coverage for fling and scrollbar stop paths. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfFastScrollTapStopConvergenceDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun fastScrollTapStopSettlesAndCatchesUpWithoutExtraInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-FAST-TAP-STOP-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val opened = openFixture(fixture, testId, "PDF fast tap-stop convergence", "pdf-fast-tap-stop.pdf")

        val flingReleasedAt = SystemClock.elapsedRealtime()
        performFastFling(opened.surface)
        val fast = awaitSnapshot(opened.noteId, flingReleasedAt) { snapshot ->
            snapshot.motionState == PdfViewportMotionState.FAR_OR_FAST_MOVE.name &&
                snapshot.missingVisibleTileCount > 0
        }
        val fastRevision = requireNotNull(fast.demandRevision)
        record(
            fixture,
            testId,
            "fast-phase",
            mapOf(
                "fastDemandRevision" to fastRevision,
                "motionState" to fast.motionState,
                "initialMissing" to fast.missingVisibleTileCount,
                "viewportGeneration" to fast.viewportGeneration,
            ),
        )

        val tapStopAt = injectTapStop(opened)
        // No MOVE, pinch, or second tap is permitted after this stop gesture.
        record(
            fixture,
            testId,
            "tap-stop",
            mapOf(
                "tapStopAt" to tapStopAt,
            ),
        )

        val settled = awaitSettledDemand(opened.noteId, tapStopAt, fastRevision)
        recordSettled(fixture, testId, settled, fastRevision, tapStopAt)
        // A completion redraw can publish later revisions/generations of the same stopped
        // viewport. The newer exact-HIGH draw may reuse tiles rasterized by the stop demand.
        // The visible tiles may also have been rasterized under the last motion demand, just
        // before the stop demand was published; completion evidence is only recorded under the
        // then-current revision, so none exists for the stop revision although the stopped view is
        // exact HIGH. The requirement here is the stopped view catching up, so evidence is optional
        // here; the thumb-release case keeps it to prove a cold raster.
        val complete = awaitHighComplete(
            opened.noteId,
            settled,
            notBeforeUptimeMs = tapStopAt,
            completionNotBeforeUptimeMs = tapStopAt,
            completionPolicy = HighCompletionPolicy.POST_STOP_GENERATION_REVISION_RANGE,
            requireCompletionEvidence = false,
        )
        assertExactHighConvergence(complete)
        record(
            fixture,
            testId,
            "high-complete",
            mapOf(
                "finalMissing" to complete.sumOf(PdfRenderDebugSnapshot::missingVisibleTileCount),
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-fast-tap-stop-convergence")
    }

    @Test
    fun fastScrollThumbReleaseSettlesAndCatchesUpWithoutExtraInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-FAST-THUMB-RELEASE-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val opened = openFixture(fixture, testId, "PDF fast thumb-release convergence", "pdf-fast-thumb-release.pdf")

        val fastFlingStartedAt = SystemClock.elapsedRealtime()
        performFastFling(opened.surface)
        val fast = awaitSnapshot(opened.noteId, fastFlingStartedAt) { snapshot ->
            snapshot.motionState == PdfViewportMotionState.FAR_OR_FAST_MOVE.name &&
                snapshot.missingVisibleTileCount > 0
        }
        val fastRevision = requireNotNull(fast.demandRevision)
        record(
            fixture,
            testId,
            "fast-phase",
            mapOf(
                "fastDemandRevision" to fastRevision,
                "motionState" to fast.motionState,
                "initialMissing" to fast.missingVisibleTileCount,
                "viewportGeneration" to fast.viewportGeneration,
            ),
        )

        // Use the current input-space thumb geometry. A semantics query waits for the fling to
        // idle, which can consume the fast-scroll interaction window.
        val firstVisibleFastPage = DebugTestDiagnostics.pdfRenderSnapshotHistory(opened.noteId)
            .asSequence()
            .filter { it.viewportId == fast.viewportId }
            .filter { it.viewportGeneration == fast.viewportGeneration }
            .filter { it.demandRevision == fast.demandRevision }
            .mapNotNull(PdfRenderDebugSnapshot::pageIndex)
            .minOrNull() ?: requireNotNull(fast.pageIndex)
        var thumbSnapshot = DebugTestDiagnostics.latestCanvasFastScrollSnapshot(opened.noteId)
        composeRule.waitUntil(1_000L) {
            thumbSnapshot = DebugTestDiagnostics.latestCanvasFastScrollSnapshot(opened.noteId)
            thumbSnapshot?.observedUptimeMs?.let { it >= fast.observedUptimeMs } == true
        }
        val currentThumb = requireNotNull(thumbSnapshot)
        val downScreenX = opened.screenLeft + currentThumb.thumbCenterX
        val downScreenY = opened.screenTop + currentThumb.thumbCenterY
        val targetScreenX = downScreenX
        val targetScreenY = opened.screenTop + currentThumb.trackTop +
            (currentThumb.trackBottom - currentThumb.trackTop - currentThumb.thumbHeight) *
            THUMB_RELEASE_TARGET_PROGRESS + currentThumb.thumbHeight / 2f
        assertTrue("Estimated thumb DOWN must be inside canvas surface", downScreenY in opened.screenTop..opened.screenBottom)
        assertTrue("Thumb release target must be inside canvas surface", targetScreenY in opened.screenTop..opened.screenBottom)
        val thumbDragStartedAt = SystemClock.elapsedRealtime()
        injectTouchGesture(downScreenX, downScreenY, targetScreenX, targetScreenY, 168L)
        val thumbReleasedAt = SystemClock.elapsedRealtime()
        record(
            fixture,
            testId,
            "thumb-release",
            mapOf(
                "fastDemandRevision" to fastRevision,
                "fastPageIndex" to fast.pageIndex,
                "firstVisibleFastPage" to firstVisibleFastPage,
                "thumbCenterX" to downScreenX,
                "thumbCenterY" to downScreenY,
                "downScreenX" to downScreenX,
                "downScreenY" to downScreenY,
                "targetScreenX" to targetScreenX,
                "targetScreenY" to targetScreenY,
                "targetProgress" to THUMB_RELEASE_TARGET_PROGRESS,
                "thumbDragStartedAt" to thumbDragStartedAt,
                "thumbReleasedAt" to thumbReleasedAt,
            ),
        )

        // No MOVE, pinch, tap, or second gesture is permitted after thumb UP.
        val settledDeadline = thumbReleasedAt + THUMB_RELEASE_STOP_CONVERGENCE_TIMEOUT_MS
        val settled = awaitSettledDemand(
            noteId = opened.noteId,
            notBeforeUptimeMs = thumbReleasedAt,
            fastRevision = fastRevision,
            timeoutMillis = THUMB_RELEASE_STOP_CONVERGENCE_TIMEOUT_MS,
            noLaterThanUptimeMs = settledDeadline,
        )
        val settledPublishedAt = settled.maxOf(PdfRenderDebugSnapshot::observedUptimeMs)
        val stoppedPublicationMs = settledPublishedAt - thumbReleasedAt
        assertTrue(
            "Thumb release SETTLED publication exceeded 2s: ${stoppedPublicationMs}ms",
            stoppedPublicationMs in 0L..THUMB_RELEASE_STOP_CONVERGENCE_TIMEOUT_MS,
        )
        assertTrue(
            "Expected a fresh visible SETTLED demand revision",
            settled.all { snapshot ->
                snapshot.demandMotionState == PdfViewportMotionState.SETTLED.name &&
                    (snapshot.demandRevision ?: Long.MIN_VALUE) > fastRevision &&
                    (snapshot.coordinatorVisibleRequiredCount ?: 0) > 0
            },
        )
        assertTrue(
            "Thumb drag did not reach the target document region; pages=${settled.mapNotNull { it.pageIndex }}",
            settled.all { (it.pageIndex ?: -1) >= THUMB_RELEASE_MIN_PAGE_INDEX },
        )
        recordSettled(fixture, testId, settled, fastRevision, thumbReleasedAt)

        val completionDeadline = thumbReleasedAt + HIGH_COMPLETION_TIMEOUT_MS
        val complete = awaitHighComplete(
            noteId = opened.noteId,
            settled = settled,
            notBeforeUptimeMs = thumbReleasedAt,
            timeoutMillis = (completionDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L),
            noLaterThanUptimeMs = completionDeadline,
            completionPolicy = HighCompletionPolicy.SAME_GENERATION_REVISION_RANGE,
            completionNotBeforeUptimeMs = thumbDragStartedAt,
            minimumCompletionRevision = fastRevision + 1L,
        )
        val highCompletePublishedAt = complete.maxOf(PdfRenderDebugSnapshot::observedUptimeMs)
        val completionMs = highCompletePublishedAt - thumbReleasedAt
        assertTrue(
            "HIGH completion exceeded 10s: ${completionMs}ms",
            completionMs in 0L..HIGH_COMPLETION_TIMEOUT_MS,
        )
        val finalMissingVisible = complete.sumOf { it.missingVisibleTileCount }
        val finalMissingCoordinator = complete.sumOf { it.coordinatorMissingVisibleCount ?: 0 }
        assertExactHighConvergence(complete)
        record(
            fixture,
            testId,
            "high-complete",
            mapOf(
                "finalMissingVisible" to finalMissingVisible,
                "finalMissingCoordinator" to finalMissingCoordinator,
                "highCompletePublishedAt" to highCompletePublishedAt,
                "completionMs" to completionMs,
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-fast-thumb-release-convergence")
    }

    @Test
    fun fastScrollNaturalStopSettlesAndCatchesUpWithoutExtraInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-FAST-NATURAL-STOP-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val opened = openFixture(fixture, testId, "PDF fast natural-stop convergence", "pdf-fast-natural-stop.pdf")

        val flingReleasedAt = SystemClock.elapsedRealtime()
        performFastFling(opened.surface)
        val fast = awaitSnapshot(opened.noteId, flingReleasedAt) { snapshot ->
            snapshot.motionState == PdfViewportMotionState.FAR_OR_FAST_MOVE.name &&
                snapshot.missingVisibleTileCount > 0
        }
        val fastRevision = requireNotNull(fast.demandRevision)
        record(
            fixture,
            testId,
            "fast-phase",
            mapOf(
                "fastDemandRevision" to fastRevision,
                "motionState" to fast.motionState,
                "initialMissing" to fast.missingVisibleTileCount,
                "viewportGeneration" to fast.viewportGeneration,
            ),
        )

        // Deliberately do not send any event after fling release.
        val settled = awaitSettledDemand(
            noteId = opened.noteId,
            notBeforeUptimeMs = flingReleasedAt,
            fastRevision = fastRevision,
            stableForMillis = NATURAL_STOP_STABILITY_MS,
        )
        val settledPublishedAt = settled.maxOf(PdfRenderDebugSnapshot::observedUptimeMs)
        assertTrue(
            "Natural stop SETTLED publication exceeded 10s: ${settledPublishedAt - flingReleasedAt}ms",
            settledPublishedAt - flingReleasedAt in 0L..STOP_CONVERGENCE_TIMEOUT_MS,
        )
        recordSettled(fixture, testId, settled, fastRevision, flingReleasedAt)
        // Tiles of the stopping pages are usually rasterized during the deceleration, under demand
        // revisions that were already superseded when they completed, so no completion evidence is
        // recorded for them; the stopped view is still exact HIGH. See the tap-stop case.
        val complete = awaitHighComplete(
            opened.noteId,
            settled,
            notBeforeUptimeMs = flingReleasedAt,
            completionNotBeforeUptimeMs = flingReleasedAt,
            completionPolicy = HighCompletionPolicy.POST_STOP_GENERATION_REVISION_RANGE,
            requireCompletionEvidence = false,
        )
        assertExactHighConvergence(complete)
        record(
            fixture,
            testId,
            "high-complete",
            mapOf(
                "finalMissing" to complete.sumOf(PdfRenderDebugSnapshot::missingVisibleTileCount),
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-fast-natural-stop-convergence")
    }

    private fun openFixture(
        fixture: DeviceTestFixture,
        testId: String,
        title: String,
        fileName: String,
    ): OpenFixture {
        // The low-latency finger navigation path is enabled only for the stylus-only flow.
        // Configure the fixture before opening the canvas so the generated finger fling drives
        // the same route this acceptance suite is intended to exercise.
        runBlocking { AppPreferences(fixture.context).setStylusOnly(true) }
        val noteId = fixture.seedNote(TestRun.runId, testId, title)
        val source = File(fixture.context.cacheDir, fileName)
        createFixture(source)
        try {
            importFixture(fixture, noteId, source)
        } finally {
            source.delete()
        }
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        awaitInitialRenderBaseline(noteId)
        val rootLocation = IntArray(2)
        composeRule.activity.findViewById<View>(android.R.id.content).getLocationOnScreen(rootLocation)
        val surfaceBounds = surface.fetchSemanticsNode().boundsInRoot
        return OpenFixture(
            noteId = noteId,
            surface = surface,
            screenLeft = rootLocation[0] + surfaceBounds.left,
            screenTop = rootLocation[1] + surfaceBounds.top,
            screenRight = rootLocation[0] + surfaceBounds.right,
            screenBottom = rootLocation[1] + surfaceBounds.bottom,
        )
    }

    private fun performFastFling(surface: SemanticsNodeInteraction) {
        surface.performTouchInput {
            down(center)
            moveBy(Offset(0f, -120f), delayMillis = 16L)
            repeat(FAST_FLING_SEGMENT_COUNT) {
                moveBy(Offset(0f, -520f), delayMillis = 16L)
            }
            up()
        }
    }

    private fun awaitSnapshot(
        noteId: Long,
        notBeforeUptimeMs: Long,
        predicate: (PdfRenderDebugSnapshot) -> Boolean,
    ): PdfRenderDebugSnapshot {
        var result: PdfRenderDebugSnapshot? = null
        composeRule.waitUntil(5_000L) {
            result = DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
                .asSequence()
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .filter(predicate)
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
            result != null
        }
        assertNotNull("Expected PDF motion snapshot for note=$noteId", result)
        return requireNotNull(result)
    }

    /**
     * Wait for the current viewport's first complete render baseline before injecting the test
     * gesture. Opening a note can transiently change the viewport while system insets and the
     * persisted position are applied. On some devices that transition can leave the diagnostic
     * motion label at ZOOM_UNSETTLED even after the transform and tile demand have stopped, so
     * requiring every retained snapshot to say SETTLED makes this setup wait forever.
     */
    private fun awaitInitialRenderBaseline(noteId: Long) {
        var stableSignature: String? = null
        var stableSinceUptimeMs = 0L
        composeRule.waitUntil(15_000L) {
            val snapshots = DebugTestDiagnostics.pdfRenderSnapshots(noteId)
            val activeViewportId = snapshots
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                ?.viewportId
            val latestByPage = snapshots
                .filter { it.viewportId == activeViewportId && it.pageIndex != null }
                .groupBy { it.pageIndex }
                .values
                .mapNotNull { pageSnapshots ->
                    pageSnapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                }
            // The debug bridge intentionally retains one snapshot for pages which have left the
            // viewport. Only the newest generation represents the current viewport baseline;
            // older retained pages must not make a complete current demand look incomplete.
            val currentGeneration = latestByPage.maxOfOrNull { it.viewportGeneration ?: Long.MIN_VALUE }
            val currentGenerationSnapshots = latestByPage.filter { it.viewportGeneration == currentGeneration }
            val ready = currentGeneration != null &&
                currentGenerationSnapshots.isNotEmpty() &&
                currentGenerationSnapshots.all { snapshot ->
                    snapshot.visibleTileCount > 0 &&
                    snapshot.missingVisibleTileCount == 0 &&
                    (snapshot.coordinatorVisibleRequiredCount ?: 0) > 0 &&
                    snapshot.coordinatorMissingVisibleCount == 0 &&
                    snapshot.motionState != PdfViewportMotionState.FAR_OR_FAST_MOVE.name &&
                    snapshot.motionState != PdfViewportMotionState.MEDIUM_MOVE.name
                }
            if (!ready) {
                stableSignature = null
                stableSinceUptimeMs = 0L
                return@waitUntil false
            }
            val signature = currentGenerationSnapshots
                .sortedBy { it.pageIndex }
                .joinToString("|") { snapshot ->
                    listOf(
                        snapshot.pageIndex,
                        snapshot.viewportId,
                        snapshot.viewportGeneration,
                        snapshot.motionState,
                        snapshot.effectiveScale,
                        snapshot.visibleTileCount,
                        snapshot.missingVisibleTileCount,
                        snapshot.coordinatorVisibleRequiredCount,
                        snapshot.coordinatorMissingVisibleCount,
                    ).joinToString(":")
                }
            val now = SystemClock.elapsedRealtime()
            if (signature != stableSignature) {
                stableSignature = signature
                stableSinceUptimeMs = now
            }
            now - stableSinceUptimeMs >= INITIAL_BASELINE_STABILITY_MS
        }
    }

    private fun awaitSettledDemand(
        noteId: Long,
        notBeforeUptimeMs: Long,
        fastRevision: Long,
        timeoutMillis: Long = STOP_CONVERGENCE_TIMEOUT_MS,
        noLaterThanUptimeMs: Long? = null,
        stableForMillis: Long = 0L,
    ): List<PdfRenderDebugSnapshot> {
        var result = emptyList<PdfRenderDebugSnapshot>()
        // A real fling can remain active for more than two seconds on the acceptance tablet;
        // this bound covers its natural stop as well as the post-stop PDF demand publication.
        composeRule.waitUntil(timeoutMillis) {
            val history = DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
            val candidates = history
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .filter { noLaterThanUptimeMs == null || it.observedUptimeMs <= noLaterThanUptimeMs }
                .filter { it.demandMotionState == PdfViewportMotionState.SETTLED.name }
                .filter(::isCurrentDemandSnapshot)
                .filter { (it.demandRevision ?: Long.MIN_VALUE) > fastRevision }
            val candidateGeneration = candidates.mapNotNull(PdfRenderDebugSnapshot::viewportGeneration).maxOrNull()
            val currentGeneration = candidates.filter { it.viewportGeneration == candidateGeneration }
            // Completion redraws can publish several revisions for the same stopped viewport.
            // The first SETTLED revision is the stop demand; selecting the latest one would turn
            // a genuine completion into a later warm-cache revision with zero new raster events.
            result = currentGeneration
                .groupBy { requireNotNull(it.demandRevision) }
                .toSortedMap()
                .values
                .map { revisionSnapshots ->
                    revisionSnapshots
                        .groupBy(PdfRenderDebugSnapshot::pageIndex)
                        .values
                        .mapNotNull { pageSnapshots ->
                            pageSnapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                        }
                }
                .firstOrNull { snapshots ->
                    snapshots.isNotEmpty() && snapshots.all {
                        it.visibleTileCount > 0 && (it.coordinatorVisibleRequiredCount ?: 0) > 0
                    }
                }
                .orEmpty()
            val settledGeneration = result.firstOrNull()?.viewportGeneration
            val newestGeneration = history
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .maxOfOrNull { it.viewportGeneration ?: Long.MIN_VALUE }
            val settledPublishedAt = result.maxOfOrNull(PdfRenderDebugSnapshot::observedUptimeMs) ?: Long.MAX_VALUE
            result.isNotEmpty() &&
                result.all { (it.coordinatorVisibleRequiredCount ?: 0) > 0 } &&
                settledGeneration == newestGeneration &&
                SystemClock.elapsedRealtime() - settledPublishedAt >= stableForMillis
        }
        assertTrue("Expected FAST -> SETTLED transition; snapshots=$result", result.isNotEmpty())
        assertTrue(result.all { (it.coordinatorVisibleRequiredCount ?: 0) > 0 })
        return result
    }

    private fun awaitHighComplete(
        noteId: Long,
        settled: List<PdfRenderDebugSnapshot>,
        notBeforeUptimeMs: Long = Long.MIN_VALUE,
        timeoutMillis: Long = HIGH_COMPLETION_TIMEOUT_MS,
        noLaterThanUptimeMs: Long? = null,
        completionPolicy: HighCompletionPolicy = HighCompletionPolicy.SAME_REVISION,
        completionNotBeforeUptimeMs: Long = notBeforeUptimeMs,
        minimumCompletionRevision: Long? = null,
        requireCompletionEvidence: Boolean = true,
    ): List<PdfRenderDebugSnapshot> {
        var result = emptyList<PdfRenderDebugSnapshot>()
        require(settled.isNotEmpty()) { "A non-empty stop snapshot is required for HIGH convergence" }
        val stopRevision = requireNotNull(settled.mapNotNull(PdfRenderDebugSnapshot::demandRevision).minOrNull())
        val stopGeneration = requireNotNull(settled.mapNotNull(PdfRenderDebugSnapshot::viewportGeneration).minOrNull())
        val completionRevisionFloor = minimumCompletionRevision ?: stopRevision
        require(settled.mapNotNull(PdfRenderDebugSnapshot::pageIndex).isNotEmpty()) {
            "Stop snapshot must describe at least one visible PDF page"
        }
        try {
            composeRule.waitUntil(timeoutMillis) {
            val visibleHighCompletions = DebugTestDiagnostics.pdfVisibleHighCompletionHistory(noteId)
                .filter { it.observedUptimeMs >= completionNotBeforeUptimeMs }
                .filter { noLaterThanUptimeMs == null || it.observedUptimeMs <= noLaterThanUptimeMs }
            result = DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .filter { noLaterThanUptimeMs == null || it.observedUptimeMs <= noLaterThanUptimeMs }
                .filter { it.demandMotionState == PdfViewportMotionState.SETTLED.name }
                .filter(::isCurrentDemandSnapshot)
                .filter { (it.demandRevision ?: Long.MIN_VALUE) >= stopRevision }
                // Viewport snapshots can be republished while the stopped canvas settles its
                // transform. Completion must be from the current post-stop generation, not the
                // generation that happened to publish the first SETTLED demand.
                .let { snapshots ->
                    val currentGeneration = snapshots.maxOfOrNull { it.viewportGeneration ?: Long.MIN_VALUE }
                    snapshots.filter { it.viewportGeneration == currentGeneration }
                }
                .groupBy { requireNotNull(it.demandRevision) }
                .toSortedMap()
                .values
                .map { revisionSnapshots ->
                    revisionSnapshots
                        .groupBy(PdfRenderDebugSnapshot::pageIndex)
                        .values
                        .mapNotNull { pageSnapshots ->
                            pageSnapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
                        }
                }
                .firstOrNull { snapshots ->
                    val revision = requireNotNull(snapshots.firstOrNull()?.demandRevision)
                    val generation = requireNotNull(snapshots.firstOrNull()?.viewportGeneration)
                    val expectedPages = snapshots.mapNotNull(PdfRenderDebugSnapshot::pageIndex).toSet()
                    expectedPages.isNotEmpty() &&
                        snapshots.all(::isExactHighConverged) &&
                        (!requireCompletionEvidence || visibleHighCompletions.any { completion ->
                            completionPolicy.matches(
                                completionRevision = completion.demandRevision,
                                minimumRevision = completionRevisionFloor,
                                snapshotRevision = revision,
                            ) &&
                                completion.viewportId == snapshots.first().viewportId &&
                                completionPolicy.matchesGeneration(
                                    completion.viewportGeneration,
                                    stopGeneration,
                                    generation,
                                ) &&
                                completion.pageIndex in expectedPages
                        })
                }
                .orEmpty()
                result.isNotEmpty()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "No current exact-HIGH completion; settled=$settled " +
                    "completions=${DebugTestDiagnostics.pdfVisibleHighCompletionHistory(noteId)} " +
                    "snapshots=${DebugTestDiagnostics.pdfRenderSnapshots(noteId)}",
                error,
            )
        }
        assertTrue(
            "Expected non-empty exact HIGH snapshots with current-revision raster completion; settled=$settled",
            result.isNotEmpty(),
        )
        return result
    }

    private fun isCurrentDemandSnapshot(snapshot: PdfRenderDebugSnapshot): Boolean =
        snapshot.demandRevision != null &&
            snapshot.coordinatorDemandRevision == snapshot.demandRevision &&
            snapshot.demandViewportGeneration == snapshot.viewportGeneration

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

    private fun assertExactHighConvergence(snapshots: List<PdfRenderDebugSnapshot>) {
        assertTrue("Final PDF snapshots must not be empty", snapshots.isNotEmpty())
        assertTrue("Final PDF snapshots must describe the current demand", snapshots.all(::isCurrentDemandSnapshot))
        assertTrue("Final PDF snapshots must be exact HIGH: $snapshots", snapshots.all(::isExactHighConverged))
    }

    /** Injects without Compose idling, so DOWN reaches the canvas while the fling is still active. */
    private fun injectTapStop(opened: OpenFixture): Long {
        val x = (opened.screenLeft + opened.screenRight) / 2f
        val y = (opened.screenTop + opened.screenBottom) / 2f
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // The stop is admitted on DOWN, so its HIGH completion may land before UP returns.
        val stopStartedAt = SystemClock.elapsedRealtime()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            assertTrue("Failed to inject tap DOWN", automation.injectInputEvent(down, true))
        } finally {
            down.recycle()
        }
        SystemClock.sleep(32L)
        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            assertTrue("Failed to inject tap UP", automation.injectInputEvent(up, true))
        } finally {
            up.recycle()
        }
        return stopStartedAt
    }

    private fun injectTouchGesture(
        downX: Float,
        downY: Float,
        upX: Float,
        upY: Float,
        moveDurationMs: Long,
    ) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        fun inject(action: Int, eventTime: Long, x: Float, y: Float) {
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                // The SM-X730 palm gate treats size >= 0.8 as a palm. UiAutomation does not
                // populate a physical finger ellipse, so use a normal small-contact value.
                size = 0.1f
            }
            val event = MotionEvent.obtain(
                downTime,
                eventTime,
                action,
                1,
                arrayOf(properties),
                arrayOf(coordinates),
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
            try {
                assertTrue("Failed to inject touch action=$action", automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        inject(MotionEvent.ACTION_DOWN, downTime, downX, downY)
        // Palm confirmation and the fast-scroll interaction each need an observed MOVE after
        // their confirmation windows. Keep those confirmation MOVEs near the thumb. The move
        // that admits the fast-scroll interaction deliberately returns the original progress,
        // so a following target MOVE is required to apply the jump.
        val moveIntervalMs = (moveDurationMs / 3L).coerceAtLeast(80L)
        val touchSlop = ViewConfiguration.get(composeRule.activity).scaledTouchSlop.toFloat()
        val firstConfirmationY = (downY + touchSlop * 2f)
            .coerceAtMost(upY)
        // Distinct coordinates prevent the input dispatcher from coalescing the two confirming
        // MOVEs before CanvasFastScrollInteraction observes them.
        val secondConfirmationY = (downY + touchSlop * 4f)
            .coerceAtMost(upY)
        SystemClock.sleep(moveIntervalMs)
        inject(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), downX, firstConfirmationY)
        SystemClock.sleep(moveIntervalMs)
        inject(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), downX, secondConfirmationY)
        SystemClock.sleep(moveIntervalMs)
        inject(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), upX, upY)
        SystemClock.sleep(moveIntervalMs)
        // Keep this distinct from the admission MOVE: Android may coalesce an unchanged MOVE
        // before the canvas input route receives it.
        inject(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), upX, upY - 2f)
        SystemClock.sleep(moveIntervalMs)
        inject(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), upX, upY)
        inject(MotionEvent.ACTION_UP, SystemClock.uptimeMillis(), upX, upY)
    }

    private fun recordSettled(
        fixture: DeviceTestFixture,
        testId: String,
        settled: List<PdfRenderDebugSnapshot>,
        fastRevision: Long,
        stopAt: Long,
    ) {
        record(
            fixture,
            testId,
            "settled",
            mapOf(
                "fastDemandRevision" to fastRevision,
                "settledDemandRevision" to settled.mapNotNull { it.demandRevision }.maxOrNull(),
                "visibleHighRequiredAfterSettled" to settled.sumOf { it.coordinatorVisibleRequiredCount ?: 0 },
                "initialMissingAfterSettled" to settled.sumOf { it.missingVisibleTileCount },
                "tapStopToSettledMs" to (settled.minOf { it.observedUptimeMs } - stopAt),
                "motionState" to settled.firstOrNull()?.motionState,
            ),
        )
    }

    private fun record(
        fixture: DeviceTestFixture,
        testId: String,
        event: String,
        values: Map<String, Any?>,
    ) {
        DebugTestDiagnostics.record(
            fixture.context,
            TestRun.runId,
            testId,
            "pdf-motion-regression",
            event,
            values,
        )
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
        assertEquals(PAGE_COUNT, result.insertedPageCount)
    }

    private fun createFixture(destination: File) {
        val document = PdfDocument()
        try {
            repeat(PAGE_COUNT) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText(
                    "Phase 7.1 page ${index + 1}",
                    48f,
                    84f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(20, 60, 120)
                        textSize = 30f
                    },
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

    private data class OpenFixture(
        val noteId: Long,
        val surface: SemanticsNodeInteraction,
        val screenLeft: Float,
        val screenTop: Float,
        val screenRight: Float,
        val screenBottom: Float,
    )

    private enum class HighCompletionPolicy {
        SAME_REVISION,
        SAME_GENERATION_REVISION_RANGE,
        POST_STOP_GENERATION_REVISION_RANGE;

        fun matches(
            completionRevision: Long,
            minimumRevision: Long,
            snapshotRevision: Long,
        ): Boolean = when (this) {
            SAME_REVISION -> completionRevision == snapshotRevision
            SAME_GENERATION_REVISION_RANGE,
            POST_STOP_GENERATION_REVISION_RANGE -> completionRevision in minimumRevision..snapshotRevision
        }

        fun matchesGeneration(completion: Long, stop: Long, snapshot: Long): Boolean = when (this) {
            POST_STOP_GENERATION_REVISION_RANGE -> completion in stop..snapshot
            SAME_REVISION, SAME_GENERATION_REVISION_RANGE -> completion == snapshot
        }
    }

    private companion object {
        const val INITIAL_BASELINE_STABILITY_MS = 250L
        const val STOP_CONVERGENCE_TIMEOUT_MS = 10_000L
        const val NATURAL_STOP_STABILITY_MS = 250L
        const val THUMB_RELEASE_STOP_CONVERGENCE_TIMEOUT_MS = 2_000L
        const val HIGH_COMPLETION_TIMEOUT_MS = 10_000L
        // Target a page beyond the preceding fling's warmed working set so this release proves
        // visible HIGH raster completion rather than a warm-cache draw.
        const val THUMB_RELEASE_TARGET_PROGRESS = 0.90f
        const val THUMB_RELEASE_MIN_PAGE_INDEX = 24
        // Keep enough document beyond the initial viewport for the device's inertial fling to
        // settle on a PDF page rather than in the trailing canvas space.
        const val PAGE_COUNT = 32
        const val FAST_FLING_SEGMENT_COUNT = 8
    }
}
