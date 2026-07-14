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
data class BrushPresetSnapshot(
    val colorArgb: Int,
    val size: Float,
    val alpha: Float
)

@Serializable
data class BrushSettingsSnapshot(
    val version: Int = 1,
    val selectedPenPresetId: String = "PEN_1",
    val selectedHighlighterPresetId: String = "HIGHLIGHTER_1",
    val pen1: BrushPresetSnapshot = BrushPresetSnapshot(Color.BLACK, 5f, 1f),
    val pen2: BrushPresetSnapshot = BrushPresetSnapshot(0xFF1565C0.toInt(), 5.5f, 1f),
    val pencil: BrushPresetSnapshot = BrushPresetSnapshot(0xFF616161.toInt(), 4.5f, 0.72f),
    val highlighter1: BrushPresetSnapshot = BrushPresetSnapshot(0xFFF9A825.toInt(), 30f, 0.4f),
    val highlighter2: BrushPresetSnapshot = BrushPresetSnapshot(0xFF80CBC4.toInt(), 30f, 0.4f)
)