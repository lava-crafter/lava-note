// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract tests for the profile-only recorder.  These deliberately use a fake monotonic clock. */
class JointCanvasPerformanceMetricsTest {
    @Test fun stopKeepsItsAdmittedOperationGenerationAcrossDemandRefreshes() {
        val id = identity(); val r = recorder(id)
        val stop = r.beginStop(id, "touch_stop", "touch", operationGeneration = 7L)
        r.updateIdentity(id.copy(inkDemandRevision = 2L))
        assertEquals(7L, r.stop(stop)!!.operationGeneration)
        assertEquals(7L, r.stop(stop)!!.asMap()["operationGeneration"])
    }

    @Test fun publicationStagesPreserveFirstTimestampAndCannotMutateEarlierSnapshots() {
        val id = identity(); val r = recorder(id)
        val stop = r.beginStop(id, "touch_stop", "touch", operationGeneration = 7L)
        r.stopPublicationStage(id.ownerId, "history-start")
        val first = r.stop(stop)!!
        now = 120L
        r.stopPublicationStage(id.ownerId, "history-start")
        r.stopPublicationStage(id.ownerId, "history-owned")
        assertEquals(mapOf("history-start" to 100L), first.publicationStages)
        assertEquals(mapOf("history-start" to 100L, "history-owned" to 120L), r.stop(stop)!!.publicationStages)
    }

    @Test fun terminalViewportDoesNotRegressToAnAsynchronouslyLaggingView() {
        val binding = CanvasMeasurementViewportBinding()
        val final = QualityRect(10.0, 20.0, 30.0, 40.0)
        binding.stopped(final, 10.0)
        assertEquals(final to 10.0, binding.resolve(full, 6.75))
        assertEquals(final to 10.0, binding.resolve(full, 6.75))
        assertEquals(final to 10.0, binding.resolve(final, 10.0))
        // Once caught up, a genuine change remains observable.
        assertEquals(full to 6.75, binding.resolve(full, 6.75))
        binding.stopped(final, 10.0)
        binding.interactionStarted()
        assertEquals(full to 6.75, binding.resolve(full, 6.75))
    }

    @Test fun lateCommitCannotBeatTimeoutByArrivingBeforeThePollingTick() {
        for (pollFirst in listOf(false, true)) {
            now = 100L
            val id = identity(); val r = recorder(id)
            val stop = r.beginStop(id, "gesture", "test")
            r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
            r.recordPane(1, pane(id), 110)
            now += 20_000_000_000L
            if (pollFirst) r.expire()
            r.frameCommitted(1, now)
            assertEquals("timeout", r.stop(stop)!!.status)
            assertNull(r.stop(stop)!!.frameCommittedAtNanos)
            assertNotNull((r.snapshot()["frames"] as List<*>).first())
        }
    }

    @Test fun firstSourceBindingRequiresCurrentPublicationEvidence() {
        val initial = identity().copy(pdfRevision = 0)
        val r = recorder(initial); val stop = r.beginStop(initial, "open", "test")
        r.demandPublished(initial, "pdf", true); r.demandPublished(initial, "ink", true)
        val bound = initial.copy(pdfRevision = 42)
        r.updateIdentity(bound)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        r.recordPane(1, pane(bound)); r.frameCommitted(1, 150)
        assertEquals("pending", r.stop(stop)!!.status)
        r.demandPublished(bound, "pdf", true)
        r.recordPane(2, pane(bound)); r.frameCommitted(2, 160)
        assertEquals("completed", r.stop(stop)!!.status)
    }

    private var now = 100L
    private val clock = { now }
    private val full = QualityRect(0.0, 0.0, 10.0, 10.0)

    private fun identity(owner: String = "pane", content: Long = 1, pdf: Long = 1, ink: Long = 1) =
        CanvasMeasurementIdentity(owner, "p-$owner", 1, "main", content, 1, 1, 1, full, 1.0, pdf, ink)

    private fun layer(name: String, complete: Boolean = true) = LayerQuality(
        name, "applicable", "visible", requiredArea = 100.0,
        highArea = if (complete) 100.0 else 0.0,
    )

    private fun pane(id: CanvasMeasurementIdentity, pdf: LayerQuality = layer("pdf"), ink: LayerQuality = layer("ink")) =
        PaneQualityFrame(id, listOf(pdf, ink))

    private fun recorder(vararg ids: CanvasMeasurementIdentity): CanvasMeasurementRecorder {
        val r = CanvasMeasurementRecorder(clock)
        ids.forEach(r::updateIdentity)
        return r
    }

    private fun completeStop(r: CanvasMeasurementRecorder, vararg ids: CanvasMeasurementIdentity): CanvasStopMeasurement {
        val stop = r.beginStop(ids.first(), "gesture", "test")
        ids.forEach { r.demandPublished(it, "pdf", true); r.demandPublished(it, "ink", true) }
        r.recordPane(7, pane(ids.first()))
        r.frameCommitted(7, 200L)
        return r.stop(stop)!!
    }

    @Test fun commonFrameRequiresEveryVisiblePaneAndBothLayers() {
        val a = identity("a"); val b = identity("b")
        val r = recorder(a, b)
        val stop = r.beginStop(a, "gesture", "test")
        listOf(a, b).forEach { r.demandPublished(it, "pdf", true); r.demandPublished(it, "ink", true) }
        r.recordPane(1, pane(a)); r.recordPane(1, pane(b)); r.frameCommitted(1, 150)
        assertEquals("completed", r.stop(stop)!!.status)
    }

    @Test fun memoryWindowRequiresAFreshCommittedFrameForEveryRequestedOwner() {
        val a = identity("a"); val b = identity("b")
        val r = recorder(a, b)
        r.recordPane(1, pane(a), 100); r.recordPane(1, pane(b), 100); r.frameCommitted(1, 110)
        assertNull(r.jointHighFrameAfter(120, setOf("a", "b")))
        r.recordPane(2, pane(a), 130); r.frameCommitted(2, 140)
        assertNull(r.jointHighFrameAfter(120, setOf("a", "b")))
        r.recordPane(3, pane(a), 150); r.recordPane(3, pane(b), 150); r.frameCommitted(3, 160)
        assertNotNull(r.jointHighFrameAfter(120, setOf("a", "b")))
        assertNull(r.jointHighFrameAfter(120, setOf("missing")))
        r.updateIdentity(identity("a", content = 2))
        assertNull(r.jointHighFrameAfter(120, setOf("a", "b")))
    }

