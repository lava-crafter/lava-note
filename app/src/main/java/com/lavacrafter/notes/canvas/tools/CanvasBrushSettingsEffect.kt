package com.lavacrafter.notes.canvas.tools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect

@Composable
internal fun CanvasBrushSettingsEffect(state: CanvasBrushState, controller: CanvasBrushController, loaded: Boolean) {
    val snapshot = state.snapshot()
    LaunchedEffect(controller, loaded, snapshot) {
        if (loaded) controller.saveDebounced(snapshot)
    }
    DisposableEffect(controller, loaded) {
        onDispose { if (loaded) controller.flush() }
    }
}
