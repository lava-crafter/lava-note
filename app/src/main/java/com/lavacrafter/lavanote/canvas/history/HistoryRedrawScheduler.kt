package com.lavacrafter.notes.canvas.history

internal interface HistoryRedrawScheduler {
    fun requestRedraw(reason: String)

    fun requestRedrawAfterInputIdle(reason: String)

    fun flushNow(reason: String)

    fun onRealtimeInputStarted()

    fun onRealtimeInputEnded()
}

internal class ImmediateHistoryRedrawScheduler(
    private val onCommittedRedraw: (String) -> Unit,
    private val onImmediateRedraw: (String) -> Unit = onCommittedRedraw,
) : HistoryRedrawScheduler {
    constructor(bridge: CanvasHistoryRedrawBridge) : this(
        onCommittedRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = false) },
        onImmediateRedraw = { reason -> bridge.requestRedraw(reason = reason, immediate = true) },
    )

    override fun requestRedraw(reason: String) {
        onCommittedRedraw(reason)
    }

    override fun requestRedrawAfterInputIdle(reason: String) {
        onCommittedRedraw(reason)
    }

    override fun flushNow(reason: String) {
        onImmediateRedraw(reason)
    }

    override fun onRealtimeInputStarted() = Unit

    override fun onRealtimeInputEnded() = Unit
}
