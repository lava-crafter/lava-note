package com.lavacrafter.notes.canvas.render

internal interface CanvasRenderParticipant {
    val resourceKind: CanvasRenderResourceKind

    fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate

    fun onDetached()

    fun trimMemory(level: Int)
}
