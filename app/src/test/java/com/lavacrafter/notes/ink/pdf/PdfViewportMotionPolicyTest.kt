package com.lavacrafter.notes.ink.pdf

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewportMotionPolicyTest {
    @Test
    fun nearHighAndHighUseHighQualityRasterSettings() {
        assertFalse(PdfRenderQuality.LOW.usesHighQualityRaster)
        assertFalse(PdfRenderQuality.MEDIUM.usesHighQualityRaster)
        assertTrue(PdfRenderQuality.NEAR_HIGH.usesHighQualityRaster)
        assertTrue(PdfRenderQuality.HIGH.usesHighQualityRaster)
    }

    private val layout = PageLayout(
        pageSpecs = (0..5).map { index ->
            PageSpec(
                index = index,
                topPx = index * 1_000f,
                bottomPx = index * 1_000f + 900f,
                widthPx = 700f,
                heightPx = 900f,
                content = PageContentData(pageIndex = index),
            )
        },
        pageGapPx = 100f,
    )

    @Test
    fun movementIsClassifiedRelativeToLastSettledPage() {
        val tracker = PdfViewportMotionTracker()
        tracker.resolve(RectF(0f, 0f, 700f, 800f), layout, false, false, false, false, 0f)

        val small = tracker.resolve(RectF(0f, 120f, 700f, 920f), layout, true, false, false, false, 300f)
        val medium = tracker.resolve(RectF(0f, 2_050f, 700f, 2_850f), layout, true, false, false, false, 1_000f)
        val far = tracker.resolve(RectF(0f, 4_050f, 700f, 4_850f), layout, true, false, false, false, 1_000f)

        assertEquals(PdfViewportMotionState.SMALL_MOVE, small.state)
        assertEquals(PdfViewportMotionState.MEDIUM_MOVE, medium.state)
        assertEquals(PdfViewportMotionState.FAR_OR_FAST_MOVE, far.state)
    }

    @Test
    fun fastNormalizedVelocityForcesOverviewMode() {
        val tracker = PdfViewportMotionTracker()
        tracker.resolve(RectF(0f, 0f, 700f, 800f), layout, false, false, false, false, 0f)
        val result = tracker.resolve(RectF(0f, 100f, 700f, 900f), layout, true, false, false, false, 3_000f)

        assertEquals(PdfViewportMotionState.FAR_OR_FAST_MOVE, result.state)
        assertTrue(result.pagesPerSecond >= 3f)
    }

    @Test
    fun qualityScalesAreOrderedAndHighMeetsDisplayScale() {
        val display = 3f
        val low = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, display)
        val medium = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.MEDIUM, display)
        val near = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.NEAR_HIGH, display)
        val high = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.HIGH, display)

        assertTrue(low < medium)
        assertTrue(medium < near)
        assertTrue(near < high)
        assertTrue(high >= display)
    }

    @Test
    fun lowQualityScaleUsesHalfMinimumAndPointSixMaximum() {
        assertEquals(0.5f, PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, 0.1f), 0f)
        assertEquals(0.6f, PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, 4.9f), 0f)
    }

    @Test
    fun motionQualityPlansUseDistinctMovingRefinementLimitsAndNeverHigh() {
        val settled = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.SETTLED)
        val small = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.SMALL_MOVE)
        val medium = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.MEDIUM_MOVE)
        val far = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE)
        val zoom = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.ZOOM_UNSETTLED)
        val realtime = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.REALTIME_INK)

        assertEquals(PdfRenderQuality.HIGH, settled.refinementQuality)
        assertTrue(settled.visibleRefinementLimit >= 4)
        assertEquals(PdfRenderQuality.NEAR_HIGH, small.refinementQuality)
        assertEquals(2, small.visibleRefinementLimit)
        assertEquals(PdfRenderQuality.NEAR_HIGH, medium.refinementQuality)
        assertEquals(1, medium.visibleRefinementLimit)
        assertNull(far.refinementQuality)
        assertNull(zoom.refinementQuality)
        assertNull(realtime.refinementQuality)
        listOf(small, medium, far, zoom, realtime).forEach {
            assertTrue(it.refinementQuality != PdfRenderQuality.HIGH)
        }
    }

    @Test
    fun farPlanAllowsMediumAdmissionToFallBackToLow() {
        val admitted = PdfViewportMotionQualityPolicy.planFor(
            PdfViewportMotionState.FAR_OR_FAST_MOVE,
            mediumMotionFallbackAdmitted = true,
        )
        val overloaded = PdfViewportMotionQualityPolicy.planFor(
            PdfViewportMotionState.FAR_OR_FAST_MOVE,
            mediumMotionFallbackAdmitted = false,
        )

        assertEquals(PdfRenderQuality.MEDIUM, admitted.preferredVisibleFallback)
        assertEquals(PdfRenderQuality.LOW, overloaded.preferredVisibleFallback)
        assertEquals(0, admitted.mediumNearbyRadius)
        assertTrue(admitted.lowNearbyRadius > 0)
    }

    @Test
    fun visibleFallbackAlwaysBuildsLowSafetyNetBeforeMediumUpgrade() {
        assertEquals(
            listOf(PdfRenderQuality.LOW),
            PdfVisibleFallbackPlanPolicy.qualitiesFor(PdfRenderQuality.LOW),
        )
        assertEquals(
            listOf(PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM),
            PdfVisibleFallbackPlanPolicy.qualitiesFor(PdfRenderQuality.MEDIUM),
        )
    }

    @Test
    fun motionPlansUseBoundedNearbyRadii() {
        val settled = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.SETTLED)
        val small = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.SMALL_MOVE)
        val medium = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.MEDIUM_MOVE)
        val far = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE)

        assertEquals(3, settled.mediumNearbyRadius)
        assertEquals(4, settled.lowNearbyRadius)
        assertEquals(2, small.mediumNearbyRadius)
        assertEquals(3, small.lowNearbyRadius)
        assertEquals(1, medium.mediumNearbyRadius)
        assertEquals(3, medium.lowNearbyRadius)
        assertEquals(0, far.mediumNearbyRadius)
        assertEquals(4, far.lowNearbyRadius)
    }

    @Test
    fun nearbyPlanAlwaysIncludesLowAndAddsMediumForCloserPages() {
        val plan = PdfNearbyWholePagePlanPolicy.plan(
            pageCount = 10,
            centerPageIndex = 5,
            scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.Down,
            mediumRadius = 2,
            lowRadius = 3,
        )
        val qualitiesByPage = plan.groupBy({ it.canvasPageIndex }, { it.quality })

        assertEquals(setOf(6, 4, 7, 3, 8, 2), qualitiesByPage.keys)
        assertTrue(qualitiesByPage.values.all { PdfRenderQuality.LOW in it })
        assertEquals(setOf(PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM), qualitiesByPage[6]?.toSet())
        assertEquals(setOf(PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM), qualitiesByPage[3]?.toSet())
        assertEquals(setOf(PdfRenderQuality.LOW), qualitiesByPage[8]?.toSet())
        assertEquals(setOf(PdfRenderQuality.LOW), qualitiesByPage[2]?.toSet())
    }

    @Test
    fun nearbyPlanIsDirectionFirstBoundedAndKeepsLowBeforeMedium() {
        val plan = PdfNearbyWholePagePlanPolicy.plan(
            pageCount = 10,
            centerPageIndex = 5,
            scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.Down,
            mediumRadius = 1,
            lowRadius = 3,
        )

        assertEquals(
            listOf(
                PdfNearbyWholePageRequest(6, PdfRenderQuality.LOW),
                PdfNearbyWholePageRequest(6, PdfRenderQuality.MEDIUM),
                PdfNearbyWholePageRequest(4, PdfRenderQuality.LOW),
                PdfNearbyWholePageRequest(4, PdfRenderQuality.MEDIUM),
                PdfNearbyWholePageRequest(7, PdfRenderQuality.LOW),
                PdfNearbyWholePageRequest(3, PdfRenderQuality.LOW),
                PdfNearbyWholePageRequest(8, PdfRenderQuality.LOW),
                PdfNearbyWholePageRequest(2, PdfRenderQuality.LOW),
            ),
            plan,
        )
        assertEquals(plan.size, plan.toSet().size)
    }

    @Test
    fun fastMotionPlanProducesOnlyBoundedLowSafetyNetAtDocumentBoundary() {
        val fast = PdfViewportMotionQualityPolicy.planFor(PdfViewportMotionState.FAR_OR_FAST_MOVE)
        val plan = PdfNearbyWholePagePlanPolicy.plan(
            pageCount = 3,
            centerPageIndex = 0,
            scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.Up,
            mediumRadius = fast.mediumNearbyRadius,
            lowRadius = fast.lowNearbyRadius,
        )

        assertTrue(plan.isNotEmpty())
        assertTrue(plan.all { it.quality == PdfRenderQuality.LOW })
        assertEquals(listOf(1, 2), plan.map { it.canvasPageIndex })
        assertEquals(plan.size, plan.map { it.canvasPageIndex }.distinct().size)
    }

    @Test
    fun idleGuardBandUsesNearHighAtHighZoomAndBoundsBothPlans() {
        val normal = PdfIdleGuardBandPolicy.resolve(3.9f)
        val highZoom = PdfIdleGuardBandPolicy.resolve(4f)

        assertEquals(PdfRenderQuality.HIGH, normal.quality)
        assertEquals(8, normal.tileLimit)
        assertEquals(PdfRenderQuality.NEAR_HIGH, highZoom.quality)
        assertEquals(4, highZoom.tileLimit)
    }
}
