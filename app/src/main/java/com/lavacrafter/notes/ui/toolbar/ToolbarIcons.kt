package com.lavacrafter.notes.ui.toolbar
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

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector

fun getToolbarActionIcon(action: ToolbarAction): ImageVector {
    return when (action) {
        ToolbarAction.PEN -> Icons.Default.Draw
        ToolbarAction.HIGHLIGHTER -> Icons.Default.Brush
        ToolbarAction.ERASER -> MaterialInkEraser
        ToolbarAction.LASSO -> MaterialLassoSelect
        ToolbarAction.ADD_PAGE -> Icons.Default.Add
        ToolbarAction.PDF_IMPORT -> Icons.Default.PictureAsPdf
        ToolbarAction.MATH_PAGE -> Icons.Default.Functions
        ToolbarAction.MATH_EDITOR -> Icons.Default.Calculate
        ToolbarAction.SHAPES -> Icons.Default.Hexagon
        ToolbarAction.UNDO -> Icons.AutoMirrored.Filled.Undo
        ToolbarAction.REDO -> Icons.AutoMirrored.Filled.Redo
        ToolbarAction.TWO_FINGER_SCROLL -> Icons.Default.PanTool
    }
}

fun getToolbarActionLabel(action: ToolbarAction): String {
    return when (action) {
        ToolbarAction.PEN -> "Pen"
        ToolbarAction.HIGHLIGHTER -> "Highlighter"
        ToolbarAction.ERASER -> "Eraser"
        ToolbarAction.LASSO -> "Lasso"
        ToolbarAction.ADD_PAGE -> "Add Page"
        ToolbarAction.PDF_IMPORT -> "PDF Import"
        ToolbarAction.MATH_PAGE -> "Math Page"
        ToolbarAction.MATH_EDITOR -> "Math Editor"
        ToolbarAction.SHAPES -> "Shapes"
        ToolbarAction.UNDO -> "Undo"
        ToolbarAction.REDO -> "Redo"
        ToolbarAction.TWO_FINGER_SCROLL -> "Two-finger scroll"
    }
}