    @Test fun lifecycleFrameAllowsCurrentCoveredLowResolutionButNeverReportsHigh() {
        val a = identity("a"); val b = identity("b")
        val r = recorder(a, b)
        val low = layer("pdf").copy(highArea = 0.0, lowArea = 100.0)
        val expected = listOf(a, b).map { mapOf<String, Any?>("ownerId" to it.ownerId,
            "noteId" to it.noteId, "branchId" to it.branchId, "contentRevision" to it.contentRevision) }
        r.recordPane(1, pane(a, pdf = low), 130)
        r.recordPane(1, pane(b), 130)
        r.frameCommitted(1, 140)
        assertNotNull(r.jointContentFrameAfter(120, expected))
        assertNull(r.jointHighFrameAfter(120, setOf("a", "b")))
        assertNull(r.jointContentFrameAfter(150, expected))
        assertNull(r.jointContentFrameAfter(120, listOf(expected[0], expected[0])))
        assertNull(r.jointContentFrameAfter(120, listOf(expected[0] + ("contentRevision" to 2L), expected[1])))
        r.updateIdentity(a.copy(contentRevision = 2))
        assertNull(r.jointContentFrameAfter(120, expected))
    }

    @Test fun contentFramesSinceListsEveryAcceptedCommittedFrameOldestFirst() {
        val a = identity("a")
        val r = recorder(a)
        val expected = listOf(mapOf<String, Any?>("ownerId" to a.ownerId, "noteId" to a.noteId,
            "branchId" to a.branchId, "contentRevision" to a.contentRevision))
        r.recordPane(1, pane(a), 100); r.frameCommitted(1, 110)
        r.recordPane(2, pane(a, pdf = layer("pdf").copy(highArea = 0.0, lowArea = 100.0)), 130); r.frameCommitted(2, 140)
        r.recordPane(3, pane(a), 150); r.frameCommitted(3, 160)
        r.recordPane(4, pane(a), 170)
        assertEquals(listOf(2L, 3L), r.jointContentFramesSince(120, expected).map { it["frameToken"] })
        assertEquals(r.jointContentFrameAfter(120, expected), r.jointContentFramesSince(120, expected).last())
    }

    @Test fun committedFramesSinceMarksWhichFramesWouldBeAccepted() {
        val a = identity("a")
        val r = recorder(a)
        val expected = listOf(mapOf<String, Any?>("ownerId" to a.ownerId, "noteId" to a.noteId,
            "branchId" to a.branchId, "contentRevision" to a.contentRevision))
        r.recordPane(1, pane(a), 100); r.frameCommitted(1, 110)
        r.recordPane(2, pane(a, ink = layer("ink").copy(contentValid = false, unknownReason = "visible-content-not-materialized")), 130)
        r.frameCommitted(2, 140)
        r.recordPane(3, pane(a), 150); r.frameCommitted(3, 160)
        r.recordPane(4, pane(a), 170)
        val frames = r.committedFramesSince(120, expected)
        assertEquals(listOf(2L, 3L), frames.map { it["frameToken"] })
        assertEquals(listOf(false, true), frames.map { it["accepted"] })
        assertEquals(listOf(a.ownerId), frames.last()["currentIdentityOwners"])
        assertEquals(mapOf(a.ownerId to "content-not-covered"), frames.first()["rejections"])
        assertEquals(emptyMap<String, String>(), frames.last()["rejections"])
    }

    @Test fun rejectionsNameTheFailedRuleAndTheIdentityFieldsThatMoved() {
        val a = identity("a")
        val r = recorder(a)
        val expected = listOf(mapOf<String, Any?>("ownerId" to a.ownerId, "noteId" to a.noteId,
            "branchId" to a.branchId, "contentRevision" to a.contentRevision))
        r.recordPane(1, pane(a), 130); r.frameCommitted(1, 140)
        assertEquals(emptyMap<String, String>(), r.latestContentFrameRejections(120, expected)["rejections"])
        val moved = a.copy(geometryRevision = 9, viewportGeneration = 2)
        r.updateIdentity(moved)
        val frame = r.committedFramesSince(120, expected).single()
        assertEquals(mapOf(a.ownerId to "identity-not-current"), frame["rejections"])
        assertEquals(mapOf(a.ownerId to mapOf("geometryRevision" to listOf(1L, 9L), "viewportGeneration" to listOf(1L, 2L))),
            frame["identityDiffs"])
        assertEquals(mapOf(a.ownerId to "identity-not-current"), r.latestContentFrameRejections(120, expected)["rejections"])
        r.recordPane(2, pane(moved), 150); r.frameCommitted(2, 160)
        val stale = listOf(expected.single() + ("contentRevision" to 5L))
        assertEquals(mapOf(a.ownerId to "content-revision-mismatch:1!=5"), r.latestContentFrameRejections(120, stale)["rejections"])
        assertEquals(mapOf("*" to "drawn-before"), r.latestContentFrameRejections(170, expected)["rejections"])
        assertEquals(mapOf("other" to "pane-missing"),
            r.latestContentFrameRejections(120, listOf(expected.single() + ("ownerId" to "other")))["rejections"])
    }

