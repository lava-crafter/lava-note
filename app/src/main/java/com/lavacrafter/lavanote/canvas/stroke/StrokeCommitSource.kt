package com.lavacrafter.notes.canvas.stroke

internal enum class StrokeCommitSource {
    SdkFinished,
    PendingFallback,
    TimeoutFallback,
    CancelFallback,
}
