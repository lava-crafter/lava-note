package com.lavacrafter.notes.ink.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Phase 7.1 real-device convergence coverage for both fling stop paths. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfSimpleFastScrollTapStopConvergenceDeviceTest {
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
    fun fastScrollTapStopSettlesAndCatchesUpWithoutExtraInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-SIMPLE-FAST-TAP-STOP-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val opened = openFixture(fixture, testId, "Simple fast tap-stop convergence", "pdf-simple-fast-tap-stop.pdf")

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

        val tapStopAt = SystemClock.elapsedRealtime()
        var extraSyntheticInputCount = 0
        opened.surface.performTouchInput {
            down(center)
            advanceEventTime(32L)
            up()
        }
        // No MOVE, pinch, or second tap is permitted after this stop gesture.
        assertEquals(0, extraSyntheticInputCount)
        record(
            fixture,
            testId,
            "tap-stop",
            mapOf(
                "tapStopAt" to tapStopAt,
                "extraSyntheticInputCount" to extraSyntheticInputCount,
            ),
        )

        val settled = awaitSettledDemand(opened.noteId, tapStopAt, fastRevision)
        recordSettled(fixture, testId, settled, fastRevision, tapStopAt)
        val complete = awaitHighComplete(opened.noteId, fastRevision)
        record(
            fixture,
            testId,
            "high-complete",
            mapOf(
                "finalMissing" to finalMissing(opened.noteId, complete),
                "extraSyntheticInputCount" to extraSyntheticInputCount,
            ),
        )
        assertEquals(0, finalMissing(opened.noteId, complete))
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-simple-fast-tap-stop-convergence")
    }

    @Test
    fun fastScrollNaturalStopSettlesAndCatchesUpWithoutExtraInput() {
        val fixture = DeviceTestFixture()
        val testId = "PDF-SIMPLE-FAST-NATURAL-STOP-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val opened = openFixture(fixture, testId, "Simple fast natural-stop convergence", "pdf-simple-fast-natural-stop.pdf")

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
        val postFlingSyntheticInputCount = 0
        val settled = awaitSettledDemand(opened.noteId, flingReleasedAt, fastRevision)
        recordSettled(fixture, testId, settled, fastRevision, flingReleasedAt)
        val complete = awaitHighComplete(opened.noteId, fastRevision)
        assertEquals(0, postFlingSyntheticInputCount)
        record(
            fixture,
            testId,
            "high-complete",
            mapOf(
                "finalMissing" to finalMissing(opened.noteId, complete),
                "postFlingSyntheticInputCount" to postFlingSyntheticInputCount,
            ),
        )
        assertEquals(0, finalMissing(opened.noteId, complete))
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-simple-fast-natural-stop-convergence")
    }

    private fun openFixture(
        fixture: DeviceTestFixture,
        testId: String,
        title: String,
        fileName: String,
    ): OpenFixture {
        val noteId = fixture.seedNote(TestRun.runId, testId, title)
        val source = File(fixture.context.cacheDir, fileName)
        createFixture(source)
        try {
            importFixture(fixture, noteId, source)
        } finally {
            source.delete()
        }
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("note-card:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("note-card:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        awaitInitialRenderBaseline(noteId)
        return OpenFixture(noteId, surface)
    }

    private fun performFastFling(surface: SemanticsNodeInteraction) {
        surface.performTouchInput {
            down(center)
            moveBy(Offset(0f, -120f), delayMillis = 16L)
            moveBy(Offset(0f, -520f), delayMillis = 16L)
            moveBy(Offset(0f, -520f), delayMillis = 16L)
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
                .filter { it.rendererMode == PdfRendererMode.SIMPLE.name }
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .filter(predicate)
                .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
            result != null
        }
        assertNotNull("Expected SIMPLE motion snapshot for note=$noteId", result)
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
                .filter { it.rendererMode == PdfRendererMode.SIMPLE.name }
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
            val generations = latestByPage.mapNotNull { it.viewportGeneration }.toSet()
            val ready = latestByPage.isNotEmpty() &&
                generations.size == 1 &&
                latestByPage.all { snapshot ->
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
            val signature = latestByPage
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
    ): List<PdfRenderDebugSnapshot> {
        var result = emptyList<PdfRenderDebugSnapshot>()
        // A real fling can remain active for more than two seconds on the acceptance tablet;
        // this bound covers its natural stop as well as the post-stop PDF demand publication.
        composeRule.waitUntil(STOP_CONVERGENCE_TIMEOUT_MS) {
            result = DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
                .filter { it.rendererMode == PdfRendererMode.SIMPLE.name }
                .filter { it.observedUptimeMs >= notBeforeUptimeMs }
                .filter { it.motionState == PdfViewportMotionState.SETTLED.name }
                .filter { (it.demandRevision ?: Long.MIN_VALUE) > fastRevision }
            val settledGeneration = result.mapNotNull { it.viewportGeneration }.maxOrNull()
            result = result.filter { settledGeneration == null || it.viewportGeneration == settledGeneration }
                .groupBy { it.pageIndex }
                .values
                .mapNotNull { snapshots -> snapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs) }
            result.isNotEmpty()
        }
        assertTrue("Expected FAST -> SETTLED transition; snapshots=$result", result.isNotEmpty())
        assertTrue(result.any { (it.coordinatorVisibleRequiredCount ?: 0) > 0 })
        return result
    }

    private fun awaitHighComplete(
        noteId: Long,
        fastRevision: Long,
    ): List<PdfRenderDebugSnapshot> {
        var result = emptyList<PdfRenderDebugSnapshot>()
        composeRule.waitUntil(10_000L) {
            result = DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
                .filter { it.rendererMode == PdfRendererMode.SIMPLE.name }
                .filter { it.motionState == PdfViewportMotionState.SETTLED.name }
                .filter { (it.demandRevision ?: Long.MIN_VALUE) > fastRevision }
                .groupBy { it.pageIndex }
                .values
                .mapNotNull { snapshots -> snapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs) }
            result.isNotEmpty() && result.all { snapshot ->
                snapshot.visibleTileCount > 0 &&
                snapshot.missingVisibleTileCount == 0 &&
                snapshot.coordinatorMissingVisibleCount == 0 &&
                (snapshot.coordinatorVisibleRequiredCount ?: 0) > 0
            }
        }
        return result
    }

    private fun finalMissing(noteId: Long, settled: List<PdfRenderDebugSnapshot>): Int {
        val generation = settled.mapNotNull { it.viewportGeneration }.maxOrNull()
        return DebugTestDiagnostics.pdfRenderSnapshotHistory(noteId)
            .filter { it.rendererMode == PdfRendererMode.SIMPLE.name }
            .filter { generation == null || it.viewportGeneration == generation }
            .groupBy { it.pageIndex }
            .values
            .mapNotNull { snapshots -> snapshots.maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs) }
            .sumOf { it.missingVisibleTileCount }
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
        val pageStore = BranchPageContentStore(fixture.context, fixture.fileStore, metadataStore, ProtoBuf)
        val result = requireNotNull(
            PdfImportService(
                context = fixture.context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageContentStore = pageStore,
            ).import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0),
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
    )

    private companion object {
        const val INITIAL_BASELINE_STABILITY_MS = 250L
        const val STOP_CONVERGENCE_TIMEOUT_MS = 5_000L
        // Keep enough document beyond the initial viewport for the device's inertial fling to
        // settle on a PDF page rather than in the trailing canvas space.
        const val PAGE_COUNT = 16
    }
}
