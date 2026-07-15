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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.ui.FastScrollGutterWidth
import com.lavacrafter.notes.canvas.ui.acceptsFastScrollPointer
import kotlin.math.roundToInt

@Composable
fun RightFastScrollIndicator(
    visible: Boolean,
    interactive: Boolean,
    progress: Float,
    onProgressChange: (Float) -> Unit,
    onDragStateChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val thumbHeight = 42.dp
    val density = LocalDensity.current
    var dragAnchorOffsetPx by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(
        modifier = modifier
            .width(FastScrollGutterWidth)
            .fillMaxHeight()
            .alpha(if (visible) 1f else 0f)
            .pointerInput(interactive) {
                if (!interactive) return@pointerInput

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!acceptsFastScrollPointer(down.type == PointerType.Touch)) {
                        return@awaitEachGesture
                    }
                    down.consume()
                    val trackHeight = size.height.toFloat().coerceAtLeast(1f)
                    val thumbHeightPx = with(density) { thumbHeight.toPx() }
                    val thumbTravelPx = (trackHeight - thumbHeightPx).coerceAtLeast(1f)
                    val currentThumbTopPx = progress.coerceIn(0f, 1f) * thumbTravelPx
                    dragAnchorOffsetPx = (down.position.y - currentThumbTopPx).coerceIn(0f, thumbHeightPx)
                    onDragStateChange(true)
                    onProgressChange((currentThumbTopPx / thumbTravelPx).coerceIn(0f, 1f))

                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            if (change.position != change.previousPosition) {
                                change.consume()
                                val thumbTopPx = (change.position.y - dragAnchorOffsetPx).coerceIn(0f, thumbTravelPx)
                                onProgressChange((thumbTopPx / thumbTravelPx).coerceIn(0f, 1f))
                            }
                        }
                    } finally {
                        onDragStateChange(false)
                    }
                }
            },
    ) {
        val trackHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val thumbHeightPx = with(density) { thumbHeight.toPx() }
        val thumbTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(18.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x33222222)),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = 0,
                            y = (thumbTravelPx * progress.coerceIn(0f, 1f)).roundToInt(),
                        )
                    }
                    .width(18.dp)
                    .height(thumbHeight)
                    .clip(CircleShape)
                    .background(Color(0xCC1E88E5)),
            )
        }
    }
}
