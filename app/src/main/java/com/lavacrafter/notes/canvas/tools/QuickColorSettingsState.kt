// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.tools

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.QuickColorFamily
import com.lavacrafter.notes.data.QuickColorSettingsSnapshot

@Stable
internal class QuickColorSettingsState(initial: QuickColorSettingsSnapshot = QuickColorSettingsSnapshot()) {
    var snapshot by mutableStateOf(initial.sanitized())
        private set

    fun restore(settings: QuickColorSettingsSnapshot) {
        snapshot = settings.sanitized()
    }

    fun select(family: QuickColorFamily, index: Int?) {
        val validIndex = index?.takeIf { it in 0 until QuickColorSettingsSnapshot.ColorCount }
        snapshot = when (family) {
            QuickColorFamily.PEN -> snapshot.copy(lastPenIndex = validIndex)
            QuickColorFamily.HIGHLIGHTER -> snapshot.copy(lastHighlighterIndex = validIndex)
        }
    }

    fun updateColor(family: QuickColorFamily, index: Int, colorArgb: Int) {
        if (index !in 0 until QuickColorSettingsSnapshot.ColorCount) return
        val colors = snapshot.colors(family).toMutableList().apply {
            this[index] = colorArgb or 0xFF000000.toInt()
        }
        snapshot = when (family) {
            QuickColorFamily.PEN -> snapshot.copy(penColors = colors, lastPenIndex = index)
            QuickColorFamily.HIGHLIGHTER -> snapshot.copy(highlighterColors = colors, lastHighlighterIndex = index)
        }
    }
}
