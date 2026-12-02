// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect

@Composable
internal fun CanvasBrushSettingsEffect(controller: CanvasBrushController) {
    LaunchedEffect(controller) { controller.load() }
    val loaded = controller.isLoaded
    val snapshot = controller.state.snapshot()
    LaunchedEffect(controller, loaded, snapshot) {
        if (loaded) controller.saveDebounced(snapshot)
    }
    DisposableEffect(controller) {
        onDispose { if (controller.isLoaded) controller.flush() }
    }
}
