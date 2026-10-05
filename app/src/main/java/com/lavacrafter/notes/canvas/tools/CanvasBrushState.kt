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
import com.lavacrafter.notes.data.AdvancedPressureSettings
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
    private var lastEditedPenPresetId by mutableStateOf<BrushPresetId?>(null)

    fun markPenEdited(id: BrushPresetId) {
        if (mutablePenPresets.any { it.id == id }) lastEditedPenPresetId = id
    }

    fun presetState(id: BrushPresetId): BrushPresetState {
        return (mutablePenPresets + mutableHighlighterPresets).firstOrNull { it.id == id }
            ?: selectedPenPreset()
    }

    fun selectedPenPreset(): BrushPresetState =
        mutablePenPresets.firstOrNull { it.id == selectedPenPresetId } ?: mutablePenPresets.first()

    fun selectedHighlighterPreset(): BrushPresetState =
        mutableHighlighterPresets.firstOrNull { it.id == selectedHighlighterPresetId } ?: mutableHighlighterPresets.first()

    fun addPenPreset(kind: BrushKind? = null): BrushPresetState {
        require(kind != BrushKind.HIGHLIGHTER)
        val source = mutablePenPresets.firstOrNull {
            it.id == lastEditedPenPresetId && (kind == null || it.kind == kind)
        } ?: defaultPenPresets().first { kind == null || it.kind == kind }
        val added = preset(
            id = BrushPresetId(UUID.randomUUID().toString()),
            kind = source.kind,
            name = null,
            color = source.color,
            size = source.size,
            alpha = source.alpha,
            pressureSettings = source.pressureSettings,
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

    fun movePenPreset(id: BrushPresetId, targetIndex: Int): Boolean {
        val sourceIndex = mutablePenPresets.indexOfFirst { it.id == id }
        if (sourceIndex < 0) return false
        val destination = targetIndex.coerceIn(0, mutablePenPresets.lastIndex)
        if (sourceIndex == destination) return false
        mutablePenPresets.add(destination, mutablePenPresets.removeAt(sourceIndex))
        return true
    }

    fun snapshot(): BrushSettingsSnapshot {
        return BrushSettingsSnapshot(
            version = 4,
            selectedPenPresetId = selectedPenPreset().id.value,
            selectedHighlighterPresetId = selectedHighlighterPreset().id.value,
            penPresets = mutablePenPresets.map(BrushPresetState::snapshot),
            highlighterPresets = mutableHighlighterPresets.map(BrushPresetState::snapshot),
            lastEditedPenPresetId = lastEditedPenPresetId?.value,
        )
    }

    fun restore(snapshot: BrushSettingsSnapshot) {
        lastEditedPenPresetId = snapshot.lastEditedPenPresetId?.let(::BrushPresetId)
        val restoredPens = snapshot.penPresets
            .filter { it.kind.isPenFamily() && it.id.isNotBlank() }
            .map { preset ->
                val automaticName = snapshot.version < 4 && preset.name == legacyPresetName(BrushPresetId(preset.id))
                stateFromSnapshot(if (automaticName) preset.copy(name = null) else preset)
            }
        val restoredHighlighters = snapshot.highlighterPresets
            .filter { it.kind == BrushKind.HIGHLIGHTER && it.id.isNotBlank() }
            .map { preset ->
                val automaticName = snapshot.version < 4 && preset.name == legacyPresetName(BrushPresetId(preset.id))
                stateFromSnapshot(if (automaticName) preset.copy(name = null) else preset)
            }
        if (snapshot.version >= 2 && (restoredPens.isNotEmpty() || restoredHighlighters.isNotEmpty())) {
            replacePresets(mutablePenPresets, restoredPens.ifEmpty(::defaultPenPresets))
            replacePresets(mutableHighlighterPresets, restoredHighlighters.ifEmpty(::defaultHighlighterPresets))
            selectedPenPresetId = selectedIdOrDefault(
                snapshot.selectedPenPresetId,
                mutablePenPresets,
                BrushPresetId.DefaultPen1,
                legacyIds = mapOf(
                    "PEN_1" to BrushPresetId.DefaultPen1,
                    "PEN_2" to BrushPresetId.DefaultPen2,
                    "PENCIL" to BrushPresetId.DefaultPencil,
                ),
            )
            selectedHighlighterPresetId = selectedIdOrDefault(
                snapshot.selectedHighlighterPresetId,
                mutableHighlighterPresets,
                BrushPresetId.DefaultHighlighter1,
                legacyIds = mapOf(
                    "HIGHLIGHTER_1" to BrushPresetId.DefaultHighlighter1,
                    "HIGHLIGHTER_2" to BrushPresetId.DefaultHighlighter2,
                ),
            )
            return
        }

        replacePresets(
            mutablePenPresets,
            listOf(
                stateFromLegacy(BrushPresetId.DefaultPen1, snapshot.pen1),
                stateFromLegacy(BrushPresetId.DefaultPen2, snapshot.pen2, BrushKind.BALLPOINT_PEN),
                stateFromLegacy(BrushPresetId.DefaultPencil, snapshot.pencil, BrushKind.PENCIL),
            ),
        )
        replacePresets(
            mutableHighlighterPresets,
            listOf(
                stateFromLegacy(BrushPresetId.DefaultHighlighter1, snapshot.highlighter1, BrushKind.HIGHLIGHTER),
                stateFromLegacy(BrushPresetId.DefaultHighlighter2, snapshot.highlighter2, BrushKind.HIGHLIGHTER),
            ),
        )
        selectedPenPresetId = selectedIdOrDefault(
            snapshot.selectedPenPresetId,
            mutablePenPresets,
            BrushPresetId.DefaultPen1,
            legacyIds = mapOf(
                "PEN_1" to BrushPresetId.DefaultPen1,
                "PEN_2" to BrushPresetId.DefaultPen2,
                "PENCIL" to BrushPresetId.DefaultPencil,
            ),
        )
        selectedHighlighterPresetId = selectedIdOrDefault(
            snapshot.selectedHighlighterPresetId,
            mutableHighlighterPresets,
            BrushPresetId.DefaultHighlighter1,
            legacyIds = mapOf(
                "HIGHLIGHTER_1" to BrushPresetId.DefaultHighlighter1,
                "HIGHLIGHTER_2" to BrushPresetId.DefaultHighlighter2,
            ),
        )
    }

    private fun selectedIdOrDefault(
        id: String,
        presets: List<BrushPresetState>,
        defaultId: BrushPresetId,
        legacyIds: Map<String, BrushPresetId>,
    ): BrushPresetId {
        val candidate = legacyIds[id] ?: BrushPresetId(id)
        return presets.firstOrNull { it.id == candidate }?.id
            ?: presets.firstOrNull { it.id == defaultId }?.id
            ?: presets.first().id
    }

    private fun replacePresets(target: MutableList<BrushPresetState>, values: List<BrushPresetState>) {
        target.clear()
        target.addAll(values)
    }

    private fun stateFromSnapshot(snapshot: BrushPresetSnapshot): BrushPresetState {
        val id = BrushPresetId(snapshot.id)
        val kind = canonicalKind(id, snapshot.kind)
        return preset(
            id = id,
            kind = kind,
            name = snapshot.name,
            color = ComposeColor(snapshot.colorArgb),
            size = clampBrushSize(kind, snapshot.size),
            alpha = snapshot.alpha,
            pressureSettings = snapshot.pressureSettings,
        )
    }

    private fun stateFromLegacy(
        id: BrushPresetId,
        snapshot: BrushPresetSnapshot,
        kind: BrushKind = BrushKind.FOUNTAIN_PEN,
    ): BrushPresetState = preset(id, kind, null, ComposeColor(snapshot.colorArgb), clampBrushSize(kind, snapshot.size), snapshot.alpha, snapshot.pressureSettings)

    private fun legacyPresetName(id: BrushPresetId): String? = when (id) {
        BrushPresetId.DefaultPen1 -> "Fountain Pen 1"
        BrushPresetId.DefaultPen2 -> "Ballpoint Pen"
        BrushPresetId.DefaultPencil -> "Pencil"
        BrushPresetId.DefaultHighlighter1 -> "Highlighter 1"
        BrushPresetId.DefaultHighlighter2 -> "Highlighter 2"
        else -> null
    }

    private fun canonicalKind(id: BrushPresetId, fallback: BrushKind): BrushKind = when (id) {
        BrushPresetId.DefaultPen1 -> BrushKind.FOUNTAIN_PEN
        BrushPresetId.DefaultPen2 -> BrushKind.BALLPOINT_PEN
        BrushPresetId.DefaultPencil -> BrushKind.PENCIL
        BrushPresetId.DefaultHighlighter1, BrushPresetId.DefaultHighlighter2 -> BrushKind.HIGHLIGHTER
        else -> fallback
    }

    private fun defaultPenPresets() = listOf(
        preset(BrushPresetId.DefaultPen1, BrushKind.FOUNTAIN_PEN, null, ComposeColor.Black, 5f, 1f),
        preset(BrushPresetId.DefaultPen2, BrushKind.BALLPOINT_PEN, null, ComposeColor(0xFF1565C0), 5.5f, 1f),
        preset(BrushPresetId.DefaultPencil, BrushKind.PENCIL, null, ComposeColor(0xFF616161), 4.5f, 0.72f),
    )

    private fun defaultHighlighterPresets() = listOf(
        preset(BrushPresetId.DefaultHighlighter1, BrushKind.HIGHLIGHTER, null, ComposeColor(0xFFF9A825), 30f, 0.4f),
        preset(BrushPresetId.DefaultHighlighter2, BrushKind.HIGHLIGHTER, null, ComposeColor(0xFF80CBC4), 30f, 0.4f),
    )

    private fun preset(
        id: BrushPresetId,
        kind: BrushKind,
        name: String?,
        color: ComposeColor,
        size: Float,
        alpha: Float,
        pressureSettings: AdvancedPressureSettings = AdvancedPressureSettings(),
    ) = BrushPresetState(id, kind, name, color, size, alpha, pressureSettings)

    private fun BrushKind.isPenFamily(): Boolean = this != BrushKind.HIGHLIGHTER
}

@Composable
internal fun rememberCanvasBrushState(noteId: Long): CanvasBrushState = remember(noteId) { CanvasBrushState() }
