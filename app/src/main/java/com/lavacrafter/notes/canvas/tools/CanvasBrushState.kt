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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color as ComposeColor
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.data.BrushPresetSnapshot
import com.lavacrafter.notes.data.BrushSettingsSnapshot
import java.util.UUID

@Stable
internal class CanvasBrushState {
    private val mutablePenPresets = mutableStateListOf<BrushPresetState>().apply { addAll(defaultPenPresets()) }
    private val mutableHighlighterPresets = mutableStateListOf<BrushPresetState>().apply { addAll(defaultHighlighterPresets()) }

    val penPresets: List<BrushPresetState> get() = mutablePenPresets
    val highlighterPresets: List<BrushPresetState> get() = mutableHighlighterPresets

    var selectedPenPresetId by mutableStateOf(BrushPresetId.DefaultPen1)
    var selectedHighlighterPresetId by mutableStateOf(BrushPresetId.DefaultHighlighter1)
    var eraserSize by mutableStateOf(40f)

    fun presetState(id: BrushPresetId): BrushPresetState {
        return (mutablePenPresets + mutableHighlighterPresets).firstOrNull { it.id == id }
            ?: selectedPenPreset()
    }

    fun selectedPenPreset(): BrushPresetState =
        mutablePenPresets.firstOrNull { it.id == selectedPenPresetId } ?: mutablePenPresets.first()

    fun selectedHighlighterPreset(): BrushPresetState =
        mutableHighlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId } ?: mutableHighlighterPresets.first()

    fun addPenPreset(): BrushPresetState {
        val source = selectedPenPreset()
        val added = preset(
            id = BrushPresetId(UUID.randomUUID().toString()),
            kind = source.kind,
            name = "Fountain Pen ${mutablePenPresets.size + 1}",
            color = source.color,
            size = source.size,
            alpha = source.alpha,
        )
        mutablePenPresets.add(added)
        selectedPenPresetId = added.id
        return added
    }

    fun deletePenPreset(id: BrushPresetId = selectedPenPresetId): Boolean {
        if (mutablePenPresets.size <= 1) return false
        val index = mutablePenPresets.indexOfFirst { it.id == id }
        if (index < 0) return false
        mutablePenPresets.removeAt(index)
        if (selectedPenPresetId == id) {
            selectedPenPresetId = mutablePenPresets[index.coerceAtMost(mutablePenPresets.lastIndex)].id
        }
        return true
    }

    fun snapshot(): BrushSettingsSnapshot {
        return BrushSettingsSnapshot(
            version = 2,
            selectedPenPresetId = selectedPenPreset().id.value,
            selectedHighlighterPresetId = selectedHighlighterPreset().id.value,
            penPresets = mutablePenPresets.map(BrushPresetState::snapshot),
            highlighterPresets = mutableHighlighterPresets.map(BrushPresetState::snapshot),
        )
    }

    fun restore(snapshot: BrushSettingsSnapshot) {
        val restoredPens = snapshot.penPresets
            .filter { it.kind == BrushKind.FOUNTAIN_PEN && it.id.isNotBlank() }
            .map(::stateFromSnapshot)
        val restoredHighlighters = snapshot.highlighterPresets
            .filter { it.kind == BrushKind.HIGHLIGHTER && it.id.isNotBlank() }
            .map(::stateFromSnapshot)
        if (snapshot.version >= 2 && (restoredPens.isNotEmpty() || restoredHighlighters.isNotEmpty())) {
            replacePresets(mutablePenPresets, restoredPens.ifEmpty(::defaultPenPresets))
            replacePresets(mutableHighlighterPresets, restoredHighlighters.ifEmpty(::defaultHighlighterPresets))
            selectedPenPresetId = selectedIdOrFirst(snapshot.selectedPenPresetId, mutablePenPresets)
            selectedHighlighterPresetId = selectedIdOrFirst(snapshot.selectedHighlighterPresetId, mutableHighlighterPresets)
            return
        }

        // V1 had fixed IDs. Migrate only its two pressure-pen settings into the two
        // Fountain Pen defaults; Pencil was never a Fountain Pen preset.
        replacePresets(
            mutablePenPresets,
            listOf(
                stateFromLegacy(BrushPresetId.DefaultPen1, "Fountain Pen 1", snapshot.pen1),
                stateFromLegacy(BrushPresetId.DefaultPen2, "Fountain Pen 2", snapshot.pen2),
            ),
        )
        replacePresets(
            mutableHighlighterPresets,
            listOf(
                stateFromLegacy(BrushPresetId.DefaultHighlighter1, "Highlighter 1", snapshot.highlighter1, BrushKind.HIGHLIGHTER),
                stateFromLegacy(BrushPresetId.DefaultHighlighter2, "Highlighter 2", snapshot.highlighter2, BrushKind.HIGHLIGHTER),
            ),
        )
        selectedPenPresetId = if (snapshot.selectedPenPresetId == "PEN_2") {
            BrushPresetId.DefaultPen2
        } else {
            BrushPresetId.DefaultPen1
        }
        selectedHighlighterPresetId = if (snapshot.selectedHighlighterPresetId == "HIGHLIGHTER_2") {
            BrushPresetId.DefaultHighlighter2
        } else {
            BrushPresetId.DefaultHighlighter1
        }
    }

    private fun selectedIdOrFirst(id: String, presets: List<BrushPresetState>): BrushPresetId =
        presets.firstOrNull { it.id.value == id }?.id ?: presets.first().id

    private fun replacePresets(target: MutableList<BrushPresetState>, values: List<BrushPresetState>) {
        target.clear()
        target.addAll(values)
    }

    private fun stateFromSnapshot(snapshot: BrushPresetSnapshot): BrushPresetState = preset(
        id = BrushPresetId(snapshot.id),
        kind = snapshot.kind,
        name = snapshot.name,
        color = ComposeColor(snapshot.colorArgb),
        size = snapshot.size,
        alpha = snapshot.alpha,
    )

    private fun stateFromLegacy(
        id: BrushPresetId,
        name: String,
        snapshot: BrushPresetSnapshot,
        kind: BrushKind = BrushKind.FOUNTAIN_PEN,
    ): BrushPresetState = preset(id, kind, name, ComposeColor(snapshot.colorArgb), snapshot.size, snapshot.alpha)

    private fun defaultPenPresets() = listOf(
        preset(BrushPresetId.DefaultPen1, BrushKind.FOUNTAIN_PEN, "Fountain Pen 1", ComposeColor.Black, 5f, 1f),
        preset(BrushPresetId.DefaultPen2, BrushKind.FOUNTAIN_PEN, "Fountain Pen 2", ComposeColor(0xFF1565C0), 5.5f, 1f),
    )

    private fun defaultHighlighterPresets() = listOf(
        preset(BrushPresetId.DefaultHighlighter1, BrushKind.HIGHLIGHTER, "Highlighter 1", ComposeColor(0xFFF9A825), 30f, 0.4f),
        preset(BrushPresetId.DefaultHighlighter2, BrushKind.HIGHLIGHTER, "Highlighter 2", ComposeColor(0xFF80CBC4), 30f, 0.4f),
    )

    private fun preset(
        id: BrushPresetId,
        kind: BrushKind,
        name: String?,
        color: ComposeColor,
        size: Float,
        alpha: Float,
    ) = BrushPresetState(id, kind, name, color, size, alpha)
}

@Composable
internal fun rememberCanvasBrushState(noteId: Long): CanvasBrushState = remember(noteId) { CanvasBrushState() }
