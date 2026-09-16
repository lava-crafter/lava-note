package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.image.ImageRasterPriority
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageRenderPlannerTest {

    @Test
    fun visibleImageCreatesVisibleDemand() {
        val demand = plan(images = listOf(image(1L, 20f)), state = CanvasViewportMotionState.Settled)

        assertEquals(1, demand.requiredRequests.size)
        assertEquals(ImageRasterPriority.VISIBLE, demand.requiredRequests.single().priority)
        assertEquals(setOf("1"), demand.requiredRequests.single().consumerImageIds)
    }

    @Test
    fun imageBeyondNearbyRegionHasNoDemand() {
        val demand = plan(images = listOf(image(1L, 300f)), state = CanvasViewportMotionState.Settled)

        assertTrue(demand.requiredRequests.isEmpty())
    }

    @Test
    fun forwardImageIsPrefetchedBeforeBackwardGuard() {
        val demand = plan(
            images = listOf(image(1L, 150f), image(2L, -20f)),
            state = CanvasViewportMotionState.SmallMove,
            velocityX = 100f,
        )

        assertEquals(listOf("1", "2"), demand.requiredRequests.map { it.consumerImageIds.single() })
        assertTrue(demand.requiredRequests.all { it.priority == ImageRasterPriority.NEARBY_PREFETCH })
    }

    @Test
    fun reversingVelocityReversesPrefetchRegion() {
        val demand = plan(
            images = listOf(image(1L, -80f), image(2L, 150f)),
            state = CanvasViewportMotionState.SmallMove,
            velocityX = -100f,
        )

        assertEquals(listOf("1"), demand.requiredRequests.map { it.consumerImageIds.single() })
    }

    @Test
    fun visiblePrefetchConsumerIsPromotedToVisible() {
        val demand = plan(
            images = listOf(image(1L, 20f), image(2L, 150f, sourcePath = "shared.png")),
            state = CanvasViewportMotionState.SmallMove,
            velocityX = 100f,
        )
        val visibleAndPrefetchedSource = demand.requiredRequests.first { it.key.sourceKey.normalizedSourcePath == "shared.png" }

        assertEquals(ImageRasterPriority.NEARBY_PREFETCH, visibleAndPrefetchedSource.priority)

        val promoted = plan(
            images = listOf(image(1L, 20f, sourcePath = "shared.png"), image(2L, 150f, sourcePath = "shared.png")),
            state = CanvasViewportMotionState.SmallMove,
            velocityX = 100f,
        ).requiredRequests.single()
        assertEquals(ImageRasterPriority.VISIBLE, promoted.priority)
        assertEquals(setOf("1", "2"), promoted.consumerImageIds)
    }

    @Test
    fun physicalRequirementChangesOnlyAtBucketBoundary() {
        val first = plan(images = listOf(image(1L, 100f, width = 100f)), state = CanvasViewportMotionState.Settled, stableScale = 1f)
        val withinBucket = plan(images = listOf(image(1L, 100f, width = 100f)), state = CanvasViewportMotionState.Settled, stableScale = 1.1f)
        val larger = plan(images = listOf(image(1L, 100f, width = 100f)), state = CanvasViewportMotionState.Settled, stableScale = 1.3f)

        assertEquals(first.requiredRequests.single().key.bucket, withinBucket.requiredRequests.single().key.bucket)
        assertTrue(larger.requiredRequests.single().key.bucket.maxDimensionPx > first.requiredRequests.single().key.bucket.maxDimensionPx)
    }

    @Test
    fun zoomUnsettledPlansVisibleImageAtLiveScaleOnly() {
        val demand = plan(
            images = listOf(image(1L, 20f, width = 100f), image(2L, 150f, width = 100f)),
            state = CanvasViewportMotionState.ZoomUnsettled,
            stableScale = 1f,
            liveScale = 3f,
        )

        assertEquals(listOf("1"), demand.requiredRequests.map { it.consumerImageIds.single() })
        assertTrue(demand.requiredRequests.single().key.bucket.maxDimensionPx >= 300)
    }

    @Test
    fun liveZoomChangesDemandOnlyAtCanonicalBucketBoundary() {
        val first = plan(images = listOf(image(1L, 20f, width = 100f)), state = CanvasViewportMotionState.ZoomUnsettled, liveScale = 1f)
        val within = plan(images = listOf(image(1L, 20f, width = 100f)), state = CanvasViewportMotionState.ZoomUnsettled, liveScale = 1.1f)
        val promoted = plan(images = listOf(image(1L, 20f, width = 100f)), state = CanvasViewportMotionState.ZoomUnsettled, liveScale = 1.3f)

        assertEquals(first.requiredRequests.single().key.bucket, within.requiredRequests.single().key.bucket)
        assertTrue(promoted.requiredRequests.single().key.bucket.maxDimensionPx > first.requiredRequests.single().key.bucket.maxDimensionPx)
    }

    @Test
    fun realtimeInkPlansVisibleOnly() {
        val demand = plan(
            images = listOf(image(1L, 20f), image(2L, 150f)),
            state = CanvasViewportMotionState.RealtimeInk,
            velocityX = 100f,
        )

        assertEquals(listOf("1"), demand.requiredRequests.map { it.consumerImageIds.single() })
        assertEquals(ImageRasterPriority.VISIBLE, demand.requiredRequests.single().priority)
    }

    @Test
    fun powerConstrainedPlanKeepsVisibleDemandButDropsPrefetch() {
        val scene = scene(listOf(image(1L, 20f), image(2L, 150f)))
        val context = CanvasRenderContext(
            sceneSnapshot = scene,
            motion = CanvasViewportMotionSnapshot(
                state = CanvasViewportMotionState.Settled,
                stableViewportRect = RectF(0f, 0f, 100f, 100f),
                currentViewportRect = RectF(0f, 0f, 100f, 100f),
                stableScale = 1f,
                liveScale = 1f,
                screenfulDistance = 0f,
                documentVelocityX = 0f,
                documentVelocityY = 0f,
                anchorGeneration = 1L,
            ),
            stableAnchorGeneration = 1L,
            renderingActive = true,
            planEpoch = 1L,
        )

        val demand = requireNotNull(ImageRenderPlanner(speculativeWorkAllowed = { false }).plan(context))

        assertEquals(listOf("1"), demand.requiredRequests.map { it.consumerImageIds.single() })
        assertEquals(ImageRasterPriority.VISIBLE, demand.requiredRequests.single().priority)
    }

    @Test
    fun farOrFastMoveIncludesForwardScreenAndBackwardQuarterScreen() {
        val demand = plan(
            images = listOf(image(1L, 150f), image(2L, -20f)),
            state = CanvasViewportMotionState.FarOrFastMove,
            velocityX = 100f,
        )

        assertEquals(listOf("1", "2"), demand.requiredRequests.map { it.consumerImageIds.single() })
        assertTrue(demand.requiredRequests.all { it.priority == ImageRasterPriority.NEARBY_PREFETCH })
    }

    @Test
    fun farOrFastMoveWithoutReliableVelocityUsesSymmetricNearbyRegion() {
        val demand = plan(
            images = listOf(image(1L, -20f), image(2L, 110f)),
            state = CanvasViewportMotionState.FarOrFastMove,
            velocityX = 0f,
        )

        assertEquals(setOf("1", "2"), demand.requiredRequests.map { it.consumerImageIds.single() }.toSet())
    }

    @Test
    fun visibleRasterBudgetsFitAllUniqueVisibleSourcesAtOnce() {
        val cacheBudget = 32L * 1024L * 1024L
        val demand = plan(
            images = listOf(
                image(1L, 0f, width = 100f, sourcePath = "first.png"),
                image(2L, 0f, width = 100f, sourcePath = "second.png"),
            ),
            state = CanvasViewportMotionState.Settled,
            stableScale = 20f,
            cacheBudgetBytes = cacheBudget,
        )

        assertEquals(2, demand.requiredRequests.size)
        assertTrue(demand.requiredRequests.sumOf { it.estimatedMaximumBytes } <= cacheBudget)
    }

    private fun plan(
        images: List<ImageObjectData>,
        state: CanvasViewportMotionState,
        velocityX: Float = 0f,
        stableScale: Float = 1f,
        liveScale: Float = stableScale,
        cacheBudgetBytes: Long = Long.MAX_VALUE,
    ) = requireNotNull(planOrNull(images, state, velocityX, stableScale, liveScale, cacheBudgetBytes))

    private fun planOrNull(
        images: List<ImageObjectData>,
        state: CanvasViewportMotionState,
        velocityX: Float = 0f,
        stableScale: Float = 1f,
        liveScale: Float = stableScale,
        cacheBudgetBytes: Long = Long.MAX_VALUE,
    ) = ImageRenderPlanner(cacheBudgetBytes).plan(
        CanvasRenderContext(
            sceneSnapshot = scene(images),
            motion = CanvasViewportMotionSnapshot(
                state = state,
                stableViewportRect = RectF(0f, 0f, 100f, 100f),
                currentViewportRect = RectF(0f, 0f, 100f, 100f),
                stableScale = stableScale,
                liveScale = liveScale,
                screenfulDistance = 0f,
                documentVelocityX = velocityX,
                documentVelocityY = 0f,
                anchorGeneration = 1L,
            ),
            stableAnchorGeneration = 1L,
            renderingActive = true,
            planEpoch = 1L,
        ),
    )

    private fun scene(images: List<ImageObjectData>) = CanvasSceneCoordinator().snapshot(
        CanvasSceneInput(
            noteId = 1L, branchId = "main", drawingData = DrawingData(), layoutRevision = 0L,
            canvasConfig = CanvasConfig(), canvasDimensions = null, pageLayout = null, pageGapPx = 0f,
            pageContents = emptyList(), imageObjects = images, mathWidgets = emptyList(), noteContentFileStore = null,
            viewportTransform = CanvasViewportTransform(1f, 0f, 0f), viewportRect = RectF(0f, 0f, 100f, 100f), isInteracting = false,
        ),
    )

    private fun image(id: Long, x: Float, width: Float = 20f, sourcePath: String = "$id.png") = ImageObjectData(
        id = id, pageIndex = 0, sourcePath = sourcePath, xOnPage = x, yOnPage = 20f, width = width, height = 20f,
    )
}
