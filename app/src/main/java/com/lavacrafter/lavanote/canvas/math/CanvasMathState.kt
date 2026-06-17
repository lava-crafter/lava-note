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
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest

@Stable
internal class CanvasMathState(
    initialMathPageIndex: Int = 0,
    initialMathEditorRequest: MathEditorRequest,
) {
    var activeMathPageIndex by mutableIntStateOf(initialMathPageIndex)
    var selectedMathWidgetIndex by mutableStateOf<Int?>(null)
    var mathModeEnabled by mutableStateOf(false)
    var showMathEditor by mutableStateOf(false)
    var mathEditorOperation by mutableStateOf(MathEditorOperation.FUNCTION)
    var mathEditorRequest by mutableStateOf(initialMathEditorRequest)
    var mathSelectionPreviewWidgetIndex by mutableStateOf<Int?>(null)
    var stylusPointPreviewPinned by mutableStateOf(false)
}

@Composable
internal fun rememberCanvasMathState(
    noteId: Long,
    initialMathEditorRequest: MathEditorRequest,
): CanvasMathState {
    return remember(noteId) {
        CanvasMathState(initialMathEditorRequest = initialMathEditorRequest)
    }
}
