// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CanvasBrushController(
    val state: CanvasBrushState,
    private val appPreferences: AppPreferences,
) {
    var isLoaded by mutableStateOf(false)
        private set
    private val loadMutex = Mutex()
    fun currentBrush(selectedToolType: ToolType): Brush {
        return when (selectedToolType) {
            ToolType.PEN -> brushFromPreset(state.presetState(state.selectedPenPresetId)).let { brush ->
                val settings = state.selectedPenPreset().pressureSettings
                brush.copy(size = brush.size * settings.maxWidth, pressureResponse = settings.response)
            }
            ToolType.HIGHLIGHTER -> brushFromPreset(state.presetState(state.selectedHighlighterPresetId))
            ToolType.ERASER -> Brush(ToolType.ERASER, AndroidColor.WHITE, state.eraserSize, 1f, PenMode.FIXED, epsilon = 0.1f)
            ToolType.LASSO -> Brush.createDefault()
            ToolType.SHAPES -> brushFromPreset(state.presetState(state.selectedPenPresetId), type = ToolType.SHAPES)
        }
    }

    suspend fun load() {
        loadMutex.withLock {
            if (!isLoaded) {
                state.restore(appPreferences.loadBrushSettings())
                isLoaded = true
            }
        }
    }

    fun saveDebounced(snapshot: BrushSettingsSnapshot) {
        appPreferences.saveBrushSettings(snapshot)
    }

    fun flush() {
        appPreferences.saveBrushSettings(state.snapshot(), immediate = true)
    }

}

internal fun brushFromPreset(preset: BrushPresetState, type: ToolType = preset.kind.toolType()): Brush {
    return Brush(
        type = type,
        color = preset.effectiveColor.toArgb(),
        size = preset.size,
        alpha = if (preset.kind.supportsOpacity()) preset.alpha else 1f,
        penMode = preset.kind.penMode(),
        epsilon = if (type == ToolType.SHAPES) 0.05f else 0.01f,
    )
}