    @Test fun traceRecordsOnlyWhileArmed() {
        val a = identity("a")
        val r = recorder(a)
        r.updateIdentity(a.copy(viewportGeneration = 2), "draw")
        r.layoutRevisionBumped(1, 3, "apply-materialization", null)
        assertFalse(r.traceArmed)
        r.armTrace(true)
        assertEquals(emptyList<Any?>(), r.traceSince(0)["identityChanges"])
        now = 200
        r.updateIdentity(a.copy(viewportGeneration = 2), "draw")
        r.updateIdentity(a.copy(viewportGeneration = 3), "dispatch")
        r.layoutRevisionBumped(1, 4, "apply-materialization", mapOf("removedPageIds" to listOf(7L)))
        val trace = r.traceSince(150)
        val changes = trace["identityChanges"] as List<*>
        assertEquals(1, changes.size)
        assertEquals(mapOf("atNanos" to 200L, "ownerId" to a.ownerId, "paneId" to a.paneId, "source" to "dispatch",
            "valid" to true, "changed" to mapOf("viewportGeneration" to listOf(2L, 3L))), changes.single())
        assertEquals(listOf("apply-materialization"), (trace["layoutRevisions"] as List<*>).map { (it as Map<*, *>)["source"] })
        r.renderDispatchTraced(a.ownerId, "ViewportChanged", 3)
        assertEquals(listOf(mapOf("atNanos" to 200L, "ownerId" to a.ownerId, "event" to "ViewportChanged", "sceneGeneration" to 3L)),
            r.traceSince(150)["renderDispatches"])
        r.armTrace(false)
        r.updateIdentity(a.copy(viewportGeneration = 4), "draw")
        assertEquals(1, (r.traceSince(0)["identityChanges"] as List<*>).size)
    }

    @Test fun repeatedRenderDispatchesAreCountedByKind() {
        val r = recorder(identity())
        assertEquals(emptyMap<String, Long>(), r.snapshot()["renderDispatchCounts"])
        r.renderDispatchCounted("repeat-coalescible"); r.renderDispatchCounted("repeat-coalescible")
        r.renderDispatchCounted("repeat-with-view-input-change")
        assertEquals(mapOf("repeat-coalescible" to 2L, "repeat-with-view-input-change" to 1L), r.snapshot()["renderDispatchCounts"])
    }

    @Test fun lifecycleFrameRejectsMissingInvalidUnknownAndNonfiniteContent() {
        val id = identity(); val expected = listOf(mapOf<String, Any?>("ownerId" to id.ownerId,
            "noteId" to id.noteId, "branchId" to id.branchId, "contentRevision" to id.contentRevision))
        for (bad in listOf(layer("pdf").copy(missingArea = 10.0),
            layer("pdf").copy(contentValid = false), layer("pdf").copy(applicability = "unknown"),
            layer("pdf").copy(highArea = Double.NaN), layer("pdf").copy(invalidContentArea = 1.0))) {
            val r = recorder(id)
            r.recordPane(1, pane(id, pdf = bad), 130); r.frameCommitted(1, 140)
            assertNull(r.jointContentFrameAfter(120, expected))
        }
        val r = recorder(id)
        r.recordPane(1, PaneQualityFrame(id, listOf(layer("ink"))), 130); r.frameCommitted(1, 140)
        assertNull(r.jointContentFrameAfter(120, expected))
    }

    @Test fun partialGeometryAndIncompleteLayersCannotComplete() {
        val pageTwo = QualityRect(20.0, 0.0, 30.0, 10.0)
        val twoPage = measureLayerQuality("pdf", listOf(full, pageTwo), listOf(QualityDrawRegion(full, 1.0)), 1.0, "visible")
        assertEquals(100.0, twoPage.highArea, 0.0)
        assertFalse(twoPage.complete)
        assertFalse(PaneQualityFrame(identity(), listOf(layer("pdf"), layer("ink", false))).complete)
        assertFalse(PaneQualityFrame(identity(), listOf(layer("pdf"), layer("ink"), layer("other"))).complete)
    }

    @Test fun staleViewOldFrameCannotCompleteButAnOlderDemandRevisionOfTheSameViewCan() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        r.recordPane(2, pane(id)); r.frameCommitted(2, 99) // before the stop
        assertEquals("pending", r.stop(stop)!!.status)

