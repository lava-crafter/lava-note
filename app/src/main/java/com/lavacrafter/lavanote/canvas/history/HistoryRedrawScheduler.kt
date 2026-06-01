package com.lavacrafter.notes.canvas.history

internal interface HistoryRedrawScheduler {
    fun requestRedraw(reason: String)

    fun requestRedrawAfterInputIdle(reason: String)

    fun flushNow(reason: String)

    fun onRealtimeInputStarted()

    fun onRealtimeInputEnded()
}

internal class ImmediateHistoryRedrawScheduler(
    private val onCommittedRedraw: () -> Unit,
) : HistoryRedrawScheduler {
    constructor(bridge: CanvasHistoryRedrawBridge) : this(bridge::onStrokesCommitted)

    override fun requestRedraw(reason: String) {
        onCommittedRedraw()
    }

    override fun requestRedrawAfterInputIdle(reason: String) {
        onCommittedRedraw()
    }

    override fun flushNow(reason: String) {
        onCommittedRedraw()
    }

    override fun onRealtimeInputStarted() = Unit

    override fun onRealtimeInputEnded() = Unit
}
