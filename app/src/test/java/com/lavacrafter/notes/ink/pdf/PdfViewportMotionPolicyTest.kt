package com.lavacrafter.notes.ink.pdf

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewportMotionPolicyTest {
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
}
