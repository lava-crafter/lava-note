// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.automation.createFreshMainActivityComposeRule
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Real Canvas/ink scene, cached-HIGH draw and single-page moving-quality assertions. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class HistoryCachedHighPanDeviceTest {
    @get:Rule val composeRule = createFreshMainActivityComposeRule()
    private var originalStylusOnly: Boolean? = null

    @Test
    fun farHoldDrawsNonemptyVisibleHighBeforeFingerUpOnSinglePage() {
        val fixture = DeviceTestFixture()
        val testId = "HISTORY-FAR-HOLD-B-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = seedSingleLongInkPage(fixture, testId)
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        // A single tall page opens fit-to-page: at that scale the thumb fills its track and
        // cannot travel. Zoom with two real pointers so this stays a single-page motion test.
        surface.performTouchInput {
            pinch(
                start0 = center + Offset(-80f, 0f), start1 = center + Offset(80f, 0f),
                end0 = center + Offset(-600f, 0f), end1 = center + Offset(600f, 0f),
                durationMillis = 550L,
            )
        }
        surface.performTouchInput {
            pinch(
                start0 = center + Offset(-190f, 0f), start1 = center + Offset(190f, 0f),
                end0 = center + Offset(-540f, 0f), end1 = center + Offset(540f, 0f),
                durationMillis = 450L,
            )
        }
        composeRule.waitForIdle()
        if (DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)?.viewportInteraction != "Settled") {
            surface.performTouchInput { down(center); moveBy(Offset(0f, -110f), delayMillis = 180L); up() }
        }
        val initial = awaitExactHigh(noteId)
        val initialViewport = requireNotNull(actualViewport())
        assertTrue("Pinch did not expose a scrollable single-page viewport: $initialViewport",
            initialViewport.height() < 1_800f)
        val rootLocation = IntArray(2)
        composeRule.runOnUiThread {
            composeRule.activity.findViewById<View>(android.R.id.content).getLocationOnScreen(rootLocation)
        }
        val bounds = surface.fetchSemanticsNode().boundsInRoot
        val screenLeft = rootLocation[0] + bounds.left
        val screenTop = rootLocation[1] + bounds.top
        try {
            composeRule.waitUntil(5_000L) { DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId) != null }
            val thumb = requireNotNull(DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId))
            val travel = thumb.trackBottom - thumb.trackTop - thumb.thumbHeight
            assertTrue("Single-page thumb cannot move far: $thumb", travel > 200f)
            // Travel toward the top: the pinch starts near the document midpoint, while a
            // bottom-edge target would run into system gesture insets on this tablet.
            val targetY = screenTop + thumb.trackTop + travel * 0.02f + thumb.thumbHeight / 2f
            var heldRevision = Long.MIN_VALUE
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-b", "trace-ready", mapOf(
                "noteId" to noteId, "initialViewport" to initialViewport.toShortString(),
                "pageCount" to fixture.pageCount(noteId),
            ))
            SystemClock.sleep(2_000L) // Lead-in for an external 10–20s screen recording.
            DebugTestDiagnostics.armHistoryShortTrace(noteId)
            injectFarThumbDragAndHold(screenLeft + thumb.thumbCenterX, screenTop + thumb.thumbCenterY, targetY) {
                waitForPanCondition(noteId, 5_000L) {
                    actualViewport()?.top?.let { abs(it - initialViewport.top) > initialViewport.height() * 3f } == true
                }
                val farViewport = requireNotNull(actualViewport())
                assertTrue("Hold did not move >3 screens: $farViewport", abs(farViewport.top - initialViewport.top) >
                    initialViewport.height() * 3f)
                // This is one materialized page with ink throughout its height; no page-loading
                // or empty-HIGH-marker result can satisfy the draw assertion below.
                assertEquals(1, fixture.pageCount(noteId))
                val strokeY = (0 until 36).map { 200f + it * 310f }
                assertTrue("Far viewport has no seeded ink: $farViewport", strokeY.any {
                    it + 70f >= farViewport.top && it <= farViewport.bottom
                })
                historyState()?.let { state ->
                    DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-b", "held-state", mapOf(
                        "rawInteracting" to state.rawInteracting,
                        "viewportInteraction" to state.viewportInteraction.name,
                        "fastScrolling" to state.isFastScrolling,
                        "sceneGeneration" to state.sceneGeneration,
                        "viewportGeneration" to state.viewportGeneration,
                        "viewport" to state.viewportRect?.toShortString(),
                    ))
                }
                var held: HistoryRenderDebugSnapshot? = null
                try {
                    composeRule.waitUntil(15_000L) {
                        held = DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)
                        val snapshot = held ?: return@waitUntil false
                        if (snapshot.demandRevision <= initial.demandRevision || !snapshot.interacting ||
                            snapshot.viewportInteraction != "Pan" || snapshot.visibleHighDemandCount <= 0 ||
                            snapshot.missingVisibleHighCount != 0 || snapshot.budgetBlockedVisibleHighCount != 0 ||
                            snapshot.committedVisibleHighCount != snapshot.visibleHighDemandCount ||
                            snapshot.presentationMode != "BASE+HIGH" || snapshot.presentationBarrierActive
                        ) return@waitUntil false
                        DebugTestDiagnostics.historyShortTrace(noteId).any { frame ->
                            frame.kind == "FRAME_CHANGE" && frame.demandRevision == snapshot.demandRevision &&
                                frame.actualViewport?.top?.let { abs(it - initialViewport.top) > initialViewport.height() * 3f } == true &&
                                frame.tiles.any { it.cachePresent && it.drawnSource.endsWith("HIGH") }
                        }
                    }
                } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
                    val state = historyState()
                    throw AssertionError("No HIGH during hold. latest=$held, rawInteracting=${state?.rawInteracting}, " +
                        "fast=${state?.isFastScrolling}, interaction=${state?.viewportInteraction}, " +
                        "viewport=${state?.viewportRect}, scene=${state?.sceneGeneration}, " +
                        "history=${DebugTestDiagnostics.historyRenderSnapshotHistory(noteId).takeLast(4)}", error)
                }
                heldRevision = requireNotNull(held).demandRevision
                DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-b", "high-before-up", mapOf(
                    "demandRevision" to heldRevision, "viewport" to farViewport.toShortString(),
                    "visibleHigh" to held?.visibleHighDemandCount,
                ))
            }
            val final = awaitExactHigh(noteId, afterRevision = heldRevision)
            assertTrue("UP did not settle after held HIGH: $final", final.demandRevision > heldRevision)
        } finally {
            DebugTestDiagnostics.exportHistoryShortTrace(fixture.context, TestRun.runId, testId, noteId)
            fixture.writeStateSnapshot(TestRun.runId, testId, "history-far-hold-single-page")
        }
    }

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { previous ->
            runBlocking { AppPreferences(composeRule.activity).setStylusOnly(previous) }
        }
    }

    /** Phase C: a page absent from the initial ready set must gain ink HIGH before finger UP. */
    @Test
    fun slowCrossPagePanMaterializesColdPageBeforeUpAndReturnsToExactHigh() {
        val fixture = DeviceTestFixture()
        val testId = "HISTORY-CROSS-PAGE-C-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = seedCrossPageInkNote(fixture, testId)
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        val initial = awaitExactHigh(noteId)
        val pageIds = BranchPageContentStore(
            fixture.context, fixture.fileStore, PageMetadataStore(fixture.fileStore, ProtoBuf), ProtoBuf,
        ).loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).map { it.pageId }
        val baseline = DebugTestDiagnostics.documentPageDemandHistory(noteId).lastOrNull {
            it.motion == DocumentViewportMotion.Settled && it.visiblePageIds.isNotEmpty()
        } ?: error("No initial settled page demand")
        val initiallyCold = pageIds.toSet() - baseline.readyPageIds
        assertTrue("Fixture does not include an unloaded page: $baseline", initiallyCold.isNotEmpty())
        val initialViewport = requireNotNull(actualViewport())

        val rootLocation = IntArray(2)
        composeRule.runOnUiThread {
            composeRule.activity.findViewById<View>(android.R.id.content).getLocationOnScreen(rootLocation)
        }
        val bounds = surface.fetchSemanticsNode().boundsInRoot
        val x = rootLocation[0] + bounds.left + bounds.width / 2f
        val y = rootLocation[1] + bounds.top + bounds.height * 0.78f
        val step = minOf(165f, bounds.height * 0.08f)
        try {
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-c", "trace-ready", mapOf(
                "noteId" to noteId, "initialViewport" to initialViewport.toShortString(),
                "initialReadyPageIds" to baseline.readyPageIds.joinToString(),
                "screenX" to x, "screenY" to y, "stepPx" to step,
            ))
            SystemClock.sleep(2_000L) // Let the Activity settle and allow an external screen recording.
            DebugTestDiagnostics.armHistoryShortTrace(noteId)
            var coldVisible: Set<Long> = emptySet()
            repeat(3) { attempt ->
                if (coldVisible.isNotEmpty()) return@repeat
                injectSlowPagePan(x, y, step) {
                    DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-c", "held-pan", mapOf(
                        "attempt" to attempt, "viewport" to actualViewport()?.toShortString(),
                        "motion" to DebugTestDiagnostics.documentPageDemandHistory(noteId).lastOrNull()?.motion?.name,
                        "interaction" to historyState()?.viewportInteraction?.name,
                    ))
                    val current = DebugTestDiagnostics.documentPageDemandHistory(noteId).lastOrNull()?.takeIf {
                        it.observedUptimeMs > baseline.observedUptimeMs &&
                            it.motion == DocumentViewportMotion.SlowPan &&
                            (it.visiblePageIds intersect initiallyCold).isNotEmpty() &&
                            it.readyPageIds.containsAll(it.visiblePageIds)
                    }
                    if (current == null) return@injectSlowPagePan
                    coldVisible = current.visiblePageIds intersect initiallyCold
                    composeRule.waitUntil(10_000L) {
                        val present = DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId) ?: return@waitUntil false
                        if (present.visibleInkTileCount <= 0 ||
                            present.budgetBlockedVisibleHighCount != 0 || present.presentationBarrierActive
                        ) return@waitUntil false
                        DebugTestDiagnostics.historyShortTrace(noteId).any { frame ->
                            frame.kind == "FRAME_CHANGE" && frame.motion == "Pan" && coldVisible.all { pageId ->
                                frame.tiles.any { tile ->
                                    tile.pageId == pageId && tile.cachePresent && tile.renderedInkStrokeCount > 0 &&
                                        (tile.drawnSource == "CURRENT_HIGH" || tile.drawnSource == "CACHE_HIGH")
                                }
                            }
                        }
                    }
                }
                if (coldVisible.isEmpty()) {
                    DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-c", "approach", mapOf(
                        "attempt" to attempt, "viewport" to actualViewport()?.toShortString(),
                    ))
                }
            }
            assertTrue("No previously unloaded page became visible before UP: " +
                DebugTestDiagnostics.documentPageDemandHistory(noteId).takeLast(8), coldVisible.isNotEmpty())
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-c", "cold-high-before-up", mapOf(
                "coldPageIds" to coldVisible.joinToString(),
                "initialReadyPageIds" to baseline.readyPageIds.joinToString(),
            ))
            repeat(2) {
                injectSlowPagePan(x, rootLocation[1] + bounds.top + bounds.height * 0.16f, -step) {
                    assertTrue(DebugTestDiagnostics.documentPageDemandHistory(noteId).lastOrNull()?.readyPageIds?.isNotEmpty() == true)
                }
            }
            assertTrue("Reverse pan did not return to the initial pages: ${actualViewport()}",
                abs(requireNotNull(actualViewport()).top - initialViewport.top) < 100f)
            val returned = awaitExactHigh(noteId, afterRevision = initial.demandRevision)
            assertTrue("Return did not publish new exact HIGH: $returned", returned.demandRevision > initial.demandRevision)
            assertEquals(0, returned.budgetBlockedVisibleHighCount)
            val panFrames = DebugTestDiagnostics.historyShortTrace(noteId).filter {
                it.kind == "FRAME_CHANGE" && it.motion == "Pan"
            }
            assertTrue("Cached unchanged HIGH fell back to BASE on cross-page pan", panFrames.none { frame ->
                frame.tiles.any { it.cachePresent && it.inCurrent && it.drawnSource != "CURRENT_HIGH" }
            })
            assertEquals("Finger pan changed note ink", 64, fixture.strokeCount(noteId))
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-c", "return-exact-high", mapOf(
                "viewport" to actualViewport()?.toShortString(), "demandRevision" to returned.demandRevision,
                "visibleHigh" to returned.visibleHighDemandCount,
                "committedHigh" to returned.committedVisibleHighCount,
            ))
        } finally {
            DebugTestDiagnostics.exportHistoryShortTrace(fixture.context, TestRun.runId, testId, noteId)
            fixture.writeStateSnapshot(TestRun.runId, testId, "history-cross-page")
        }
    }

    @Test
    fun cachedHighPersistsOnSlowCrossingAndFarStopConverges() {
        val fixture = DeviceTestFixture()
        val testId = "HISTORY-CACHED-HIGH-PAN-A-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = seedLongInkNote(fixture, testId)

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()

        // Some launches retain ZoomUnsettled after insets/load have stopped. One small setup
        // touch-stop publishes a settled demand before warming cache; it is outside the trace.
        val initialBaselineDeadline = SystemClock.elapsedRealtime() + 3_000L
        while (SystemClock.elapsedRealtime() < initialBaselineDeadline &&
            DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)?.viewportInteraction != "Settled") {
            SystemClock.sleep(100L)
        }
        if (DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)?.viewportInteraction != "Settled") {
            surface.performTouchInput {
                down(center)
                moveBy(Offset(0f, -110f), delayMillis = 180L)
                up()
            }
            composeRule.waitForIdle()
        }
        val initial = awaitExactHigh(noteId)
        val initialViewport = requireNotNull(actualViewport())
        assertTrue("Canvas was fitted to the entire document: $initialViewport", initialViewport.height() < 2_500f)
        // Give the settled ONE_RING prefetch time to warm before recording a new visible tile.
        SystemClock.sleep(550L)
        val rootLocation = IntArray(2)
        composeRule.runOnUiThread {
            composeRule.activity.findViewById<View>(android.R.id.content).getLocationOnScreen(rootLocation)
        }
        val bounds = surface.fetchSemanticsNode().boundsInRoot
        val screenLeft = rootLocation[0] + bounds.left
        val screenTop = rootLocation[1] + bounds.top

        try {
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "trace-ready", mapOf(
                "noteId" to noteId, "initialViewport" to initialViewport.toShortString(),
                "screenLeft" to screenLeft, "screenTop" to screenTop,
                "surfaceWidth" to bounds.width, "surfaceHeight" to bounds.height,
                "strokeCount" to fixture.strokeCount(noteId),
            ))
            // Host screenrecord starts on trace-ready; preserve two seconds of lead-in.
            SystemClock.sleep(2_000L)
            DebugTestDiagnostics.armHistoryShortTrace(noteId)
            // Compose gestures can advance virtual event time without producing an actual draw.
            // Real-time finger input lets the trace and screenrecord observe the same frames.
            injectSlowPanAndReturn(
                screenLeft + bounds.width / 2f,
                screenTop + bounds.height * 0.76f,
                165f,
                onCrossing = {
                    composeRule.waitForIdle()
                    DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "slow-crossing", mapOf(
                        "viewport" to actualViewport()?.toShortString(),
                        "traceEvents" to DebugTestDiagnostics.historyShortTrace(noteId).size,
                    ))
                    assertTrue("Slow drag did not cross a tile row", requireNotNull(actualViewport()).top -
                        initialViewport.top > 250f)
                },
            )
            composeRule.waitForIdle()
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "slow-finished", mapOf(
                "viewport" to actualViewport()?.toShortString(),
                "frameCount" to DebugTestDiagnostics.historyShortTrace(noteId).size,
                "historySnapshotCount" to DebugTestDiagnostics.historyRenderSnapshotHistory(noteId).size,
                "latestSnapshot" to DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId).toString(),
                "strokeCount" to fixture.strokeCount(noteId),
            ))
            assertEquals("Finger pan changed note ink", 36, fixture.strokeCount(noteId))

            val slowFrames = DebugTestDiagnostics.historyShortTrace(noteId)
                .filter { it.motion == "Pan" && it.tiles.isNotEmpty() }
            assertTrue("No moving History frame was recorded: $slowFrames", slowFrames.isNotEmpty())
            assertTrue("The slow drag never showed resident HIGH: $slowFrames", slowFrames.any { frame ->
                frame.tiles.any { it.cachePresent && it.drawnSource.endsWith("HIGH") }
            })
            // Cached guard tiles are deliberately not presented until their demand is current,
            // unless draw-time viewport is ahead of the plan; only current hits must be HIGH.
            assertTrue("Current cached HIGH fell back to BASE: $slowFrames", slowFrames.none { frame ->
                frame.tiles.any { it.cachePresent && it.inCurrent && it.drawnSource != "CURRENT_HIGH" }
            })
            val afterSlowRevision = requireNotNull(DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)).demandRevision

            // The scrollbar jumps >3 screenfuls while DOWN remains pressed; the last MOVE is
            // deliberately followed by a hold without UP, then the genuine terminal release.
            composeRule.waitUntil(5_000L) { DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId) != null }
            val thumb = requireNotNull(DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId))
            val trackTravel = thumb.trackBottom - thumb.trackTop - thumb.thumbHeight
            assertTrue("No usable fast-scroll track: $thumb", trackTravel > 200f)
            val downX = screenLeft + thumb.thumbCenterX
            val downY = screenTop + thumb.thumbCenterY
            val targetY = screenTop + thumb.trackTop + trackTravel * 0.82f + thumb.thumbHeight / 2f
            injectFarThumbDragAndHold(downX, downY, targetY)
            var farViewport: RectF? = null
            waitForPanCondition(noteId, 5_000L) {
                farViewport = actualViewport()
                farViewport?.top?.let { it - initialViewport.top > initialViewport.height() * 3f } == true
            }
            assertTrue("Far gesture did not cross three screenfuls: $initialViewport → $farViewport",
                requireNotNull(farViewport).top - initialViewport.top > initialViewport.height() * 3f)

            // Do not accept the already-settled snapshot from the return leg of the slow pan.
            // A far STOP must publish a fresh demand before the frame/trace assertion.
            val final = awaitExactHigh(noteId, afterRevision = afterSlowRevision)
            assertTrue("STOP did not publish fresh History demand: $initial → $final",
                final.demandRevision > initial.demandRevision && final.viewportGeneration > initial.viewportGeneration)
            composeRule.waitUntil(5_000L) {
                DebugTestDiagnostics.historyShortTrace(noteId).any { frame ->
                    frame.actualViewport?.top?.let { it - initialViewport.top > initialViewport.height() * 3f } == true
                }
            }
            val trace = DebugTestDiagnostics.historyShortTrace(noteId)
            assertTrue("Short trace has no real-frame evidence", trace.any { it.tiles.isNotEmpty() })
            assertTrue("Missing far viewport state from trace", trace.any { event ->
                event.actualViewport?.top?.let { it - initialViewport.top > initialViewport.height() * 3f } == true
            })
            assertTrue("Trace contains a different note or branch: $trace", trace.all { event ->
                event.noteId == noteId && event.branchId == DEFAULT_NOTE_BRANCH_ID && event.tiles.all { tile ->
                    tile.contentIdentity.noteId == noteId && tile.contentIdentity.branchId == DEFAULT_NOTE_BRANCH_ID
                }
            })
            val aheadFrames = trace.filter { it.kind == "FRAME_CHANGE" && it.actualViewport != it.plannedViewport }
            DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "history-a", "quality-confirmed", mapOf(
                "noteId" to noteId, "demandRevision" to final.demandRevision,
                "visibleHigh" to final.visibleHighDemandCount, "committedHigh" to final.committedVisibleHighCount,
                "traceEvents" to trace.size, "aheadFrames" to aheadFrames.size,
                "sampledCacheAheadHits" to aheadFrames.sumOf { frame ->
                    frame.tiles.count { it.drawnSource == "CACHE_HIGH" }
                },
            ))
            // Leave the settled, exact-HIGH state on-screen long enough to finish a 10–20s video.
            SystemClock.sleep(8_000L)
        } finally {
            DebugTestDiagnostics.exportHistoryShortTrace(fixture.context, TestRun.runId, testId, noteId)
            fixture.writeStateSnapshot(TestRun.runId, testId, "history-cached-high-pan")
        }
    }

    private fun awaitExactHigh(noteId: Long, afterRevision: Long = Long.MIN_VALUE): HistoryRenderDebugSnapshot {
        var snapshot: HistoryRenderDebugSnapshot? = null
        try {
            composeRule.waitUntil(30_000L) {
                snapshot = DebugTestDiagnostics.latestHistoryRenderSnapshot(noteId)
                snapshot?.let { value ->
                    value.demandRevision > afterRevision && value.viewportInteraction == "Settled" &&
                        value.visibleHighDemandCount > 0 && value.missingVisibleHighCount == 0 &&
                        value.committedVisibleHighCount == value.visibleHighDemandCount &&
                        value.presentationMode == "BASE+HIGH" &&
                        value.budgetBlockedVisibleHighCount == 0 && !value.presentationBarrierActive &&
                        value.currentCoverageComplete && value.pendingExactComplete
                } == true
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("No exact HIGH after 30s. Last snapshot=$snapshot; recent=" +
                DebugTestDiagnostics.historyRenderSnapshotHistory(noteId).takeLast(5) +
                "; runtime=" + failureRuntimeContext(noteId), error)
        }
        return requireNotNull(snapshot)
    }

    private fun actualViewport(): RectF? {
        return historyState()?.viewportRect?.let(::RectF)
    }

    /** Failure-only scalar observations. No new draw, delay, wait, or altered predicate. */
    private fun waitForPanCondition(noteId: Long, timeoutMs: Long, condition: () -> Boolean) {
        try { composeRule.waitUntil(timeoutMs, condition) }
        catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Pan condition timed out after ${timeoutMs}ms; runtime=" +
                failureRuntimeContext(noteId), error)
        }
    }

    private fun failureRuntimeContext(noteId: Long): Map<String, Any?> {
        var result: Map<String, Any?> = emptyMap()
        composeRule.runOnUiThread {
            fun find(view: View): HistoryCanvasView? = when (view) {
                is HistoryCanvasView -> view.takeIf { it.noteId == noteId }
                is ViewGroup -> (view.childCount - 1 downTo 0).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
            fun field(owner: Any?, name: String): Any? = if (owner == null) null else runCatching {
                owner.javaClass.getDeclaredField(name).run { isAccessible = true; get(owner) }
            }.getOrNull()
            val view = find(composeRule.activity.findViewById(android.R.id.content))
            val renderer = field(view, "historyRenderer")
            val coordinator = field(renderer, "coordinator")
            val lock = field(coordinator, "lock") ?: Any()
            val queue = synchronized(lock) {
                val demand = field(coordinator, "currentDemand")
                mapOf("coordinatorClosed" to field(coordinator, "closed"),
                    "visibleHighRequests" to (field(demand, "visibleHigh") as? Collection<*>)?.size,
                    "visiblePresentationKeys" to (field(demand, "visiblePresentationHighKeys") as? Collection<*>)?.size)
            }
            val state = view?.snapshotRenderState()
            result = mapOf("noteId" to noteId, "viewPresent" to (view != null),
                "attached" to view?.isAttachedToWindow, "shown" to view?.isShown,
                "renderingActive" to field(view, "renderingActive"),
                "rendererClass" to renderer?.javaClass?.name,
                "rendererClosed" to field(renderer, "closed"),
                "viewport" to state?.viewportRect?.toString(),
                "liveScale" to state?.viewportTransform?.scale,
                "interaction" to state?.viewportInteraction?.toString(),
                "interacting" to state?.isInteracting,
                "fastScrolling" to state?.isFastScrolling,
                "fastScroll" to DebugTestDiagnostics.latestCanvasFastScrollSnapshot(noteId)?.toString(),
                "lastDown" to com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugDiagnostics
                    .latestDownForNote(noteId)?.toString()) + queue
        }
        return result
    }

    private fun historyState(): InkHistoryRenderState? {
        var result: InkHistoryRenderState? = null
        composeRule.runOnUiThread {
            fun find(view: View): HistoryCanvasView? = when (view) {
                is HistoryCanvasView -> view
                is ViewGroup -> (view.childCount - 1 downTo 0).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
            result = find(composeRule.activity.findViewById(android.R.id.content))?.snapshotRenderState()
        }
        return result
    }

    private fun injectFarThumbDragAndHold(downX: Float, downY: Float, targetY: Float, onHolding: () -> Unit = {}) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var released = false
        fun send(action: Int, x: Float, y: Float) {
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(properties), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue("Input $action was rejected", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        try {
            send(MotionEvent.ACTION_DOWN, downX, downY)
            val slop = ViewConfiguration.get(composeRule.activity).scaledTouchSlop.toFloat()
            val direction = if (targetY < downY) -1f else 1f
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, downY + direction * 2f * slop)
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, downY + direction * 4f * slop)
            SystemClock.sleep(95L)
            send(MotionEvent.ACTION_MOVE, downX, targetY)
            SystemClock.sleep(115L)
            send(MotionEvent.ACTION_MOVE, downX, targetY - 2f)
            SystemClock.sleep(115L)
            send(MotionEvent.ACTION_MOVE, downX, targetY)
            SystemClock.sleep(650L)
            onHolding()
            send(MotionEvent.ACTION_UP, downX, targetY)
            released = true
        } finally {
            // A failed assertion must not leave an active pointer for subsequent device tests.
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, downX, targetY) }
        }
    }

    private fun injectSlowPanAndReturn(x: Float, y: Float, step: Float, onCrossing: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var released = false
        fun send(action: Int, screenY: Float) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = screenY; pressure = 1f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue("Slow pan input $action rejected", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        try {
            send(MotionEvent.ACTION_DOWN, y)
            for (i in 1..8) { SystemClock.sleep(240L); send(MotionEvent.ACTION_MOVE, y - i * step) }
            SystemClock.sleep(130L)
            onCrossing()
            for (i in 7 downTo 0) { SystemClock.sleep(240L); send(MotionEvent.ACTION_MOVE, y - i * step) }
            SystemClock.sleep(120L)
            send(MotionEvent.ACTION_UP, y)
            released = true
        } finally {
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, y) }
        }
    }

    private fun injectSlowPagePan(x: Float, y: Float, step: Float, onHolding: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        var released = false
        fun send(action: Int, screenY: Float) {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = screenY; pressure = 1f; size = 0.1f }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue("Cross-page pan input $action rejected", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        try {
            send(MotionEvent.ACTION_DOWN, y)
            for (i in 1..8) {
                SystemClock.sleep(240L)
                send(MotionEvent.ACTION_MOVE, y - i * step)
                // Input delivery can be ahead of Compose's frame on the test device. Let each
                // MOVE publish its viewport before sending the next sampled slow-pan position.
                composeRule.waitForIdle()
            }
            SystemClock.sleep(130L)
            composeRule.waitForIdle()
            onHolding()
            send(MotionEvent.ACTION_UP, y - 8 * step)
            released = true
        } finally {
            if (!released) runCatching { send(MotionEvent.ACTION_CANCEL, y - 8 * step) }
        }
    }

    private fun seedLongInkNote(fixture: DeviceTestFixture, testId: String): Long {
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "History A cached HIGH trace", 12)
        val pages = BranchPageContentStore(
            fixture.context, fixture.fileStore, PageMetadataStore(fixture.fileStore, ProtoBuf), ProtoBuf,
        )
        val pageContents = pages.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val strokes = (0 until 36).map { index ->
            val page = pageContents[index / 3]
            val y = 180f + (index % 3) * 300f
            StrokeData(
                id = index + 1,
                points = listOf(PointData(120f, y, 1f, 0L), PointData(680f, y + 50f, 1f, 120L)),
                color = 0x880000C0.toInt(), width = 9f, toolType = 0,
                pageIndex = page.pageIndex, pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        }
        StrokeBranchStore(fixture.fileStore, StrokeManager(), ProtoBuf)
            .writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
        assertEquals(36, fixture.strokeCount(noteId))
        return noteId
    }

    private fun seedCrossPageInkNote(fixture: DeviceTestFixture, testId: String): Long {
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "History C cross-page ink", 16)
        val pages = BranchPageContentStore(
            fixture.context, fixture.fileStore, PageMetadataStore(fixture.fileStore, ProtoBuf), ProtoBuf,
        )
        val pageContents = pages.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
            .map { it.copy(pageSize = it.pageSize.copy(height = 400f)) }
        pages.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, pageContents)
        val strokes = pageContents.flatMap { page ->
            (0 until 4).map { row ->
                val y = 25f + row * 95f
                StrokeData(
                    id = page.pageIndex * 4 + row + 1,
                    points = listOf(PointData(120f, y, 1f, 0L), PointData(680f, y + 35f, 1f, 120L)),
                    color = 0x880000C0.toInt(), width = 9f, toolType = 0,
                    pageIndex = page.pageIndex, pageId = page.pageId,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            }
        }
        StrokeBranchStore(fixture.fileStore, StrokeManager(), ProtoBuf)
            .writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
        assertEquals(64, fixture.strokeCount(noteId))
        return noteId
    }

    private fun seedSingleLongInkPage(fixture: DeviceTestFixture, testId: String): Long {
        val noteId = fixture.seedNote(TestRun.runId, testId, "History B single long ink page")
        val pages = BranchPageContentStore(
            fixture.context, fixture.fileStore, PageMetadataStore(fixture.fileStore, ProtoBuf), ProtoBuf,
        )
        val first = pages.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()
        pages.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, listOf(
            first.copy(pageSize = first.pageSize.copy(height = 12_000f)),
        ))
        val strokes = (0 until 36).map { index ->
            val y = 200f + index * 310f
            StrokeData(
                id = index + 1,
                points = listOf(PointData(120f, y, 1f, 0L), PointData(680f, y + 70f, 1f, 120L)),
                color = 0x880000C0.toInt(), width = 9f, toolType = 0,
                pageIndex = first.pageIndex, pageId = first.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        }
        StrokeBranchStore(fixture.fileStore, StrokeManager(), ProtoBuf)
            .writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
        assertEquals(36, fixture.strokeCount(noteId))
        return noteId
    }
}
