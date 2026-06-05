package com.lavacrafter.notes.canvas.stroke

internal enum class StrokeCommitSource {
    SdkFinished,
    PendingFallback,
    SdkFinishedUnavailableFallback,
    TimeoutFallback,
    CancelFallback,
}
