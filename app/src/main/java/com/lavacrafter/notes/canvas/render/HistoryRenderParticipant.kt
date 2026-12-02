// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

/**
 * History's coordinator participant. It receives the shared motion snapshot before asking the
 * history bridge to schedule coverage, so coverage creation is event-driven rather than draw-driven.
 */
internal class HistoryRenderParticipant(
    private val onEvent: (CanvasRenderContext, CanvasRenderEvent) -> CanvasRenderUiUpdate = { _, _ -> CanvasRenderUiUpdate() },
    private val onCoveragePlanRequested: (CanvasRenderContext, CanvasRenderEvent) -> CanvasRenderUiUpdate = { _, _ -> CanvasRenderUiUpdate() },
    private val onTrimMemory: (Int) -> Unit = {},
    private val onDetachedCallback: () -> Unit = {},
) : CanvasRenderParticipant {
    override val resourceKind = CanvasRenderResourceKind.InkHistory

    override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate {
        val contextUpdate = onEvent(context, event)
        if (!event.requestsHistoryCoveragePlan()) return contextUpdate
        val coverageUpdate = onCoveragePlanRequested(context, event)
        val terminalInvalidate = if (event.containsRealtimeInkEnded()) {
            setOf(CanvasRenderResourceKind.InkHistory)
        } else {
            emptySet()
        }
        return CanvasRenderUiUpdate(
            requestPlanCycle = contextUpdate.requestPlanCycle || coverageUpdate.requestPlanCycle,
            invalidateResources = contextUpdate.invalidateResources + coverageUpdate.invalidateResources + terminalInvalidate,
            afterDemandPublication = contextUpdate.afterDemandPublication + coverageUpdate.afterDemandPublication,
        )
    }

    override fun onDetached() = onDetachedCallback()

    override fun trimMemory(level: Int) = onTrimMemory(level)

    private fun CanvasRenderEvent.requestsHistoryCoveragePlan(): Boolean {
        val events = (this as? CanvasRenderEvent.Batch)?.events ?: listOf(this)
        return events.any { event ->
            // The history coordinator pumps the complete published demand after every completion.
            // ResourceReady only needs the onEvent UI update; replanning here would rebuild and
            // reprioritize the same remaining demand once per visible tile.
            event is CanvasRenderEvent.ScenePublished ||
                event is CanvasRenderEvent.ContentInvalidated ||
                event is CanvasRenderEvent.ViewportChanged ||
                event is CanvasRenderEvent.InteractionEnded ||
                event is CanvasRenderEvent.RealtimeInkStarted ||
                event is CanvasRenderEvent.RealtimeInkEnded
        }
    }

    private fun CanvasRenderEvent.containsRealtimeInkEnded(): Boolean {
        val events = (this as? CanvasRenderEvent.Batch)?.events ?: listOf(this)
        return events.any { it is CanvasRenderEvent.RealtimeInkEnded }
    }
}
