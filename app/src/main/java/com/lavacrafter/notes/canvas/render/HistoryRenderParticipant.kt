package com.lavacrafter.notes.canvas.render

/** Thin bridge only; history scheduling remains inside the existing history renderer for Phase 1. */
internal class HistoryRenderParticipant(
    private val onEvent: (CanvasRenderContext, CanvasRenderEvent) -> CanvasRenderUiUpdate = { _, _ -> CanvasRenderUiUpdate() },
    private val onTrimMemory: (Int) -> Unit = {},
    private val onDetachedCallback: () -> Unit = {},
) : CanvasRenderParticipant {
    override val resourceKind = CanvasRenderResourceKind.InkHistory

    override fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate =
        onEvent(context, event)

    override fun onDetached() = onDetachedCallback()

    override fun trimMemory(level: Int) = onTrimMemory(level)
}
