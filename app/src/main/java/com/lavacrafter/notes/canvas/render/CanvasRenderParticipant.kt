package com.lavacrafter.notes.canvas.render

internal interface CanvasRenderParticipant {
    val resourceKind: CanvasRenderResourceKind

    fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate

    /** Releases queued speculative work when a retained canvas is no longer visible. */
    fun onRenderingActiveChanged(active: Boolean) = Unit

    fun onDetached()

    fun trimMemory(level: Int)
}
