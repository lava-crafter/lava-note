package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class HistoryZoomOutCoveragePolicyTest {
    private val bounds = HistoryPrefetchRect(0f, 0f, 1000f, 1000f)

    @Test
    fun nearSourceMeetsVisibleDensityFloor() {
        val plan = plan(viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f)).near()

        assertTrue(plan.sourceScaleBucket / 2f >= 0.85f)
    }

    @Test
    fun primarySourceMeetsVisibleDensityFloorAtNearLowerScale() {
        val plan = plan(viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f)).primary()

        assertTrue(plan.sourceScaleBucket / (2f * 0.75f) >= 0.85f)
    }

    @Test
    fun centerViewportFitsBothTargetEnvelopes() {
        val viewport = HistoryPrefetchRect(400f, 400f, 600f, 600f)
        val plans = plan(viewport)

        assertTrue(plans.all { contains(it.outerDocumentRect, viewportForRatio(viewport, it.lowerLiveScaleRatio)) })
    }

    @Test
    fun allNineFocalPointsFitTheirFocusIndependentEnvelope() {
        val original = HistoryPrefetchRect(300f, 300f, 700f, 700f)
        for (xRatio in listOf(0f, 0.5f, 1f)) {
            for (yRatio in listOf(0f, 0.5f, 1f)) {
                for (ratio in listOf(0.75f, 0.5f)) {
                    val target = clampToBounds(zoomedViewportAroundFocal(original, ratio, xRatio, yRatio))
                    val envelope = HistoryZoomOutCoveragePolicy.focusIndependentEnvelope(original, bounds, ratio)
                    assertTrue("focal=($xRatio,$yRatio) ratio=$ratio", contains(envelope, target))
                }
            }
        }
    }

    @Test
    fun envelopeClampsAtDocumentCorners() {
        val viewports = listOf(
            HistoryPrefetchRect(0f, 0f, 200f, 200f),
            HistoryPrefetchRect(800f, 0f, 1000f, 200f),
            HistoryPrefetchRect(0f, 800f, 200f, 1000f),
            HistoryPrefetchRect(800f, 800f, 1000f, 1000f),
        )
        viewports.flatMap { viewport -> plan(viewport) }.forEach { band ->
            assertTrue(band.outerDocumentRect.left >= bounds.left)
            assertTrue(band.outerDocumentRect.top >= bounds.top)
            assertTrue(band.outerDocumentRect.right <= bounds.right)
            assertTrue(band.outerDocumentRect.bottom <= bounds.bottom)
            assertTrue(band.outerDocumentRect.width.isFinite())
            assertTrue(band.outerDocumentRect.height.isFinite())
            assertTrue(band.outerDocumentRect.width >= 0f)
            assertTrue(band.outerDocumentRect.height >= 0f)
        }
    }

    @Test
    fun bandsAreNested() {
        val viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f)
        val plans = plan(viewport)
        val near = plans.near()
        val primary = plans.primary()

        assertEquals(viewport, near.innerDocumentRect)
        assertEquals(near.outerDocumentRect, primary.innerDocumentRect)
        assertTrue(contains(near.outerDocumentRect, near.innerDocumentRect))
        assertTrue(contains(primary.outerDocumentRect, near.outerDocumentRect))
    }

    @Test
    fun viewportCoveringWholeDocumentProducesDegenerateEnvelopes() {
        val plans = plan(bounds)

        assertEquals(bounds, plans.near().innerDocumentRect)
        assertEquals(bounds, plans.near().outerDocumentRect)
        assertEquals(bounds, plans.primary().outerDocumentRect)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonPositiveStableScaleIsRejected() {
        HistoryZoomOutCoveragePolicy.buildPlan(0f, bounds, bounds, ::bucketScale)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonPositiveTargetRatioIsRejected() {
        HistoryZoomOutCoveragePolicy.focusIndependentEnvelope(bounds, bounds, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun targetRatioAboveOneIsRejected() {
        HistoryZoomOutCoveragePolicy.focusIndependentEnvelope(bounds, bounds, 1.01f)
    }

    @Test
    fun readinessTransitionsOnlyAfterEachBandIsComplete() {
        val nearPartial = HistoryZoomOutCoverageReadiness(true, 4, 3, 3, 3, false)
        assertTrue(!nearPartial.nearReady)
        assertTrue(!nearPartial.primaryReady)
        assertEquals(1f, nearPartial.guaranteedMinimumLiveScaleRatio, 0f)

        val nearComplete = HistoryZoomOutCoverageReadiness(true, 4, 4, 3, 0, false)
        assertTrue(nearComplete.nearReady)
        assertTrue(!nearComplete.primaryReady)
        assertEquals(0.75f, nearComplete.guaranteedMinimumLiveScaleRatio, 0f)

        val primaryComplete = HistoryZoomOutCoverageReadiness(true, 4, 4, 3, 3, false)
        assertTrue(primaryComplete.primaryReady)
        assertEquals(0.5f, primaryComplete.guaranteedMinimumLiveScaleRatio, 0f)
    }

    @Test
    fun readinessNeverBecomesReadyWithoutVisibleExact() {
        val readiness = HistoryZoomOutCoverageReadiness(false, 0, 0, 0, 0, false)

        assertTrue(!readiness.nearReady)
        assertTrue(!readiness.primaryReady)
        assertEquals(1f, readiness.guaranteedMinimumLiveScaleRatio, 0f)
    }

    @Test
    fun minimumRatioOneProducesNoDynamicZoomOutPlan() {
        val plan = HistoryZoomOutCoveragePolicy.buildDynamicPlan(2f, 2f, bounds, bounds, ::bucketScale)

        assertTrue(plan.levels.isEmpty())
        assertEquals(null, plan.minimumOverview)
    }

    @Test
    fun ratioPoint282BuildsLevelsThroughExactMinimum() {
        val plan = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = 9.052759f,
            minimumReachableViewportScale = 2.5522873f,
            viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f),
            documentBounds = bounds,
            bucketScale = ::bucketScale,
        )

        assertEquals(2.5522873f / 9.052759f, plan.levels.last().lowerLiveScaleRatio, 0.00001f)
        assertTrue(plan.levels.all { it.sourceScaleBucket / (plan.stableViewportScale * it.upperLiveScaleRatio) >= 0.85f })
        assertEquals(plan.minimumLiveScaleRatio, plan.minimumOverview!!.minimumLiveScaleRatio, 0f)
    }

    @Test
    fun allProgressiveLevelsAreContinuousWithoutGeometryGap() {
        val viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f)
        val plan = HistoryZoomOutCoveragePolicy.buildDynamicPlan(2f, 0.56f, viewport, bounds, ::bucketScale)

        assertEquals(viewport, plan.levels.first().innerDocumentRect)
        plan.levels.zipWithNext().forEach { (first, second) ->
            assertEquals(first.lowerLiveScaleRatio, second.upperLiveScaleRatio, 0f)
            assertEquals(first.outerDocumentRect, second.innerDocumentRect)
        }
        assertTrue(contains(plan.minimumOverview!!.documentRect, clampToBounds(viewportForRatio(viewport, plan.minimumLiveScaleRatio))))
    }

    @Test
    fun minimumOverviewCoversMinimumReachableViewportEnvelope() {
        val viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f)
        val plan = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = 9.052759f,
            minimumReachableViewportScale = 2.5522873f,
            viewport = viewport,
            documentBounds = bounds,
            bucketScale = ::bucketScale,
        )

        plan.levels.forEach { level ->
            for (xRatio in listOf(0f, 0.5f, 1f)) {
                for (yRatio in listOf(0f, 0.5f, 1f)) {
                    val target = clampToBounds(
                        zoomedViewportAroundFocal(viewport, level.lowerLiveScaleRatio, xRatio, yRatio),
                    )
                    assertTrue("level=${level.levelIndex} focal=($xRatio,$yRatio)", contains(level.outerDocumentRect, target))
                }
            }
        }
        val overview = plan.minimumOverview!!
        assertTrue(overview.sourceScaleBucket / (plan.stableViewportScale * overview.minimumLiveScaleRatio) >= 0.85f)
    }

    @Test
    fun duplicateDynamicBucketsAreCollapsedAndLevelCountIsBounded() {
        val collapsed = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = 2f,
            minimumReachableViewportScale = 1f,
            viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f),
            documentBounds = bounds,
            bucketScale = { kotlin.math.ceil(it) },
        )
        val capped = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = 1f,
            minimumReachableViewportScale = 0.000001f,
            viewport = HistoryPrefetchRect(300f, 300f, 700f, 700f),
            documentBounds = bounds,
            bucketScale = ::bucketScale,
        )

        assertEquals(1, collapsed.levels.size)
        assertEquals(0.5f, collapsed.levels.single().lowerLiveScaleRatio, 0f)
        assertTrue(capped.levels.size <= 16)
        assertEquals(0.000001f, capped.levels.last().lowerLiveScaleRatio, 0f)
    }

    @Test
    fun invalidDynamicMinimumScaleFallsBackToNoZoomOutPlan() {
        val plan = HistoryZoomOutCoveragePolicy.buildDynamicPlan(
            stableViewportScale = 2f,
            minimumReachableViewportScale = Float.NaN,
            viewport = bounds,
            documentBounds = bounds,
            bucketScale = ::bucketScale,
        )

        assertTrue(plan.levels.isEmpty())
        assertEquals(null, plan.minimumOverview)
    }

    private fun plan(viewport: HistoryPrefetchRect) =
        HistoryZoomOutCoveragePolicy.buildPlan(2f, viewport, bounds, ::bucketScale)

    private fun List<HistoryZoomOutCoverageBandPlan>.near() =
        first { it.band == HistoryZoomOutCoverageBand.Near }

    private fun List<HistoryZoomOutCoverageBandPlan>.primary() =
        first { it.band == HistoryZoomOutCoverageBand.Primary }

    private fun viewportForRatio(viewport: HistoryPrefetchRect, ratio: Float): HistoryPrefetchRect {
        val width = viewport.width / ratio
        val height = viewport.height / ratio
        return HistoryPrefetchRect(
            viewport.centerX - width / 2f,
            viewport.centerY - height / 2f,
            viewport.centerX + width / 2f,
            viewport.centerY + height / 2f,
        )
    }

    private fun zoomedViewportAroundFocal(
        original: HistoryPrefetchRect,
        scaleRatio: Float,
        focalXRatio: Float,
        focalYRatio: Float,
    ): HistoryPrefetchRect {
        val focalX = original.left + original.width * focalXRatio
        val focalY = original.top + original.height * focalYRatio
        val width = original.width / scaleRatio
        val height = original.height / scaleRatio
        return HistoryPrefetchRect(
            focalX - (focalX - original.left) / scaleRatio,
            focalY - (focalY - original.top) / scaleRatio,
            focalX + (original.right - focalX) / scaleRatio,
            focalY + (original.bottom - focalY) / scaleRatio,
        ).let { target ->
            // Keep the helper's dimensions explicit for the focal-point test.
            if (target.width == 0f || target.height == 0f) {
                HistoryPrefetchRect(focalX - width / 2f, focalY - height / 2f, focalX + width / 2f, focalY + height / 2f)
            } else {
                target
            }
        }
    }

    private fun contains(outer: HistoryPrefetchRect, inner: HistoryPrefetchRect): Boolean =
        outer.left <= inner.left + 0.001f &&
            outer.top <= inner.top + 0.001f &&
            outer.right >= inner.right - 0.001f &&
            outer.bottom >= inner.bottom - 0.001f

    private fun clampToBounds(rect: HistoryPrefetchRect): HistoryPrefetchRect = HistoryPrefetchRect(
        rect.left.coerceIn(bounds.left, bounds.right),
        rect.top.coerceIn(bounds.top, bounds.bottom),
        rect.right.coerceIn(bounds.left, bounds.right),
        rect.bottom.coerceIn(bounds.top, bounds.bottom),
    )

    private fun bucketScale(scale: Float): Float = ceil(scale / 0.125f) * 0.125f
}
