package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorDotSize
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorHitSize
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorSelectedDotSize
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorSelectedRingBorderWidth
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorSelectedRingPadding
import com.lavacrafter.notes.ui.toolbar.ToolbarQuickColorSelectedRingSize
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation

@Composable
internal fun QuickColorGroup(
    colors: List<Int>,
    selectedIndex: Int?,
    orientation: ToolbarOrientation,
    visibleIndices: List<Int> = colors.indices.take(5).toList(),
    onColorClick: (Int) -> Unit,
) {
    if (orientation == ToolbarOrientation.HORIZONTAL) {
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp), verticalAlignment = Alignment.CenterVertically) {
            QuickColorDots(colors, visibleIndices, selectedIndex, onColorClick)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            QuickColorDots(colors, visibleIndices, selectedIndex, onColorClick)
        }
    }
}

@Composable
private fun QuickColorDots(
    colors: List<Int>,
    visibleIndices: List<Int>,
    selectedIndex: Int?,
    onColorClick: (Int) -> Unit,
) {
    visibleIndices.filter { it in colors.indices }.forEach { index ->
        val argb = colors[index]
        val color = Color(argb)
        val selected = selectedIndex == index
        val dotSize by animateDpAsState(
            if (selected) ToolbarQuickColorSelectedDotSize else ToolbarQuickColorDotSize,
            label = "quick-color-size",
        )
        val description = androidx.compose.ui.res.stringResource(R.string.canvas_quick_color_number, index + 1)
        Box(
            modifier = Modifier
                .size(ToolbarQuickColorHitSize)
                .semantics {
                    contentDescription = description
                    this.selected = selected
                    role = Role.RadioButton
                }
                .clickable(role = Role.RadioButton) { onColorClick(index) },
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(ToolbarQuickColorSelectedRingSize)
                        .border(
                            ToolbarQuickColorSelectedRingBorderWidth,
                            MaterialTheme.colorScheme.onSurface,
                            CircleShape,
                        )
                        .padding(ToolbarQuickColorSelectedRingPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(dotSize)
                            .testTag("canvas-quick-color-dot:$index")
                            .background(color, CircleShape),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(dotSize)
                        .testTag("canvas-quick-color-dot:$index")
                        .clip(CircleShape)
                        .background(color, CircleShape),
                )
            }
        }
    }
}
