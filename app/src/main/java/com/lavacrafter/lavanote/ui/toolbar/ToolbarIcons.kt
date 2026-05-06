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
        ToolbarAction.SIDEBAR -> "Sidebar"
    }
}
