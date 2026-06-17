package com.lavacrafter.notes.canvas.stroke

internal enum class StrokeCommitSource {
    PendingOnUp,
    SdkFinished,
    PendingFallback,
    SdkFinishedUnavailableFallback,
    TimeoutFallback,
    CancelFallback,
}
