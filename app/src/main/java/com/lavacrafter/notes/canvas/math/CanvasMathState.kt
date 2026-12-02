// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.math

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Stable
internal class CanvasMathState(
    initialMathPageIndex: Int = 0,
) {
    var activeMathPageIndex by mutableIntStateOf(initialMathPageIndex)
    var selectedMathWidgetIndex by mutableStateOf<Int?>(null)
}

@Composable
internal fun rememberCanvasMathState(noteId: Long): CanvasMathState {
    return remember(noteId) { CanvasMathState() }
}
