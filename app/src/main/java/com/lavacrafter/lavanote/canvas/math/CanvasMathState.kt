package com.lavacrafter.notes.canvas.math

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.defaultMathEditorRequest

@Stable
internal class CanvasMathState(
    initialMathPageIndex: Int = 0,
) {
    var activeMathPageIndex by mutableIntStateOf(initialMathPageIndex)
    var selectedMathWidgetIndex by mutableStateOf<Int?>(null)
    var mathModeEnabled by mutableStateOf(false)
    var showMathEditor by mutableStateOf(false)
    var mathEditorOperation by mutableStateOf(MathEditorOperation.FUNCTION)
    var mathEditorRequest by mutableStateOf<MathEditorRequest?>(null)
    var mathSelectionPreviewWidgetIndex by mutableStateOf<Int?>(null)
    var stylusPointPreviewPinned by mutableStateOf(false)

    fun ensureMathEditorRequest(widgets: List<com.lavacrafter.notes.math.MathWidget>) {
        if (mathEditorRequest == null) {
            mathEditorRequest = defaultMathEditorRequest(
                operation = MathEditorOperation.FUNCTION,
                workspaceOrigin = Offset.Zero,
                selectedWidgetIndex = selectedMathWidgetIndex,
                widgets = widgets,
            )
        }
    }
}

@Composable
internal fun rememberCanvasMathState(noteId: Long): CanvasMathState {
    return remember(noteId) { CanvasMathState() }
}
