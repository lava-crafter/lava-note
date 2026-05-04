package com.lavacrafter.notes.ui.toolbar

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector

fun getToolbarActionIcon(action: ToolbarAction): ImageVector {
    return when (action) {
        ToolbarAction.PEN -> Icons.Default.Draw
        ToolbarAction.HIGHLIGHTER -> Icons.Default.Brush
        ToolbarAction.ERASER -> Icons.Default.CleaningServices
        ToolbarAction.LASSO -> Icons.Default.CropFree
        ToolbarAction.ADD_PAGE -> Icons.Default.Add
        ToolbarAction.PDF_IMPORT -> Icons.Default.PictureAsPdf
        ToolbarAction.MATH_PAGE -> Icons.Default.Functions
        ToolbarAction.MATH_EDITOR -> Icons.Default.Calculate
        ToolbarAction.SHAPES -> Icons.Default.Hexagon
        ToolbarAction.UNDO -> Icons.AutoMirrored.Filled.Undo
        ToolbarAction.REDO -> Icons.AutoMirrored.Filled.Redo
        ToolbarAction.SIDEBAR -> Icons.Default.GridView
    }
}