        val newer = identity(pdf = 2)
        r.demandPublished(newer, "pdf", true); r.demandPublished(newer, "ink", true)
        // Same view and content, complete: what is shown already meets the newer demand (§17.13).
        r.recordPane(3, pane(id)); r.frameCommitted(3, 300)
        assertEquals("completed", r.stop(stop)!!.status)
        assertEquals("displayed-at-final-demand", r.stop(stop)!!.completion)
        assertEquals(300L, r.stop(stop)!!.terminalAtNanos)
        now = 500L // demands published before a stop do not end it
        val second = r.beginStop(newer, "gesture", "test")
        assertEquals("pending", r.stop(second)!!.status)
        r.updateIdentity(newer.copy(viewport = QualityRect(1.0, 0.0, 11.0, 10.0), viewportGeneration = 2))
        assertEquals("superseded", r.stop(second)!!.status)
        assertEquals(listOf("viewport"), r.stop(second)!!.supersededBy)
    }

    @Test fun finalDemandThatChangesNoPixelsEndsAtItsPublication() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.demandPublished(id, "pdf", true)
        r.recordPane(1, pane(id), 110); r.frameCommitted(1, 120)
        assertEquals("pending", r.stop(stop)!!.status) // ink final demand not yet published
        now = 150L
        val bumped = id.copy(inkDemandRevision = 2)
        r.demandPublished(bumped, "ink", true)
        val result = r.stop(stop)!!
        assertEquals("completed", result.status)
        assertEquals("displayed-at-final-demand", result.completion)
        assertEquals(150L, result.terminalAtNanos)
        assertEquals(1L, result.frameToken)
        assertEquals(120L, result.frameCommittedAtNanos)
    }

    @Test fun aTraversalStillAwaitingItsCommitDoesNotHoldTheDisplayedTerminal() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.recordPane(1, pane(id), 110); r.frameCommitted(1, 120)
        r.recordPane(2, pane(id), 130) // changes nothing; its commit arrives with the next real render
        now = 150L
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        assertEquals(150L, r.stop(stop)!!.terminalAtNanos)
        assertEquals("displayed-at-final-demand", r.stop(stop)!!.completion)
    }

    @Test fun displayedTerminalNeedsEveryShownFrameComplete() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.recordPane(1, pane(id), 110); r.frameCommitted(1, 120)
        r.recordPane(2, pane(id, ink = layer("ink", false)), 130) // drawn, commit pending, incomplete
        now = 150L
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        assertEquals("pending", r.stop(stop)!!.status)
        r.frameCommitted(2, 160)
        assertEquals("pending", r.stop(stop)!!.status)
        r.recordPane(3, pane(id), 170); r.frameCommitted(3, 180)
        assertEquals("frame-after-final-demand", r.stop(stop)!!.completion)
        assertEquals(180L, r.stop(stop)!!.terminalAtNanos)
    }

    @Test fun displayedTerminalNeedsEveryExpectedPane() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        val stop = r.beginStop(a, "gesture", "test")
        r.recordPane(1, pane(a), 110); r.frameCommitted(1, 120)
        now = 150L
        listOf(a, b).forEach { r.demandPublished(it, "pdf", true); r.demandPublished(it, "ink", true) }
        assertEquals("pending", r.stop(stop)!!.status) // b has never been shown
        r.recordPane(2, pane(b), 160); r.frameCommitted(2, 170)
        assertEquals("displayed-at-final-demand", r.stop(stop)!!.completion)
        assertEquals(170L, r.stop(stop)!!.terminalAtNanos)
    }

    @Test fun firstHighBlockDoesNotProveWholeRequiredArea() {
        val q = measureLayerQuality("pdf", listOf(full), listOf(
            QualityDrawRegion(QualityRect(0.0, 0.0, 5.0, 10.0), 1.0)), 1.0, "visible")
        assertEquals(50.0, q.highArea, 0.0)
        assertFalse(q.complete)
    }

    @Test fun unknownRequiredIsNotApplicableAndCannotComplete() {
        val q = measureLayerQuality("pdf", null, emptyList(), 1.0, "visible")
        assertEquals("unknown", q.applicability)
        assertFalse(q.complete)
        val na = measureLayerQuality("pdf", emptyList(), emptyList(), 1.0, "visible")
        assertEquals("not-applicable", na.applicability)
        assertTrue(na.complete)
    }

    @Test fun cachedButNotDrawnPixelsRemainMissing() {
        val q = measureLayerQuality("pdf", listOf(full), emptyList(), 1.0, "visible")
        assertEquals(100.0, q.missingArea, 0.0)
        assertFalse(q.complete)
    }

    @Test fun nearHighStartsStrictlyAboveNinetyPercent() {
        val atLimit = measureLayerQuality("pdf", listOf(full), listOf(QualityDrawRegion(full, .9)), 1.0, "visible")
        assertEquals(0.0, atLimit.nearHighArea, 0.0)
        assertEquals(100.0, atLimit.lowArea, 0.0)
        val target = measureLayerQuality("pdf", listOf(full), listOf(QualityDrawRegion(full, .95)), 1.0, "visible")
        assertEquals(100.0, target.nearHighArea, 0.0)
    }

    @Test fun pdfPainterOrderLowOverlayBeatsOldHigh() {
        val q = measureLayerQuality("pdf", listOf(full), listOf(
            QualityDrawRegion(full, 1.0), QualityDrawRegion(full, .5)), 1.0, "visible")
        assertEquals(0.0, q.highArea, 0.0)
        assertEquals(100.0, q.lowArea, 0.0)
    }

    @Test fun transparentAppendedVectorDoesNotUpgradeOldInk() {
        val q = measureLayerQuality("ink", listOf(full), listOf(
            QualityDrawRegion(full, .5), QualityDrawRegion(full, 1.0, vector = true)), 1.0, "visible")
        assertEquals(100.0, q.lowArea, 0.0)
        assertEquals(0.0, q.vectorArea, 0.0)
        assertFalse(q.complete)
    }

    @Test fun invalidContentRejectsOtherwiseHighDisplay() {
        val q = measureLayerQuality("pdf", listOf(full), listOf(QualityDrawRegion(full, 1.0, contentValid = false)), 1.0, "visible")
        assertFalse(q.contentValid)
        assertFalse(q.complete)
        assertEquals(100.0, q.invalidContentArea, 0.0)
    }

    @Test fun vectorHighDisplayIsCompleteButTileFlagRemainsDistinct() {
        val q = measureLayerQuality("pdf", listOf(full), listOf(QualityDrawRegion(full, .1, vector = true)), 1.0, "visible")
        assertTrue(q.complete)
        assertEquals(100.0, q.vectorArea, 0.0)
        assertFalse(q.allHighTilesComplete)
        assertTrue(measureLayerQuality("pdf", listOf(full), listOf(QualityDrawRegion(full, .1, vector = true)), 1.0, "visible", allHighTilesComplete = true).allHighTilesComplete)
    }

    @Test fun completionUsesFrameCommitTimeNotPollingTime() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        r.recordPane(4, pane(id), 120); now = 900; r.frameCommitted(4, 500)
        val result = r.stop(stop)!!
        assertEquals(500L, result.frameCommittedAtNanos)
        assertEquals(500L, result.terminalAtNanos)
    }

    @Test fun newInputAndContentAreSupersededNotZeroed() {
        val id = identity(); val r = recorder(id); val first = r.beginStop(id, "gesture", "test")
        r.interactionStarted(id.ownerId)
        assertEquals("superseded", r.stop(first)!!.status)
        val second = r.beginStop(id, "gesture", "test")
        r.updateIdentity(identity(content = 2))
        assertEquals("superseded", r.stop(second)!!.status)
        assertEquals(listOf("content"), r.stop(second)!!.supersededBy)
        assertEquals(listOf("content"), r.stop(second)!!.asMap()["supersededBy"])
    }

    @Test fun unknownDetailIsExportedOnlyWhenPresent() {
        val plain = LayerQuality("ink", "unknown", "unknown", contentValid = false, unknownReason = "no-measured-display-list")
        assertFalse("unknownDetail" in plain.asMap())
        val stale = plain.copy(unknownReason = "display-stamp-transform-changed",
            unknownDetail = mapOf("drewThisTraversal" to false))
        assertEquals(mapOf("drewThisTraversal" to false), stale.asMap()["unknownDetail"])
    }

    @Test fun suspendedClosedAndTimeoutAreTerminalReasons() {
        val id = identity(); val r = recorder(id)
        val suspended = r.beginStop(id, "suspended", "test"); r.removeOwner(id.ownerId, "suspended")
        assertEquals("suspended", r.stop(suspended)!!.status)
        val closedId = identity("closed"); val closed = r.beginStop(closedId, "gesture", "test"); r.removeOwner("closed", "closed")
        assertEquals("closed", r.stop(closed)!!.status)
        val timedId = identity("timed"); val timed = r.beginStop(timedId, "gesture", "test")
        now += 20_000_000_000L; r.expire()
        assertEquals("timeout", r.stop(timed)!!.status)
    }

    @Test fun boundedRecorderOverflowIsExplicit() {
        val r = CanvasMeasurementRecorder(clock, capacity = 1)
        r.task("pdf", "a", 1, 1, "start"); r.task("pdf", "a", 1, 2, "done")
        r.workload(mapOf("cacheState" to "first-open")); r.workload(mapOf("cacheState" to "warm"))
        assertEquals(2L, r.snapshot()["overflowCount"])
    }

    @Test fun noCorrespondingContentIsNAButNoApplicableLayersNeverCompletes() {
        val naPdf = measureLayerQuality("pdf", emptyList(), emptyList(), 1.0, "no-content")
        assertEquals("not-applicable", naPdf.applicability)
        val noLayers = PaneQualityFrame(identity(), listOf(
            LayerQuality("pdf", "not-applicable", "no-content"),
            LayerQuality("ink", "not-applicable", "no-content"),
        ))
        assertFalse(noLayers.complete)
        val staleInk = measureLayerQuality("ink", emptyList(), listOf(QualityDrawRegion(full, 1.0, contentValid = false)), 1.0, "content-bounds")
        assertEquals("unknown", staleInk.applicability)
        assertFalse(PaneQualityFrame(identity(), listOf(layer("pdf"), staleInk)).complete)
    }

    @Test fun differentTraversalPanesAndIncompleteOtherPaneCannotComplete() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        val stop = r.beginStop(a, "gesture", "test")
        r.demandPublished(a, "pdf", true); r.demandPublished(a, "ink", true)
        r.recordPane(1, pane(a)); r.frameCommitted(1, 200)
        r.recordPane(2, pane(b)); r.frameCommitted(2, 210)
        assertEquals("pending", r.stop(stop)!!.status)
        r.recordPane(3, pane(a)); r.recordPane(3, pane(b, ink = layer("ink", false))); r.frameCommitted(3, 220)
        assertEquals("pending", r.stop(stop)!!.status)
    }

    @Test fun checkpointKeepsPendingTargetsAndExportsTerminalEvidence() {
        val a = identity("a"); val r = recorder(a)
        val stop = r.beginStop(a, "gesture", "test")
        r.demandPublished(a, "pdf", true); r.demandPublished(a, "ink", true)
        r.recordPane(1, pane(a, ink = layer("ink", false))); r.frameCommitted(1, 200)
        val pending = r.exportSegment()["stops"] as List<*>
        assertEquals(1, pending.size)
        assertEquals("pending", r.stop(stop)!!.status)
        r.recordPane(2, pane(a)); r.frameCommitted(2, 300)
        val terminal = r.exportSegment()["stops"] as List<*>
        assertEquals("completed", (terminal.single() as Map<*, *>)["status"])
        assertTrue((r.snapshot()["stops"] as List<*>).isEmpty())
    }

    @Test fun splittingBeforeTheEditBurstPreservesEveryTaskAtTheOriginalCapacity() {
        val r = recorder(identity())
        repeat(12_000) { r.task("pdf", "owner", 1, it.toLong(), "queued") }
        val visible = r.exportSegment()["tasks"] as List<*>
        repeat(8_000) { r.task("pdf", "owner", 1, (12_000 + it).toLong(), "queued") }
        val edited = r.exportSegment()["tasks"] as List<*>
        val ids = (visible + edited).map { (it as Map<*, *>)["taskId"] }
        assertEquals((0L until 20_000L).toList(), ids)
        assertEquals(0L, r.evidenceOverflowCount())
        assertTrue((r.snapshot()["tasks"] as List<*>).isEmpty())
    }

    @Test fun anUnsplitOverfullTaskQueueStillFailsInsteadOfSilentlyRelaxingTheGate() {
        val r = recorder(identity())
        repeat(20_000) { r.task("pdf", "owner", 1, it.toLong(), "queued") }
        assertEquals(16_384, (r.snapshot()["tasks"] as List<*>).size)
        assertEquals(3_616L, r.evidenceOverflowCount())
        r.exportSegment()
        assertEquals(3_616L, r.evidenceOverflowCount())
    }

    @Test fun sweepUnionDoesNotDoubleCountDenseDuplicatesOrOverlap() {
        val repeated = List(10_000) { full }
        assertEquals(listOf(full), disjointQualityRects(repeated))
        val overlap = disjointQualityRects(listOf(full, QualityRect(5.0, 5.0, 15.0, 15.0)))!!
        assertEquals(175.0, overlap.sumOf { it.area }, 0.0)
        overlap.forEachIndexed { i, rect -> overlap.drop(i + 1).forEach { assertNull(rect.intersect(it)) } }
        assertNull(disjointQualityRects(listOf(full, QualityRect(Double.NaN, 0.0, 1.0, 1.0))))
    }

    @Test fun latePaneOrRepeatedCommitCannotRewriteSubmittedFrame() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        val stop = r.beginStop(a, "gesture", "test")
        r.demandPublished(a, "pdf", true); r.demandPublished(a, "ink", true)
        r.recordPane(1, pane(a)); r.frameCommitted(1, 200)
        r.recordPane(1, pane(b)); r.frameCommitted(1, 300)
        assertEquals("pending", r.stop(stop)!!.status)
        val frames = r.snapshot()["frames"] as List<*>
        assertEquals(200L, (frames.single() as Map<*, *>)["committedAtNanos"])
    }

    @Test fun dirtyHostReplacesReusedSampleWithinSameTraversal() {
        val id = identity(); val r = recorder(id)
        val stop = r.beginStop(id, "gesture", "test")
        r.recordPane(1, pane(id, ink = layer("ink", false)), 110)
        now = 120
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        r.recordPane(1, pane(id), 130)
        r.frameCommitted(1, 140)
        assertEquals("completed", r.stop(stop)!!.status)
        val frames = r.snapshot()["frames"] as List<*>
        assertEquals(130L, (frames.single() as Map<*, *>)["drawnAtNanos"])
        assertFalse(r.hasPendingStops())
    }

    @Test fun rebasedSecondPageDrawUsesCanonicalDenominator() {
        val local = QualityRect(0.0, 0.0, 10.0, 10.0)
        val second = QualityRect(20.0, 100.0, 30.0, 110.0)
        assertEquals(second, pageDrawRectInDocument(local, local, second))
        assertEquals(second, pageDrawRectInDocument(second, second, second))
        val q = measureLayerQuality("pdf", listOf(full, second), listOf(
            QualityDrawRegion(full, 1.0), QualityDrawRegion(pageDrawRectInDocument(local, local, second), 1.0)), 1.0, "visible")
        assertEquals(200.0, q.highArea, 0.0)
        assertTrue(q.complete)
    }

    @Test fun initialLoadRetargetPreservesOriginalColdClockAndInvalidTarget() {
        val r = CanvasMeasurementRecorder(clock)
        r.workload(mapOf("noteId" to 1L, "fixtureId" to "fixture", "cacheState" to "first-open",
            "trajectoryId" to "first-open-v1", "startedAtNanos" to 100L))
        val first = identity(); r.updateIdentity(first)
        now = 110
        val ready = first.copy(viewportGeneration = 2, viewport = QualityRect(0.0, 1.0, 10.0, 11.0))
        r.updateIdentity(ready)
        r.recordPane(1, pane(ready), 120); r.frameCommitted(1, 200)
        val cold = (r.snapshot()["coldViews"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf("superseded", "completed"), cold.map { it["status"] })
        assertEquals(listOf(100L, 100L), cold.map { it["requestedAtNanos"] })
        assertEquals(200L, cold.last()["firstNoMissingFrameAtNanos"])
        assertEquals(200L, cold.last()["firstJointHighFrameAtNanos"])
        assertFalse(r.hasPendingMeasurements())
    }

    @Test fun coldViewCompletesOnAFrameWhoseOnlyDifferenceIsAnOlderDemandRevision() {
        // Phase 9 §5.1: the full-HIGH frame commits, then a demand revision moves on and the redraw that
        // shows it changes no pixel, so it never commits. The view is visibly complete at the first commit.
        val r = CanvasMeasurementRecorder(clock)
        r.workload(mapOf("noteId" to 1L, "fixtureId" to "fixture", "cacheState" to "first-open",
            "trajectoryId" to "first-open-v2", "startedAtNanos" to 100L))
        val shown = identity(); r.updateIdentity(shown)
        r.recordPane(1, pane(shown, pdf = layer("pdf", complete = false)), 110); r.frameCommitted(1, 120)
        val newer = shown.copy(inkDemandRevision = 2L)
        r.recordPane(2, pane(shown), 130)
        r.updateIdentity(newer)
        r.frameCommitted(2, 140)
        val cold = (r.snapshot()["coldViews"] as List<*>).single() as Map<*, *>
        assertEquals("completed", cold["status"])
        assertEquals("demand-revision-only", cold["completionBasis"])
        assertEquals(120L, cold["firstContentFrameAtNanos"])
        assertEquals(140L, cold["firstJointHighFrameAtNanos"])
        assertEquals(shown.asMap(), cold["target"])
        assertEquals(newer.asMap(), cold["registeredTarget"])
    }

    @Test fun coldViewDoesNotCompleteOnAFrameOfAnotherView() {
        val r = CanvasMeasurementRecorder(clock)
        r.workload(mapOf("noteId" to 1L, "fixtureId" to "fixture", "cacheState" to "first-open",
            "trajectoryId" to "first-open-v2", "startedAtNanos" to 100L))
        val before = identity(); r.updateIdentity(before)
        r.recordPane(1, pane(before), 110)
        r.updateIdentity(before.copy(viewport = QualityRect(0.0, 5.0, 10.0, 15.0), viewportGeneration = 2))
        r.frameCommitted(1, 120)
        val cold = (r.snapshot()["coldViews"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf("superseded", "pending"), cold.map { it["status"] })
        assertNull(cold.last()["firstContentFrameAtNanos"])
    }

    /** Phase 9 record §12: a cold jump's view follows the jump to its destination, timed from the jump command. */
    @Test fun coldJumpFollowsTheViewToWhereTheJumpLands() {
        val r = CanvasMeasurementRecorder(clock)
        val before = identity(); r.updateIdentity(before)
        r.workload(mapOf("noteId" to 1L, "fixtureId" to "fixture", "cacheState" to "cold-raster",
            "trajectoryId" to "cold-jump-v1", "startedAtNanos" to 100L))
        val landed = before.copy(viewport = QualityRect(0.0, 500.0, 10.0, 510.0), viewportGeneration = 2)
        r.updateIdentity(landed)
        r.recordPane(1, pane(landed), 110)
        r.frameCommitted(1, 120)
        val cold = (r.snapshot()["coldViews"] as List<*>).map { it as Map<*, *> }
        assertEquals("completed", cold.last()["status"])
        assertEquals(100L, cold.last()["requestedAtNanos"])
        assertEquals(landed.asMap()["viewport"], (cold.last()["target"] as Map<*, *>)["viewport"])
    }

    @Test fun geometryBeforeLayoutIsNotAColdViewOrExpectedPane() {
        val r = CanvasMeasurementRecorder(clock)
        r.workload(mapOf("noteId" to 1L, "fixtureId" to "fixture", "cacheState" to "first-open", "startedAtNanos" to 100L))
        r.updateIdentity(identity().copy(viewport = QualityRect(0.0, 0.0, 0.0, 0.0)))
        assertTrue(r.ownerIdentities().isEmpty())
        assertTrue((r.snapshot()["coldViews"] as List<*>).isEmpty())
        r.updateIdentity(identity())
        assertEquals(1, (r.snapshot()["coldViews"] as List<*>).size)
    }

    @Test fun completedOuterWorkloadIsRepublishedAfterNestedCheckpointWithoutOwningNewFrames() {
        val r = CanvasMeasurementRecorder(clock)
        val outer = linkedMapOf<String, Any?>("startedAtNanos" to 1L, "fixtureId" to "outer")
        r.workload(outer)
        r.workload(mapOf("startedAtNanos" to 2L, "fixtureId" to "inner"))
        r.exportSegment()
        outer["finishedAtNanos"] = 3L
        r.workloadCompleted(outer); r.workloadCompleted(outer)
        val workloads = r.snapshot()["workloads"] as List<*>
        assertEquals(2, workloads.size)
        assertEquals(3L, (workloads.last() as Map<*, *>)["finishedAtNanos"])
        r.recordPane(1L, pane(identity()), 110L)
        assertEquals(2L, ((r.snapshot()["frames"] as List<*>).single() as Map<*, *>)["workloadId"])
    }

    @Test fun allocationEvidenceCannotOverrideCanonicalTaskIdentity() {
        val r = CanvasMeasurementRecorder(clock)
        r.task("pdf", "owner", 2, 1, "output-allocated", evidence = mapOf("layer" to "ink", "newOutputBytes" to 100L))
        val task = (r.snapshot()["tasks"] as List<*>).single() as Map<*, *>
        assertEquals("pdf", task["layer"])
        assertEquals(100L, task["newOutputBytes"])
    }

    @Test fun historyDenominatorExcludesOnlyProvenPageClippedContent() {
        val bounds = listOf(QualityRect(-2.0, 2.0, 3.0, 4.0), QualityRect(9.0, 5.0, 12.0, 6.0))
        val required = pageClippedQualityRects(bounds, full)!!
        val quality = measureLayerQuality("ink", required, listOf(QualityDrawRegion(full, 1.0)), 1.0, "content-bounds")
        assertEquals(7.0, quality.requiredArea, 0.0)
        assertTrue(quality.complete)
        assertFalse(measureLayerQuality("ink", required, listOf(QualityDrawRegion(
            QualityRect(0.0, 0.0, 2.0, 10.0), 1.0)), 1.0, "content-bounds").complete)
        assertNull(pageClippedQualityRects(listOf(QualityRect(Double.NaN, 0.0, 1.0, 1.0)), full))
    }

    @Test fun finalDemandUsesProducerEventTimeAndReportsMissingLayer() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        now = 500
        r.demandPublished(id, "pdf", true, 110)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        assertTrue(r.stop(stop)!!.finalDemandPublications.any { it["layer"] == "ink" && it["status"] == "missing" })
        r.demandPublished(id, "ink", true, 120)
        assertEquals(120L, r.stop(stop)!!.demandPublishedAtNanos)
        r.recordPane(1, pane(id), 130); r.frameCommitted(1, 140)
        r.interactionStarted(id.ownerId)
        assertEquals("completed", r.stop(stop)!!.status)
        assertEquals(140L, r.stop(stop)!!.frameCommittedAtNanos)
    }

    @Test fun invalidRevisionIdentityCannotProveCompletion() {
        val id = identity()
        listOf(id.copy(contentRevision = -1), id.copy(pdfDemandRevision = -1), id.copy(inkDemandRevision = -1)).forEach {
            assertFalse(it.valid)
            assertFalse(pane(it).complete)
        }
        // Source/layout identities are signed hashes, not monotonically increasing counters.
        assertTrue(id.copy(pdfRevision = -1, geometryRevision = -1).valid)
    }

    @Test fun invalidCurrentIdentityCannotReusePreviouslyCompleteFrame() {
        val id = identity(); val r = recorder(id)
        r.recordPane(1, pane(id)); r.frameCommitted(1, 110)
        assertTrue(r.jointHighComplete())
        val stop = r.beginStop(id, "gesture", "test")
        r.updateIdentity(id.copy(viewport = QualityRect(0.0, 0.0, 0.0, 0.0)))
        assertFalse(r.jointHighComplete())
        assertEquals("superseded", r.stop(stop)!!.status)
        assertEquals("invalid-current-identity", r.stop(stop)!!.failureReason)
    }

    @Test fun visualSettleAcceptsADemandRevisionThatMovedOnAfterTheLastFrame() {
        val id = identity(); val r = recorder(id)
        assertFalse(r.jointHighSettled())  // nothing committed yet
        r.recordPane(1, pane(id)); r.frameCommitted(1, 110)
        assertTrue(r.jointHighComplete()); assertEquals("exact", r.jointHighSettleBasis())
        // A demand republished after the last frame draws nothing when no pixel changes (Phase 8B §8.3).
        r.updateIdentity(id.copy(inkDemandRevision = id.inkDemandRevision + 1), "demand-published")
        assertFalse(r.jointHighComplete())
        assertTrue(r.jointHighSettled()); assertEquals("demand-revision-only", r.jointHighSettleBasis())
        // A different view or content is never settled by the old frame, and neither is an unfinished layer.
        r.updateIdentity(id.copy(inkDemandRevision = id.inkDemandRevision + 1, contentRevision = id.contentRevision + 1))
        assertFalse(r.jointHighSettled()); assertEquals("unsettled", r.jointHighSettleBasis())
        val moving = recorder(id); moving.recordPane(1, pane(id, ink = layer("ink", complete = false))); moving.frameCommitted(1, 110)
        assertFalse(moving.jointHighSettled())
    }

    @Test fun visualSettleSinceACacheClearIgnoresFramesDrawnBeforeIt() {
        // Phase 9 §10.5 option A: after a measurement cache clear, the complete frame from before the clear
        // must not count as the refilled current view.
        val id = identity(); val r = recorder(id)
        r.recordPane(1, pane(id), 110); r.frameCommitted(1, 120)
        assertTrue(r.jointHighSettled())
        assertFalse(r.jointHighSettled(sinceNanos = 130))
        r.recordPane(2, pane(id, pdf = layer("pdf", complete = false)), 140); r.frameCommitted(2, 150)
        assertFalse(r.jointHighSettled(sinceNanos = 130))
        r.recordPane(3, pane(id), 160); r.frameCommitted(3, 170)
        assertTrue(r.jointHighSettled(sinceNanos = 130))
    }

    @Test fun visualSettleNeedsEveryRegisteredPane() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        r.recordPane(1, pane(a)); r.frameCommitted(1, 110)
        assertFalse(r.jointHighSettled())
        r.recordPane(2, pane(a)); r.recordPane(2, pane(b.copy(pdfDemandRevision = 9))); r.frameCommitted(2, 120)
        assertEquals("demand-revision-only", r.jointHighSettleBasis())
    }

    @Test fun transitionFinishedIsFoundOnlyForItsOwnerAtOrAfterTheEdit() {
        val r = recorder(identity("a"))
        now = 100; r.task("ink", "a", 3, 0, "transition-finished", timestampNanos = 100)
        now = 300; r.task("ink", "b", 4, 0, "transition-finished", timestampNanos = 300)
        r.task("ink", "a", 5, 0, "queued", timestampNanos = 310)
        r.task("ink", "a", 6, 0, "transition-finished", timestampNanos = 400)
        r.task("ink", "a", 7, 0, "transition-finished", timestampNanos = 500)
        assertEquals(400L, r.transitionFinishedSince("a", 150))
        assertEquals(100L, r.transitionFinishedSince("a", 0))
        assertNull(r.transitionFinishedSince("a", 501))
        assertNull(r.transitionFinishedSince("c", 0))
        // A task stamped before the edit can be appended after a later finish (stamp taken before the recorder lock).
        r.task("pdf", "a", 8, 0, "raster-end", timestampNanos = 140)
        assertEquals(400L, r.transitionFinishedSince("a", 150))
    }

    @Test fun everyPaneMustPublishItsCurrentFinalDemands() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        val stop = r.beginStop(a, "gesture", "test")
        r.demandPublished(a, "pdf", true); r.demandPublished(a, "ink", true)
        r.recordPane(1, pane(a)); r.recordPane(1, pane(b)); r.frameCommitted(1, 150)
        assertEquals("pending", r.stop(stop)!!.status)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        now = 160
        r.demandPublished(b, "pdf", true); r.demandPublished(b, "ink", true)
        r.recordPane(2, pane(a), 170); r.recordPane(2, pane(b), 170); r.frameCommitted(2, 180)
        assertEquals("completed", r.stop(stop)!!.status)
        assertEquals(160L, r.stop(stop)!!.demandPublishedAtNanos)
    }

    @Test fun staleLayerPublicationCannotAuthorizeANewerDemand() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        r.demandPublished(id, "pdf", true); r.demandPublished(id, "ink", true)
        val newer = id.copy(inkDemandRevision = 2)
        now = 120
        r.demandPublished(newer, "pdf", true)
        r.recordPane(1, pane(newer), 130); r.frameCommitted(1, 140)
        assertEquals("pending", r.stop(stop)!!.status)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        now = 150
        r.demandPublished(newer, "ink", true)
        r.recordPane(2, pane(newer), 160); r.frameCommitted(2, 170)
        assertEquals("completed", r.stop(stop)!!.status)
        assertEquals(150L, r.stop(stop)!!.demandPublishedAtNanos)
    }

    @Test fun stationaryPaneMayReuseCurrentDemandsButStoppedPaneMustRepublish() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        listOf(a, b).forEach { r.demandPublished(it, "pdf", true); r.demandPublished(it, "ink", true) }
        now = 120
        val stop = r.beginStop(a, "gesture", "test")
        r.updateIdentity(a)
        r.recordPane(1, pane(a), 130); r.recordPane(1, pane(b), 130); r.frameCommitted(1, 140)
        assertEquals("pending", r.stop(stop)!!.status)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        now = 150
        r.demandPublished(a, "pdf", true); r.demandPublished(a, "ink", true)
        r.recordPane(2, pane(a), 160); r.recordPane(2, pane(b), 160); r.frameCommitted(2, 170)
        assertEquals("completed", r.stop(stop)!!.status)
        assertEquals(150L, r.stop(stop)!!.demandPublishedAtNanos)
    }

    @Test fun firstDemandPublicationEvidenceSurvivesLaterRefreshesAndInvalidation() {
        val id = identity(); val r = recorder(id); val stop = r.beginStop(id, "gesture", "test")
        now = 130
        r.demandPublished(id, "pdf", true, 110); r.demandPublished(id, "ink", true, 120)
        val original = r.stop(stop)!!
        assertEquals(120L, original.firstDemandPublishedAtNanos)
        assertEquals(original.finalDemandPublications, original.firstFinalDemandPublications)

        r.demandPublished(id, "pdf", true, 125)
        assertEquals(125L, r.stop(stop)!!.demandPublishedAtNanos)
        assertEquals(120L, r.stop(stop)!!.firstDemandPublishedAtNanos)
        r.demandPublished(id.copy(inkDemandRevision = 2), "pdf", true, 126)
        assertNull(r.stop(stop)!!.demandPublishedAtNanos)
        assertEquals(120L, r.stop(stop)!!.firstDemandPublishedAtNanos)
        assertEquals(original.finalDemandPublications, r.stop(stop)!!.firstFinalDemandPublications)
        assertEquals(2, r.stop(stop)!!.asMap()["firstFinalDemandPublications"].let { it as List<*> }.size)
    }

    @Test fun missingAndPreStopPublicationsCannotLatchFirstDemandEvidence() {
        val a = identity("a"); val b = identity("b"); val r = recorder(a, b)
        listOf(a, b).forEach { r.demandPublished(it, "pdf", true, 90); r.demandPublished(it, "ink", true, 95) }
        now = 100
        val stop = r.beginStop(a, "gesture", "test")
        assertNull(r.stop(stop)!!.firstDemandPublishedAtNanos)
        assertTrue(r.stop(stop)!!.firstFinalDemandPublications.isEmpty())
        now = 130
        r.demandPublished(a, "pdf", true, 110)
        assertNull(r.stop(stop)!!.firstDemandPublishedAtNanos)
        r.demandPublished(a, "ink", true, 120)
        assertEquals(120L, r.stop(stop)!!.firstDemandPublishedAtNanos)
        assertEquals(120L, r.stop(stop)!!.firstFinalDemandPublications.filter { it["ownerId"] == "a" }
            .mapNotNull { it["publishedAtNanos"] as? Long }.max())
    }
}
