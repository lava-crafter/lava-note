package com.lavacrafter.notes.canvas.tools

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color as ComposeColor
import com.lavacrafter.notes.data.BrushSettingsSnapshot

@Stable
internal class CanvasBrushState {
    val penPreset1 = BrushPresetState(BrushPresetId.PEN_1, ComposeColor.Black, 5f, 1f)
    val penPreset2 = BrushPresetState(BrushPresetId.PEN_2, ComposeColor(0xFF1565C0), 5.5f, 1f)
    val pencilPreset = BrushPresetState(BrushPresetId.PENCIL, ComposeColor(0xFF616161), 4.5f, 0.72f)
    val highlighterPreset1 = BrushPresetState(BrushPresetId.HIGHLIGHTER_1, ComposeColor(0xFFF9A825), 30f, 0.4f)
    val highlighterPreset2 = BrushPresetState(BrushPresetId.HIGHLIGHTER_2, ComposeColor(0xFF80CBC4), 30f, 0.4f)

    var selectedPenPresetId by mutableStateOf(BrushPresetId.PEN_1)
    var selectedHighlighterPresetId by mutableStateOf(BrushPresetId.HIGHLIGHTER_1)
    var eraserSize by mutableStateOf(40f)

    fun presetState(id: BrushPresetId): BrushPresetState {
        return when (id) {
            BrushPresetId.PEN_1 -> penPreset1
            BrushPresetId.PEN_2 -> penPreset2
            BrushPresetId.PENCIL -> pencilPreset
            BrushPresetId.HIGHLIGHTER_1 -> highlighterPreset1
            BrushPresetId.HIGHLIGHTER_2 -> highlighterPreset2
        }
    }

    fun snapshot(): BrushSettingsSnapshot {
        return BrushSettingsSnapshot(
            selectedPenPresetId = selectedPenPresetId.name,
            selectedHighlighterPresetId = selectedHighlighterPresetId.name,
            pen1 = penPreset1.snapshot(),
            pen2 = penPreset2.snapshot(),
            pencil = pencilPreset.snapshot(),
            highlighter1 = highlighterPreset1.snapshot(),
            highlighter2 = highlighterPreset2.snapshot(),
        )
    }

    fun restore(snapshot: BrushSettingsSnapshot) {
        penPreset1.restore(snapshot.pen1)
        penPreset2.restore(snapshot.pen2)
        pencilPreset.restore(snapshot.pencil)
        highlighterPreset1.restore(snapshot.highlighter1)
        highlighterPreset2.restore(snapshot.highlighter2)

        // Preset IDs remain persisted for backwards compatibility, but the UI now exposes
        // one pressure pen and one highlighter. Move a legacy active preset's effective
        // settings into the visible preset before canonicalizing the selected IDs.
        when (snapshot.selectedPenPresetId.toBrushPresetId()) {
            BrushPresetId.PEN_2 -> penPreset1.restore(penPreset2.snapshot())
            BrushPresetId.PENCIL -> penPreset1.restore(pencilPreset.snapshot().copy(alpha = 1f))
            else -> Unit
        }
        when (snapshot.selectedHighlighterPresetId.toBrushPresetId()) {
            BrushPresetId.HIGHLIGHTER_2 -> highlighterPreset1.restore(highlighterPreset2.snapshot())
            else -> Unit
        }
        selectedPenPresetId = BrushPresetId.PEN_1
        selectedHighlighterPresetId = BrushPresetId.HIGHLIGHTER_1
    }

    private fun String.toBrushPresetId(): BrushPresetId? {
        return BrushPresetId.entries.firstOrNull { it.name == this }
    }
}

@Composable
internal fun rememberCanvasBrushState(noteId: Long): CanvasBrushState {
    return remember(noteId) { CanvasBrushState() }
}
