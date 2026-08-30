package com.lavacrafter.notes.canvas.render

import com.lavacrafter.notes.ink.image.ImageDemand
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator

/** Thin bridge between common render events and the image-specific demand scheduler. */
internal class ImageRenderParticipant(
    private val planner: ImageRenderPlanner,
    private val publishDemand: (ImageDemand) -> Unit,
    private val onTrimMemory: (Int) -> Unit = {},
    private val onDetachedCallback: () -> Unit = {},
) : CanvasRenderParticipant {
    constructor(
        planner: ImageRenderPlanner,
        coordinator: ImageRenderCoordinator,
    ) : this(
        planner = planner,
        publishDemand = coordinator::publishDemand,
        onTrimMemory = coordinator::trimMemory,
        onDetachedCallback = coordinator::clearDemand,
    )

    override val resourceKind = CanvasRenderResourceKind.Image

    override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
        val events = (event as? CanvasRenderEvent.Batch)?.events ?: listOf(event)
        if (events.any { it.requestsImagePlan() }) {
            planner.plan(context)?.let(publishDemand)
        }
        return if (events.any { it is CanvasRenderEvent.ResourceReady }) {
            CanvasRenderUiUpdate(invalidateResources = setOf(CanvasRenderResourceKind.Image))
        } else {
            CanvasRenderUiUpdate()
        }
    }

    override fun onDetached() = onDetachedCallback()

    override fun trimMemory(level: Int) = onTrimMemory(level)

    private fun CanvasRenderEvent.requestsImagePlan(): Boolean =
        this is CanvasRenderEvent.ScenePublished ||
            this is CanvasRenderEvent.ViewportChanged ||
            this is CanvasRenderEvent.InteractionEnded
}
