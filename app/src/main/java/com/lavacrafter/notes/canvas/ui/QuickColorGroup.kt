package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.toolbar.ToolbarOrientation

@Composable
internal fun QuickColorGroup(
    colors: List<Int>,
    selectedIndex: Int?,
    orientation: ToolbarOrientation,
    onColorClick: (Int) -> Unit,
) {
    if (orientation == ToolbarOrientation.HORIZONTAL) {
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp), verticalAlignment = Alignment.CenterVertically) {
            QuickColorDots(colors, selectedIndex, onColorClick)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            QuickColorDots(colors, selectedIndex, onColorClick)
        }
    }
}

@Composable
private fun QuickColorDots(colors: List<Int>, selectedIndex: Int?, onColorClick: (Int) -> Unit) {
    colors.take(5).forEachIndexed { index, argb ->
    val color = Color(argb)
        val selected = selectedIndex == index
        val dotSize by animateDpAsState(if (selected) 28.dp else 24.dp, label = "quick-color-size")
        val description = androidx.compose.ui.res.stringResource(R.string.canvas_quick_color_number, index + 1)
        Box(
            modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .then(
                        if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier,
                    )
                .semantics {
                    contentDescription = description
                    this.selected = selected
                    role = Role.RadioButton
                }
                .clickable { onColorClick(index) },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                        .size(dotSize)
                    .background(color, CircleShape),
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), CircleShape),
                )
            }
        }
    }
}
