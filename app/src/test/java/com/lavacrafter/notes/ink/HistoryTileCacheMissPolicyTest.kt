package com.lavacrafter.notes.ink

import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTileCacheMissPolicyTest {
    @Test
    fun cacheOnlyPolicyMatchesInteractiveAndDeferredStates() {
        assertTrue(renderState(isInteracting = true).shouldUseCachedHistoryTilesOnly())
        assertTrue(renderState(isInteracting = true).maySkipCacheMissHistoryTiles())
        assertFalse(renderState(isInteracting = true, viewportRect = null).maySkipCacheMissHistoryTiles())
        assertFalse(
            renderState(
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
            ).shouldUseCachedHistoryTilesOnly()
        )
        assertTrue(
            renderState(
                isInteracting = true,
                allowInteractiveTileMissRenders = true,
                deferCacheMisses = true,
            ).shouldUseCachedHistoryTilesOnly()
        )
        assertTrue(renderState(viewportScaleUnsettled = true).shouldUseCachedHistoryTilesOnly())
        assertTrue(renderState(pdfZoomingOutActive = true).shouldUseCachedHistoryTilesOnly())
        assertTrue(renderState(cacheOnlyComposition = true).shouldUseCachedHistoryTilesOnly())
    }

    @Test
    fun zoomSuppressionOverridesInteractiveMissRenderPermission() {
        val scaleUnsettledState = renderState(
            isInteracting = true,
            allowInteractiveTileMissRenders = true,
            viewportScaleUnsettled = true,
        )
        val zoomOutState = renderState(
            isInteracting = true,
            allowInteractiveTileMissRenders = true,
            pdfZoomingOutActive = true,
        )

        assertTrue(scaleUnsettledState.shouldSuppressNewHistoryTileRenders())
        assertTrue(scaleUnsettledState.shouldUseCachedHistoryTilesOnly())
        assertTrue(zoomOutState.shouldSuppressNewHistoryTileRenders())
        assertTrue(zoomOutState.shouldUseCachedHistoryTilesOnly())
    }

    @Test
    fun liveViewportCacheCompositionKeepsCachedFirstPresentationButAllowsPanRasterization() {
        val state = renderState(
            isInteracting = true,
            allowInteractiveTileMissRenders = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Pan,
        )

        assertTrue(state.shouldUseCachedHistoryTilesOnly())
        assertFalse(state.shouldSuppressNewHistoryTileRenders())
        val budget = HistoryTileRasterPolicy.resolve(state)
        assertEquals(2, budget.maxTiles)
        assertEquals(2_500_000L, budget.timeBudgetNanos)
    }

    @Test
    fun zoomInteractionSuppressesRasterizationEvenForSmallScaleDeltas() {
        val state = renderState(
            isInteracting = true,
            allowInteractiveTileMissRenders = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
        )

        assertTrue(state.shouldUseCachedHistoryTilesOnly())
        assertTrue(state.shouldSuppressNewHistoryTileRenders())
        assertFalse(HistoryTileRasterPolicy.resolve(state).allowsRasterization)
    }

    @Test
    fun zoomInIsNotClassifiedAsZoomOutGap() {
        val state = renderState(
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
        ).copy(
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
            historyCoverageAnchorScale = 1f,
        )

        assertEquals(HistoryZoomDirection.ZoomIn, HistoryZoomGapPolicy.direction(state))
        assertFalse(HistoryZoomGapPolicy.isZoomOutGap(state))
        assertFalse(HistoryTileRasterPolicy.resolveZoomGap(state).allowsRasterization)
    }

    @Test
    fun zoomGapBudgetIsIndependentOfPowerSaveMode() {
        val normal = renderState(
            isInteracting = true,
            cacheOnlyComposition = true,
            viewportInteraction = HistoryViewportInteraction.Zoom,
        ).copy(
            viewportTransform = CanvasViewportTransform(scale = 0.5f, offsetX = 0f, offsetY = 0f),
            historyCoverageAnchorScale = 1f,
            prefetchEnvironment = HistoryPrefetchEnvironment(powerSaveMode = false),
        )
        val powerSave = normal.copy(
            prefetchEnvironment = HistoryPrefetchEnvironment(powerSaveMode = true),
        )

        assertEquals(HistoryTileRasterPolicy.resolveZoomGap(normal), HistoryTileRasterPolicy.resolveZoomGap(powerSave))
        assertEquals(1, HistoryTileRasterPolicy.resolveZoomGap(normal).maxTiles)
    }

    @Test
    fun fastPanAndSettledBudgetsAreBounded() {
        val fastPan = renderState(
            isInteracting = true,
            isFastScrolling = true,
            allowInteractiveTileMissRenders = true,
            viewportInteraction = HistoryViewportInteraction.FastPanOrFling,
        )
        val settled = renderState()
        val immediate = renderState(immediateViewportCatchUp = true)

        assertEquals(1, HistoryTileRasterPolicy.resolve(fastPan).maxTiles)
        assertEquals(1_000_000L, HistoryTileRasterPolicy.resolve(fastPan).timeBudgetNanos)
        assertEquals(4, HistoryTileRasterPolicy.resolve(settled).maxTiles)
        assertEquals(4_000_000L, HistoryTileRasterPolicy.resolve(settled).timeBudgetNanos)
        assertEquals(6, HistoryTileRasterPolicy.resolve(immediate).maxTiles)
        assertEquals(5_000_000L, HistoryTileRasterPolicy.resolve(immediate).timeBudgetNanos)
    }

    @Test
    fun visibleHistoryContentRectsUseVisiblePageBoundsWhenAvailable() {
        val state = renderState(
            viewportRect = RectF(0f, 5f, 4f, 9f),
            pageLayout = PageLayout.build(
                pageContents = listOf(
                    PageContentData(
                        pageIndex = 0,
                        type = PageContentType.PDF,
                        sourcePageWidth = 4f,
                        sourcePageHeight = 4f,
                    ),
                    PageContentData(
                        pageIndex = 1,
                        type = PageContentType.PDF,
                        sourcePageWidth = 2f,
                        sourcePageHeight = 4f,
                    ),
                ),
                defaultPageWidthPx = 4f,
                defaultPageHeightPx = 4f,
                pageGapPx = 1f,
            ),
        )

        assertEquals(listOf(RectF(1f, 5f, 3f, 9f)), state.resolveVisibleHistoryContentRects())
    }

    private fun renderState(
        allowInteractiveTileMissRenders: Boolean = false,
        cacheOnlyComposition: Boolean = false,
        isInteracting: Boolean = false,
        deferCacheMisses: Boolean = false,
        pdfZoomingOutActive: Boolean = false,
        viewportScaleUnsettled: Boolean = false,
        isFastScrolling: Boolean = false,
        viewportInteraction: HistoryViewportInteraction = when {
            isFastScrolling -> HistoryViewportInteraction.FastPanOrFling
            isInteracting -> HistoryViewportInteraction.Pan
            else -> HistoryViewportInteraction.Settled
        },
        immediateViewportCatchUp: Boolean = false,
        viewportRect: RectF? = RectF(0f, 0f, 200f, 100f),
        pageLayout: PageLayout? = null,
    ): InkHistoryRenderState {
        return InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            cacheOnlyComposition = cacheOnlyComposition,
            canvasConfig = CanvasConfig(),
            canvasDimensions = Size(200, 100),
            pageLayout = pageLayout,
            pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            renderScaleBucket = 1f,
            viewportRect = viewportRect?.let(::RectF),
            isInteracting = isInteracting,
            isFastScrolling = isFastScrolling,
            viewportInteraction = viewportInteraction,
            contentRevision = 0L,
            pageBackgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication()),
            deferCacheMisses = deferCacheMisses,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            immediateViewportCatchUp = immediateViewportCatchUp,
        )
    }
}
