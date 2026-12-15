// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Hexagon
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.lavacrafter.notes.R

/**
 * The toolbar's icon for [action], used by the toolbar itself and by its settings. All are
 * outlined, so the only filled marks on the toolbar are the ink colors.
 */
@Composable
fun getToolbarActionIcon(action: ToolbarAction): ImageVector {
    return when (action) {
        ToolbarAction.PEN -> ImageVector.vectorResource(R.drawable.ic_stylus_fountain_pen)
        ToolbarAction.HIGHLIGHTER -> Icons.Outlined.Brush
        ToolbarAction.ERASER -> MaterialInkEraser
        ToolbarAction.LASSO -> MaterialLassoSelect
        ToolbarAction.ADD_PAGE -> Icons.Outlined.Add
        ToolbarAction.PDF_IMPORT -> Icons.Outlined.PictureAsPdf
        ToolbarAction.MATH_PAGE -> Icons.Outlined.Functions
        ToolbarAction.MATH_EDITOR -> Icons.Outlined.Calculate
        ToolbarAction.SHAPES -> Icons.Outlined.Hexagon
        ToolbarAction.UNDO -> Icons.AutoMirrored.Outlined.Undo
        ToolbarAction.REDO -> Icons.AutoMirrored.Outlined.Redo
        ToolbarAction.TWO_FINGER_SCROLL -> Icons.Outlined.PanTool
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
