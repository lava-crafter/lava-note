// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistorySnapshotUiUpdatePolicyTest {
    @Test
    fun visibleExactCompletionSchedulesOneInvalidate() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(event(HistoryRenderRequestClass.VisibleExact), context())

        assertTrue(update.refreshCoverageReadiness)
        assertTrue(update.scheduleCoveragePlan)
        assertTrue(update.invalidateCanvas)
    }

    @Test
    fun progressiveCompletionDoesNotInvalidateCanvas() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(event(HistoryRenderRequestClass.ZoomOutProgressive), context())

        assertFalse(update.hasWork)
    }

    @Test
    fun directionalCompletionDoesNotInvalidateCanvas() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(event(HistoryRenderRequestClass.DirectionalPrefetch), context())

        assertFalse(update.hasWork)
    }

    @Test
    fun gapRecoveryCompletionDoesNotUsePrefetchUiInvalidationPath() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(
            event(HistoryRenderRequestClass.ZoomGapRecovery).copy(affectsCurrentPresentation = true),
            context(),
        )

        assertFalse(update.hasWork)
    }

    @Test
    fun unrelatedAnchorCompletionIsIgnored() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(event(HistoryRenderRequestClass.VisibleExact).copy(anchorGeneration = 2L), context())

        assertFalse(update.hasWork)
    }

    @Test
    fun mismatchNamesTheFirstFieldThatMakesResolveIgnoreTheCompletion() {
        val visible = event(HistoryRenderRequestClass.VisibleExact)

        assertEquals(null, HistorySnapshotUiUpdatePolicy.mismatch(visible, context()))
        assertEquals("anchor-generation", HistorySnapshotUiUpdatePolicy.mismatch(visible.copy(anchorGeneration = 2L), context()))
        assertEquals("rendering-inactive",
            HistorySnapshotUiUpdatePolicy.mismatch(visible.copy(anchorGeneration = 2L), context().copy(renderingActive = false)))
    }

    @Test
    fun buildingCoreFinalCompletionSchedulesActivationAndInvalidate() {
        val update = HistorySnapshotUiUpdatePolicy.coverageCoreActivated(context())

        assertTrue(update.refreshCoverageReadiness)
        assertTrue(update.scheduleCoveragePlan)
        assertTrue(update.invalidateCanvas)
    }

    @Test
    fun inactiveRenderingDropsPendingUiBatch() {
        val update = HistorySnapshotUiUpdatePolicy.resolve(event(HistoryRenderRequestClass.VisibleExact), context().copy(renderingActive = false))

        assertFalse(update.hasWork)
    }

    private fun context() = HistorySnapshotUiUpdateContext(
        renderingActive = true,
        anchorGeneration = 1L,
        sceneGeneration = 2L,
        contentRevision = 3L,
        noteId = 4L,
        branchId = "main",
        reuseContextSignature = "reuse",
    )

    private fun event(requestClass: HistoryRenderRequestClass) = HistoryTileCachedEvent(
        requestClass = requestClass,
        anchorGeneration = 1L,
        sceneGeneration = 2L,
        contentRevision = 3L,
        noteId = 4L,
        branchId = "main",
        reuseContextSignature = "reuse",
        pageId = 5L,
        scaleBucketBits = 1f.toBits(),
        tileX = 0,
        tileY = 0,
    )
}
