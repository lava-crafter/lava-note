// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import android.graphics.RectF
import com.lavacrafter.notes.canvas.scene.CanvasSceneLayerKind
import com.lavacrafter.notes.canvas.scene.CanvasSceneSnapshot
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.ink.image.ImageDemand
import com.lavacrafter.notes.ink.image.ImageRasterBucketPolicy
import com.lavacrafter.notes.ink.image.ImageRasterKey
import com.lavacrafter.notes.ink.image.ImageRasterPriority
import com.lavacrafter.notes.ink.image.ImageRasterRequest
import com.lavacrafter.notes.ink.image.ImageSourceKey
import com.lavacrafter.notes.toRectF
import kotlin.math.hypot

/**
 * Converts the shared scene and viewport-motion snapshot into bounded whole-image raster demand.
 * It only plans work; decode, cache, and queue ownership remain in the image coordinator.
 */
internal class ImageRenderPlanner(
    private val cacheBudgetBytes: Long = Long.MAX_VALUE,
    private val speculativeWorkAllowed: () -> Boolean = { true },
) {
    init {
        require(cacheBudgetBytes > 0L) { "Image cache budget must be positive" }
    }

    /** Canonical buckets keep live zoom demand stable between physical quality boundaries. */
    fun plan(context: CanvasRenderContext): ImageDemand? {
        if (!context.renderingActive) return null
        val viewport = context.motion.currentViewportRect ?: return ImageDemand.empty(context.planEpoch)
        val targetScale = when (context.motion.state) {
            CanvasViewportMotionState.Settled -> context.motion.stableScale
            else -> context.motion.liveScale
        }
        val visibleSourceCount = sourceKeysInRegion(context.sceneSnapshot, viewport).size.coerceAtLeast(1)
        // A demand must be able to keep every visible source resident at once. Giving every image
        // the full cache budget can otherwise make the coordinator decode and evict forever.
        val perVisibleSourceBudget = (cacheBudgetBytes / visibleSourceCount).coerceAtLeast(1L)
        val requests = LinkedHashMap<ImageRasterKey, ImageRasterRequest>()
        addRegionRequests(
            context.sceneSnapshot,
            viewport,
            targetScale,
            ImageRasterPriority.VISIBLE,
            requests,
            perVisibleSourceBudget,
        )

        if (!speculativeWorkAllowed()) return ImageDemand(context.planEpoch, requests.values.toList())

        when (context.motion.state) {
            CanvasViewportMotionState.RealtimeInk,
            CanvasViewportMotionState.ZoomUnsettled,
            -> Unit
            CanvasViewportMotionState.FarOrFastMove -> {
                val forward = forwardRegion(viewport, context.motion)
                if (forward != null) {
                    addRegionRequests(
                        context.sceneSnapshot,
                        forward,
                        targetScale,
                        ImageRasterPriority.NEARBY_PREFETCH,
                        requests,
                        perVisibleSourceBudget,
                    )
                    addRegionRequests(
                        context.sceneSnapshot,
                        backwardGuardRegion(viewport, context.motion),
                        targetScale,
                        ImageRasterPriority.NEARBY_PREFETCH,
                        requests,
                        perVisibleSourceBudget,
                    )
                } else {
                    addRegionRequests(
                        context.sceneSnapshot,
                        symmetricNearbyRegion(viewport),
                        targetScale,
                        ImageRasterPriority.NEARBY_PREFETCH,
                        requests,
                        perVisibleSourceBudget,
                    )
                }
            }

            CanvasViewportMotionState.Settled,
            CanvasViewportMotionState.SmallMove,
            CanvasViewportMotionState.MediumMove,
            -> addNearbyRequests(context, viewport, requests, perVisibleSourceBudget)

        }
        return ImageDemand(context.planEpoch, requests.values.toList())
    }

    private fun addNearbyRequests(
        context: CanvasRenderContext,
        viewport: RectF,
        requests: LinkedHashMap<ImageRasterKey, ImageRasterRequest>,
        perRasterBudgetBytes: Long,
    ) {
        val forward = forwardRegion(viewport, context.motion)
        if (forward == null) {
            addRegionRequests(
                context.sceneSnapshot,
                symmetricNearbyRegion(viewport),
                context.motion.stableScale,
                ImageRasterPriority.NEARBY_PREFETCH,
                requests,
                perRasterBudgetBytes,
            )
            return
        }
        addRegionRequests(
            context.sceneSnapshot,
            forward,
            context.motion.stableScale,
            ImageRasterPriority.NEARBY_PREFETCH,
            requests,
            perRasterBudgetBytes,
        )
        addRegionRequests(
            context.sceneSnapshot,
            backwardGuardRegion(viewport, context.motion),
            context.motion.stableScale,
            ImageRasterPriority.NEARBY_PREFETCH,
            requests,
            perRasterBudgetBytes,
        )
    }

    private fun addRegionRequests(
        scene: CanvasSceneSnapshot,
        region: RectF,
        stableScale: Float,
        priority: ImageRasterPriority,
        requests: LinkedHashMap<ImageRasterKey, ImageRasterRequest>,
        rasterBudgetBytes: Long,
    ) {
        scene.layers.asSequence()
            .filter { it.kind == CanvasSceneLayerKind.Image }
            .forEach { layer ->
                val image = layer.sourceIndex?.let(scene.imageObjects::getOrNull) ?: return@forEach
                val pageSpec = scene.pageLayout?.pageSpec(image.pageIndex)
                val pageTop = pageSpec?.topPx ?: 0f
                val pageLeft = pageSpec?.let { scene.pageLayout.pageLeft(it) } ?: 0f
                val bounds = imageObjectSelectionBounds(image, scene.pageLayout)?.toRectF()
                    ?: image.documentBounds(pageTop, pageLeft)
                if (!RectF.intersects(bounds, region)) return@forEach

                val sourceKey = ImageSourceKey.of(scene.noteId, image.sourcePath)
                val bucket = ImageRasterBucketPolicy.bucketFor(
                    documentWidth = image.fullSourceWidth,
                    documentHeight = image.fullSourceHeight,
                    stableRenderScale = stableScale,
                    cacheBudgetBytes = rasterBudgetBytes,
                )
                val key = ImageRasterKey(sourceKey, bucket)
                val request = ImageRasterRequest(
                    key = key,
                    sourcePath = image.sourcePath,
                    noteId = scene.noteId,
                    fileStore = scene.noteContentFileStore,
                    consumerImageIds = setOf(image.id.toString()),
                    priority = priority,
                )
                val existing = requests[key]
                requests[key] = if (existing == null) {
                    request
                } else {
                    existing.copy(
                        consumerImageIds = existing.consumerImageIds + request.consumerImageIds,
                        priority = minPriority(existing.priority, request.priority),
                    )
                }
            }
    }

    private fun forwardRegion(viewport: RectF, motion: CanvasViewportMotionSnapshot): RectF? {
        val magnitude = hypot(motion.documentVelocityX.toDouble(), motion.documentVelocityY.toDouble())
        if (magnitude < MIN_DIRECTIONAL_VELOCITY) return null
        return RectF(viewport).apply {
            offset(
                (motion.documentVelocityX / magnitude * width()).toFloat(),
                (motion.documentVelocityY / magnitude * height()).toFloat(),
            )
        }
    }

    private fun backwardGuardRegion(viewport: RectF, motion: CanvasViewportMotionSnapshot): RectF {
        val magnitude = hypot(motion.documentVelocityX.toDouble(), motion.documentVelocityY.toDouble())
        return RectF(viewport).apply {
            offset(
                (-motion.documentVelocityX / magnitude * width() * BACKWARD_GUARD_FRACTION).toFloat(),
                (-motion.documentVelocityY / magnitude * height() * BACKWARD_GUARD_FRACTION).toFloat(),
            )
        }
    }

    private fun symmetricNearbyRegion(viewport: RectF): RectF = RectF(viewport).apply {
        inset(-width() * SYMMETRIC_NEARBY_FRACTION, -height() * SYMMETRIC_NEARBY_FRACTION)
    }

    private fun sourceKeysInRegion(scene: CanvasSceneSnapshot, region: RectF): Set<ImageSourceKey> =
        scene.layers.asSequence()
            .filter { it.kind == CanvasSceneLayerKind.Image }
            .mapNotNull { layer -> layer.sourceIndex?.let(scene.imageObjects::getOrNull) }
            .filter { image ->
                val pageSpec = scene.pageLayout?.pageSpec(image.pageIndex)
                val pageTop = pageSpec?.topPx ?: 0f
                val pageLeft = pageSpec?.let { scene.pageLayout.pageLeft(it) } ?: 0f
                val bounds = imageObjectSelectionBounds(image, scene.pageLayout)?.toRectF()
                    ?: image.documentBounds(pageTop, pageLeft)
                RectF.intersects(bounds, region)
            }
            .map { image -> ImageSourceKey.of(scene.noteId, image.sourcePath) }
            .toSet()

    private fun minPriority(left: ImageRasterPriority, right: ImageRasterPriority): ImageRasterPriority =
        if (left.order <= right.order) left else right

    private companion object {
        const val MIN_DIRECTIONAL_VELOCITY = 0.001
        const val BACKWARD_GUARD_FRACTION = 0.25f
        const val SYMMETRIC_NEARBY_FRACTION = 0.5f
    }
}
