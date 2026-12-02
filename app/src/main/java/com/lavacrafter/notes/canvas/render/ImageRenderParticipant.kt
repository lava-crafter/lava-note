// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import com.lavacrafter.notes.ink.image.ImageDemand
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator

/** Thin bridge between common render events and the image-specific demand scheduler. */
internal class ImageRenderParticipant(
    private val planner: ImageRenderPlanner,
    private val publishDemand: (ImageDemand) -> Unit,
    private val onDemandPlanned: (CanvasRenderContext, ImageDemand) -> Unit = { _, _ -> },
    private val onTrimMemory: (Int) -> Unit = {},
    private val onInactiveCallback: () -> Unit = {},
    private val onDetachedCallback: () -> Unit = {},
) : CanvasRenderParticipant {
    constructor(
        planner: ImageRenderPlanner,
        coordinator: ImageRenderCoordinator,
        onDemandPlanned: (CanvasRenderContext, ImageDemand) -> Unit = { _, _ -> },
    ) : this(
        planner = planner,
        publishDemand = coordinator::publishDemand,
        onDemandPlanned = onDemandPlanned,
        onTrimMemory = coordinator::trimMemory,
        onInactiveCallback = coordinator::clearDemand,
        onDetachedCallback = coordinator::close,
    )

    override val resourceKind = CanvasRenderResourceKind.Image

    override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
        val events = (event as? CanvasRenderEvent.Batch)?.events ?: listOf(event)
        if (events.any { it.requestsImagePlan() }) {
            planner.plan(context)?.let { demand ->
                publishDemand(demand)
                onDemandPlanned(context, demand)
            }
        }
        return if (events.any {
                it is CanvasRenderEvent.ViewportChanged ||
                    it is CanvasRenderEvent.ResourceReady ||
                    it is CanvasRenderEvent.InteractionEnded
            }) {
            CanvasRenderUiUpdate(invalidateResources = setOf(CanvasRenderResourceKind.Image))
        } else {
            CanvasRenderUiUpdate()
        }
    }

    override fun onDetached() = onDetachedCallback()

    override fun onRenderingActiveChanged(active: Boolean) {
        if (!active) onInactiveCallback()
    }

    override fun trimMemory(level: Int) = onTrimMemory(level)

    private fun CanvasRenderEvent.requestsImagePlan(): Boolean =
        this is CanvasRenderEvent.ScenePublished ||
            this is CanvasRenderEvent.ViewportChanged ||
            this is CanvasRenderEvent.InteractionEnded
}
