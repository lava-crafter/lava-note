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


import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun FloatingNoteToolbar(
    config: ToolbarLayoutConfig,
    onPositionChanged: (ToolbarPosition) -> Unit,
    onBoundsChanged: (Rect) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (ToolbarAction) -> Unit,
) {
    var position by remember { mutableStateOf(config.position.clamped()) }
    var isDragging by remember { mutableStateOf(false) }
    var dragStartPosition by remember { mutableStateOf(position) }

    LaunchedEffect(config.position) {
        if (!isDragging) {
            position = config.position.clamped()
        }
    }
    var toolbarWidthPx by remember { mutableStateOf(0) }
    var toolbarHeightPx by remember { mutableStateOf(0) }

    BoxWithConstraints {
        val viewportWidthPx = constraints.maxWidth.coerceAtLeast(1)
        val viewportHeightPx = constraints.maxHeight.coerceAtLeast(1)
        val maxX = (viewportWidthPx - toolbarWidthPx).coerceAtLeast(0)
        val maxY = (viewportHeightPx - toolbarHeightPx).coerceAtLeast(0)
        val offsetXPx = (position.x * maxX).roundToInt().coerceIn(0, maxX)
        val offsetYPx = (position.y * maxY).roundToInt().coerceIn(0, maxY)

        Surface(
            modifier = modifier
                .graphicsLayer {
                    translationX = offsetXPx.toFloat()
                    translationY = offsetYPx.toFloat()
                }
                .onSizeChanged { size ->
                    toolbarWidthPx = size.width
                    toolbarHeightPx = size.height
                }
                .pointerInput(
                    config.orientation,
                    viewportWidthPx,
                    viewportHeightPx,
                    toolbarWidthPx,
                    toolbarHeightPx,
                ) {
                    detectDragGestures(
                        onDragStart = {
                            dragStartPosition = position
                            isDragging = true
                        },
                        onDragEnd = {
                            isDragging = false
                            onPositionChanged(position)
                        },
                        onDragCancel = {
                            isDragging = false
                            position = dragStartPosition
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val dragMaxX = (viewportWidthPx - toolbarWidthPx).coerceAtLeast(1)
                            val dragMaxY = (viewportHeightPx - toolbarHeightPx).coerceAtLeast(1)
                            val currentOffsetX = (position.x * dragMaxX).roundToInt()
                            val currentOffsetY = (position.y * dragMaxY).roundToInt()
                            val nextX = (currentOffsetX + dragAmount.x).coerceIn(0f, dragMaxX.toFloat())
                            val nextY = (currentOffsetY + dragAmount.y).coerceIn(0f, dragMaxY.toFloat())
                            val nextPosition = ToolbarPosition(
                                x = if (dragMaxX <= 0) 0f else (nextX / dragMaxX),
                                y = if (dragMaxY <= 0) 0f else (nextY / dragMaxY),
                            ).clamped()
                            position = nextPosition
                        }
                    )
                }
                .background(Color(0xD9303030), RoundedCornerShape(16.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            color = Color.Transparent,
            contentColor = Color.White,
        ) {
            if (config.orientation == ToolbarOrientation.HORIZONTAL) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    config.visibleActions.forEach { action ->
                        content(action)
                    }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    config.visibleActions.forEach { action ->
                        content(action)
                    }
                }
            }
        }

        if (toolbarWidthPx > 0 && toolbarHeightPx > 0) {
            val bounds = Rect(
                left = offsetXPx.toFloat(),
                top = offsetYPx.toFloat(),
                right = (offsetXPx + toolbarWidthPx).toFloat(),
                bottom = (offsetYPx + toolbarHeightPx).toFloat(),
            )
            SideEffect { onBoundsChanged(bounds) }
        }
    }
}
