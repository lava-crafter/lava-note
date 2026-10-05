package com.lavacrafter.notes.data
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


import android.graphics.Color
import kotlinx.serialization.Serializable

@Serializable
enum class BrushKind {
    FOUNTAIN_PEN,
    // Keep the existing highlighter ordinal stable for ProtoBuf snapshots written before v3.
    HIGHLIGHTER,
    BALLPOINT_PEN,
    PENCIL,
}

@Serializable
data class BrushPresetSnapshot(
    val colorArgb: Int,
    val size: Float,
    val alpha: Float,
    // These fields follow V1's color/size/alpha fields to preserve their ProtoBuf tags.
    val id: String = "",
    val kind: BrushKind = BrushKind.FOUNTAIN_PEN,
    val name: String? = null,
    val pressureSettings: AdvancedPressureSettings = AdvancedPressureSettings(),
)

@Serializable
data class BrushSettingsSnapshot(
    val version: Int = 2,
    val selectedPenPresetId: String = "PEN_1",
    val selectedHighlighterPresetId: String = "HIGHLIGHTER_1",
    // Keep the V1 fields at their original ProtoBuf positions so existing settings decode.
    val pen1: BrushPresetSnapshot = BrushPresetSnapshot(colorArgb = Color.BLACK, size = 5f, alpha = 1f),
    val pen2: BrushPresetSnapshot = BrushPresetSnapshot(colorArgb = 0xFF1565C0.toInt(), size = 5.5f, alpha = 1f),
    val pencil: BrushPresetSnapshot = BrushPresetSnapshot(colorArgb = 0xFF616161.toInt(), size = 4.5f, alpha = 0.72f),
    val highlighter1: BrushPresetSnapshot = BrushPresetSnapshot(colorArgb = 0xFFF9A825.toInt(), size = 30f, alpha = 0.4f),
    val highlighter2: BrushPresetSnapshot = BrushPresetSnapshot(colorArgb = 0xFF80CBC4.toInt(), size = 30f, alpha = 0.4f),
    val penPresets: List<BrushPresetSnapshot> = emptyList(),
    val highlighterPresets: List<BrushPresetSnapshot> = emptyList(),
    val lastEditedPenPresetId: String? = null,
)

internal fun BrushSettingsSnapshot.migratePressureSettings(settings: AdvancedPressureSettings): BrushSettingsSnapshot =
    if (version >= 3) this else copy(
        pen1 = pen1.copy(pressureSettings = settings),
        pen2 = pen2.copy(pressureSettings = settings),
        pencil = pencil.copy(pressureSettings = settings),
        penPresets = penPresets.map { it.copy(pressureSettings = settings) },
    )
