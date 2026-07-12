package com.lavacrafter.notes.canvas.session

sealed interface DocumentLoadState {
    data object NotLoaded : DocumentLoadState
    data class Loading(val refreshToken: Int) : DocumentLoadState
    data class Loaded(val refreshToken: Int) : DocumentLoadState
    data class Failed(val refreshToken: Int, val cause: Throwable) : DocumentLoadState
}

internal class CanvasDocumentLoadCoordinator {
    @Volatile
    var state: DocumentLoadState = DocumentLoadState.NotLoaded
        private set

    @Synchronized
    fun begin(refreshToken: Int): Boolean {
        val current = state
        if (current is DocumentLoadState.Loaded && current.refreshToken == refreshToken) return false
        if (current is DocumentLoadState.Loading && current.refreshToken == refreshToken) return false
        state = DocumentLoadState.Loading(refreshToken)
        return true
    }

    @Synchronized fun complete(refreshToken: Int) { state = DocumentLoadState.Loaded(refreshToken) }
    @Synchronized fun fail(refreshToken: Int, cause: Throwable) { state = DocumentLoadState.Failed(refreshToken, cause) }
}
